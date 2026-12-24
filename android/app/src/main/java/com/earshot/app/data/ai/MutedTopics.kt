package com.earshot.app.data.ai

/**
 * Phase 19 (A6): Mute a topic. The "ai" function marks where an episode talks about the listed topics, only when
 * asked, and those parts get a Skip button; they are never skipped automatically. The same rules as
 * web/src/skipSpans.ts; both run shared/test-vectors/mutedTopics.json.
 */
object MutedTopics {
    const val MAX = 10
    const val MAX_CHARS = 60

    /** What an episode was checked for ([asked]) and what was found (labels are topics). */
    data class Result(val asked: List<String>, val spans: List<AdSpan>)

    private val SPACES = Regex("\\s+")

    fun same(a: String, b: String) = a.trim().lowercase() == b.trim().lowercase()

    /** The list as typed (one per line or comma-separated): trimmed, each once whatever its case. */
    fun parse(text: String): List<String> {
        val out = mutableListOf<String>()
        for (raw in text.split(',', '\n')) {
            val t = raw.replace(SPACES, " ").trim().take(MAX_CHARS).trim()
            if (t.isNotEmpty() && out.none { same(it, t) }) out += t
        }
        return out.take(MAX)
    }

    /** The topics in [muted] this episode hasn't been checked for. */
    fun unchecked(muted: List<String>, asked: List<String>): List<String> = muted.filter { m -> asked.none { same(it, m) } }

    /** Only the parts about topics still on the list, so taking one off removes its Skip button at once. */
    fun active(result: Result?, muted: List<String>): List<AdSpan> =
        result?.spans.orEmpty().filter { s -> muted.any { same(it, s.label) } }
}
