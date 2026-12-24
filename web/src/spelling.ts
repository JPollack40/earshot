// Row 33 (E1, E2): transcript spelling. A show's "Names and terms" list (sent to Deepgram as key terms)
// and its word fixes (shown in place of what the transcript says, the original kept beside).
//
// The same rules as the phone (android/.../data/transcript/Spelling.kt), checked by the cases in
// shared/test-vectors/spelling.json:
//  - whole words: a match can't start or end inside a word (letters, digits and accents are word
//    characters; an apostrophe isn't, so "Ruse's" matches "Ruse");
//  - case doesn't matter, the fix is written as typed;
//  - a space in the wrong spelling matches any run of spaces or line breaks;
//  - longer fixes win where two could apply, and replaced text is never matched again.

export const MAX_KEYTERMS = 50;
export const MAX_KEYTERM_CHARS = 1000;
export const MAX_TERM_LENGTH = 60;
export const MAX_SUGGESTED = 30;

export interface Fix {
  from: string;
  to: string;
}

/** A stretch of shown text; `o` is what the transcript said when a fix replaced it. */
export interface Piece {
  t: string;
  o: string | null;
}

const WORD = /[\p{L}\p{Nd}\p{M}]/u;
const SPACE = /\s/;

export function isWordChar(c: string): boolean {
  return WORD.test(c);
}

/** Spaces collapsed and trimmed. */
export function normalize(s: string): string {
  return s.trim().split(/\s+/).filter(Boolean).join(" ");
}

/** The long-pressed word as a fix's "from": punctuation around it removed, a possessive 's dropped. */
export function cleanWord(s: string): string {
  let a = 0;
  let b = s.length;
  while (a < b && !isWordChar(s[a])) a++;
  while (b > a && !isWordChar(s[b - 1])) b--;
  let w = s.slice(a, b);
  if (w.length > 2 && /['’][sS]$/.test(w)) w = w.slice(0, -2);
  return w;
}

const lower = (c: string) => c.toLowerCase();

/** End of a match of `pattern` (normalized) in `text` at `start`, or -1. */
function matchAt(text: string, start: number, pattern: string): number {
  if (!pattern) return -1;
  if (isWordChar(pattern[0]) && start > 0 && isWordChar(text[start - 1])) return -1;
  let j = start;
  for (const pc of pattern.split("")) {
    if (pc === " ") {
      if (j >= text.length || !SPACE.test(text[j])) return -1;
      while (j < text.length && SPACE.test(text[j])) j++;
    } else {
      if (j >= text.length || lower(text[j]) !== lower(pc)) return -1;
      j++;
    }
  }
  if (isWordChar(pattern[pattern.length - 1]) && j < text.length && isWordChar(text[j])) return -1;
  return j;
}

/** How many times `from` appears in `text` as a whole word or phrase (no overlaps). */
export function count(text: string, from: string): number {
  const p = normalize(from);
  if (!p) return 0;
  let n = 0;
  let i = 0;
  while (i < text.length) {
    const end = matchAt(text, i, p);
    if (end > i) {
      n++;
      i = end;
    } else i++;
  }
  return n;
}

/** Fixes that can do something, longest first (stable for equal lengths). */
export function usable(fixes: Fix[]): Fix[] {
  return fixes
    .map((f) => ({ from: normalize(f.from), to: f.to.trim() }))
    .filter((f) => f.from && f.to && f.from !== f.to)
    .map((f, i) => ({ f, i }))
    .sort((a, b) => b.f.from.length - a.f.from.length || a.i - b.i)
    .map((x) => x.f);
}

/** `text` with every fix applied, as pieces: plain text, and replaced words with their original. */
export function apply(text: string, fixes: Fix[]): Piece[] {
  const list = usable(fixes);
  if (!text) return [];
  if (!list.length) return [{ t: text, o: null }];
  const out: Piece[] = [];
  let plain = "";
  let i = 0;
  while (i < text.length) {
    let end = -1;
    let hit: Fix | null = null;
    for (const f of list) {
      const e = matchAt(text, i, f.from);
      if (e > i) {
        end = e;
        hit = f;
        break;
      }
    }
    if (!hit) {
      plain += text[i];
      i++;
      continue;
    }
    const original = text.slice(i, end);
    if (original === hit.to) plain += original; // already right (a case-only fix)
    else {
      if (plain) out.push({ t: plain, o: null });
      plain = "";
      out.push({ t: hit.to, o: original });
    }
    i = end;
  }
  if (plain) out.push({ t: plain, o: null });
  return out;
}

/** Plain text with the fixes applied (search, export). */
export function applyText(text: string, fixes: Fix[]): string {
  return usable(fixes).length ? apply(text, fixes).map((p) => p.t).join("") : text;
}

function cleanTerm(s: string): string | null {
  const t = normalize(s).replace(/^[,;|/·\-\s]+|[,;|/·\-\s]+$/g, "");
  return t.length >= 2 && t.length <= MAX_TERM_LENGTH ? t : null;
}

/** `terms` with `add` appended, skipping blanks and ones already there (any case). */
export function mergeTerms(terms: string[], add: string[]): string[] {
  const out: string[] = [];
  const seen = new Set<string>();
  for (const s of [...terms, ...add]) {
    const t = cleanTerm(s);
    if (!t || seen.has(t.toLowerCase())) continue;
    seen.add(t.toLowerCase());
    out.push(t);
  }
  return out;
}

/** The list a show starts with: its hosts and guests, the people in its author line, then its title. */
export function suggest(title: string, author: string, people: string[]): string[] {
  const authors = author.split(/\s*(?:,|;|&|\/|\band\b|\bwith\b)\s*/i);
  return mergeTerms([], [...people, ...authors, title]).slice(0, MAX_SUGGESTED);
}

/** What goes to Deepgram for one episode: the show's list, the fixes' right spellings, the episode's people. */
export function keyterms(terms: string[], fixes: Fix[], episodePeople: string[]): string[] {
  const all = mergeTerms(terms, [...fixes.map((f) => f.to), ...episodePeople]);
  const out: string[] = [];
  let chars = 0;
  for (const t of all) {
    if (out.length >= MAX_KEYTERMS) break;
    if (chars + t.length > MAX_KEYTERM_CHARS) continue;
    out.push(t);
    chars += t.length;
  }
  return out;
}

/** `fixes` with from -> to added (replacing an earlier fix of the same word). */
export function addFix(fixes: Fix[], from: string, to: string): Fix[] {
  const f = normalize(from);
  return [...fixes.filter((x) => x.from.toLowerCase() !== f.toLowerCase()), { from: f, to: to.trim() }];
}

export function removeFix(fixes: Fix[], from: string): Fix[] {
  const f = normalize(from).toLowerCase();
  return fixes.filter((x) => x.from.toLowerCase() !== f);
}
