package com.earshot.app.data.transcript

import org.json.JSONArray
import org.json.JSONObject

/**
 * Row 33 (E1, E2): transcript spelling. A show's "Names and terms" list (sent to Deepgram as key
 * terms) and its word fixes (shown in place of what the transcript says, the original kept beside).
 *
 * The matching rules are the same on the web (web/src/spelling.ts), checked by the cases in
 * shared/test-vectors/spelling.json:
 *  - whole words: a match can't start or end inside a word (letters, digits and accents are word
 *    characters; an apostrophe isn't, so "Ruse's" matches "Ruse");
 *  - case doesn't matter ("ruse", "RUSE" and "Ruse" all match), the fix is written as typed;
 *  - a space in the wrong spelling matches any run of spaces or line breaks;
 *  - longer fixes win where two could apply, and replaced text is never matched again.
 */
object Spelling {
    /** Deepgram advises 20 to 50 key terms and allows 500 tokens a request; we stay well inside both. */
    const val MAX_KEYTERMS = 50
    const val MAX_KEYTERM_CHARS = 1000
    const val MAX_TERM_LENGTH = 60
    const val MAX_SUGGESTED = 30

    data class Fix(val from: String, val to: String)

    /** A stretch of shown text; [original] is what the transcript said when a fix replaced it. */
    data class Piece(val text: String, val original: String? = null)

    fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || when (Character.getType(c).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
        else -> false
    }

    /** Spaces collapsed and trimmed. */
    fun normalize(s: String): String = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    /**
     * The word that was long-pressed, as the fix's "from": punctuation around it removed, and a
     * possessive 's dropped ("Ruse's," -> "Ruse").
     */
    fun cleanWord(s: String): String {
        var a = 0
        var b = s.length
        while (a < b && !isWordChar(s[a])) a++
        while (b > a && !isWordChar(s[b - 1])) b--
        var w = s.substring(a, b)
        if (w.length > 2 && (w.endsWith("'s", ignoreCase = true) || w.endsWith("’s", ignoreCase = true))) w = w.dropLast(2)
        return w
    }

    /** End of a match of [pattern] (normalized) in [text] at [start], or -1. */
    private fun matchAt(text: String, start: Int, pattern: String): Int {
        if (pattern.isEmpty()) return -1
        if (isWordChar(pattern.first()) && start > 0 && isWordChar(text[start - 1])) return -1
        var j = start
        for (pc in pattern) {
            if (pc == ' ') {
                if (j >= text.length || !text[j].isWhitespace()) return -1
                while (j < text.length && text[j].isWhitespace()) j++
            } else {
                if (j >= text.length || text[j].lowercaseChar() != pc.lowercaseChar()) return -1
                j++
            }
        }
        if (isWordChar(pattern.last()) && j < text.length && isWordChar(text[j])) return -1
        return j
    }

    /** How many times [from] appears in [text] as a whole word or phrase (no overlaps). */
    fun count(text: String, from: String): Int {
        val p = normalize(from)
        if (p.isEmpty()) return 0
        var n = 0
        var i = 0
        while (i < text.length) {
            val end = matchAt(text, i, p)
            if (end > i) {
                n++
                i = end
            } else {
                i++
            }
        }
        return n
    }

    /** Fixes that can do something, longest first (stable for equal lengths). */
    fun usable(fixes: List<Fix>): List<Fix> = fixes
        .map { Fix(normalize(it.from), it.to.trim()) }
        .filter { it.from.isNotEmpty() && it.to.isNotEmpty() && it.from != it.to }
        .sortedByDescending { it.from.length }

    /** [text] with every fix applied, as pieces: plain text, and replaced words with their original. */
    fun apply(text: String, fixes: List<Fix>): List<Piece> {
        val list = usable(fixes)
        if (list.isEmpty() || text.isEmpty()) return if (text.isEmpty()) emptyList() else listOf(Piece(text))
        val out = mutableListOf<Piece>()
        val plain = StringBuilder()
        var i = 0
        while (i < text.length) {
            var hit: Pair<Int, Fix>? = null
            for (f in list) {
                val end = matchAt(text, i, f.from)
                if (end > i) {
                    hit = end to f
                    break
                }
            }
            if (hit == null) {
                plain.append(text[i])
                i++
                continue
            }
            val original = text.substring(i, hit.first)
            if (original == hit.second.to) {
                plain.append(original) // already right (a case-only fix)
            } else {
                if (plain.isNotEmpty()) out += Piece(plain.toString())
                plain.setLength(0)
                out += Piece(hit.second.to, original)
            }
            i = hit.first
        }
        if (plain.isNotEmpty()) out += Piece(plain.toString())
        return out
    }

    /** Plain text with the fixes applied (search, export). */
    fun applyText(text: String, fixes: List<Fix>): String =
        if (usable(fixes).isEmpty()) text else apply(text, fixes).joinToString("") { it.text }

    /** A term as stored: spaces collapsed, surrounding punctuation kept only when it's part of the name. */
    private fun cleanTerm(s: String): String? {
        val t = normalize(s).trim { it == ',' || it == ';' || it == '|' || it == '/' || it == '·' || it == '-' || it.isWhitespace() }
        return t.takeIf { it.length in 2..MAX_TERM_LENGTH }
    }

    /** [terms] with [add] appended, skipping blanks and ones already there (any case). */
    fun mergeTerms(terms: List<String>, add: List<String>): List<String> {
        val out = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        for (s in terms + add) {
            val t = cleanTerm(s) ?: continue
            if (seen.add(t.lowercase())) out += t
        }
        return out
    }

    /**
     * The list a show starts with: its hosts and guests (podcast:person), the people in its
     * itunes:author ("Kevin Roose and Casey Newton", "A, B & C"), then the show's title.
     */
    fun suggest(title: String, author: String, people: List<String>): List<String> {
        val authors = author.split(Regex("\\s*(?:,|;|&|/|\\band\\b|\\bwith\\b)\\s*", RegexOption.IGNORE_CASE))
        return mergeTerms(emptyList(), people + authors + listOf(title)).take(MAX_SUGGESTED)
    }

    /**
     * What goes to Deepgram for one episode: the show's list, the fixes' right spellings, then the
     * episode's own people; at most [MAX_KEYTERMS] and [MAX_KEYTERM_CHARS] in all.
     */
    fun keyterms(terms: List<String>, fixes: List<Fix>, episodePeople: List<String>): List<String> {
        val all = mergeTerms(terms, fixes.map { it.to } + episodePeople)
        val out = mutableListOf<String>()
        var chars = 0
        for (t in all) {
            if (out.size >= MAX_KEYTERMS) break
            if (chars + t.length > MAX_KEYTERM_CHARS) continue
            out += t
            chars += t.length
        }
        return out
    }

    /** [fixes] with from -> to added (replacing an earlier fix of the same word). */
    fun addFix(fixes: List<Fix>, from: String, to: String): List<Fix> {
        val f = normalize(from)
        return fixes.filter { !it.from.equals(f, ignoreCase = true) } + Fix(f, to.trim())
    }

    fun removeFix(fixes: List<Fix>, from: String): List<Fix> = fixes.filter { !it.from.equals(normalize(from), ignoreCase = true) }

    // ---- JSON as stored (Room and Supabase): terms ["Kevin Roose", ...], fixes [{"from","to"}, ...]

    fun termsFromJson(json: String?): List<String>? {
        if (json == null) return null
        return runCatching {
            val a = JSONArray(json)
            (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } }
        }.getOrNull()
    }

    fun termsToJson(terms: List<String>): String = JSONArray(terms).toString()

    fun fixesFromJson(json: String?): List<Fix> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val a = JSONArray(json)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val from = o.optString("from")
                val to = o.optString("to")
                if (from.isBlank() || to.isBlank()) null else Fix(from, to)
            }
        }.getOrDefault(emptyList())
    }

    fun fixesToJson(fixes: List<Fix>): String =
        JSONArray().apply { fixes.forEach { put(JSONObject().put("from", it.from).put("to", it.to)) } }.toString()
}
