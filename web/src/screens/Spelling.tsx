import { useEffect, useMemo, useRef, useState } from "react";
import * as notes from "../notes";
import * as spelling from "../spelling";
import type { Fix } from "../spelling";
import * as store from "../store";
import * as terms from "../terms";

// Row 33 (E1, E2): the web player's Names and terms sheet, "Correct to…" for a long-pressed word, and
// transcript text with the show's word fixes shown (the original listed underneath).

const places = (n: number) => (n === 1 ? "1 place" : `${n} places`);

/** A show's Names and terms, one per line, with its word fixes in a collapsed section. */
export function NamesAndTermsSheet({ feedUrl, title, onClose }: { feedUrl: string; title: string; onClose: () => void }) {
  const t = terms.useTerms();
  const podcast = store.findPodcast(feedUrl);
  const show = terms.showTerms(feedUrl, podcast ?? { title, author: "" }, t);
  const [text, setText] = useState(show.terms.join("\n"));
  const [fixesOpen, setFixesOpen] = useState(false);
  const save = () => {
    const lines = text.split("\n");
    const same = !show.edited && JSON.stringify(spelling.mergeTerms([], lines)) === JSON.stringify(show.suggested);
    if (!same) terms.setTerms(feedUrl, lines);
    onClose();
  };
  return (
    <div className="scrim" onClick={onClose}>
      <div className="sheet" role="dialog" aria-label="Names and terms" onClick={(ev) => ev.stopPropagation()}>
        <div className="sheet-title">Names and terms</div>
        <div className="meta small muted">
          Deepgram uses these to spell names right in new transcripts of {title}. Key terms cost a little more Deepgram credit per
          transcript; clear the list to send none.
        </div>
        {!t.available && <div className="meta small error">Not set up yet: run 021_podcast_terms.sql in the Supabase SQL Editor.</div>}
        <label className="bm-note">
          <span className="muted small">One per line · {show.edited ? "your list" : "suggested from the show's title, author and hosts"}</span>
          <textarea rows={8} value={text} onChange={(ev) => setText(ev.target.value.slice(0, 4000))} />
        </label>
        {(show.edited || text !== show.suggested.join("\n")) && (
          <div className="actions">
            <button className="text" onClick={() => setText(show.suggested.join("\n"))}>
              Use the suggested list
            </button>
          </div>
        )}
        {show.fixes.length > 0 && (
          <div className="meta">
            <button className="text" aria-expanded={fixesOpen} onClick={() => setFixesOpen(!fixesOpen)}>
              Word fixes ({show.fixes.length}) {fixesOpen ? "▴" : "▾"}
            </button>
            {fixesOpen && (
              <>
                <div className="small muted">Shown in place of the transcript's word in every episode of this show. Long-press (or right-click) a word in a transcript to add one.</div>
                {show.fixes.map((f) => (
                  <div key={f.from} className="fix-row">
                    <span className="grow ellipsis">
                      {f.from} → {f.to}
                    </span>
                    <button className="text" onClick={() => terms.removeFix(feedUrl, f.from)}>
                      Remove
                    </button>
                  </div>
                ))}
              </>
            )}
          </div>
        )}
        <div className="actions">
          <button className="primary" disabled={!t.available} onClick={save}>
            Save
          </button>
          <button onClick={onClose}>Cancel</button>
        </div>
      </div>
    </div>
  );
}

/** "Correct to…" for a long-pressed word, with how many places it changes in the episode and the show. */
export function CorrectWordSheet({ feedUrl, podcastTitle, word, episodeText, onClose }: {
  feedUrl: string;
  podcastTitle: string;
  word: string;
  episodeText: string;
  onClose: () => void;
}) {
  const [from, setFrom] = useState(spelling.cleanWord(word));
  const [to, setTo] = useState(spelling.cleanWord(word));
  const [inShow, setInShow] = useState<number | null>(null);
  const inEpisode = useMemo(() => spelling.count(episodeText, from), [from, episodeText]);
  const t = terms.useTerms();

  // The show's count needs each of its transcripts; they're fetched once and kept by notes.loadTranscript.
  useEffect(() => {
    let cancelled = false;
    setInShow(null);
    const timer = window.setTimeout(() => {
      void countInShow(feedUrl, from).then((n) => !cancelled && setInShow(n));
    }, 250);
    return () => {
      cancelled = true;
      window.clearTimeout(timer);
    };
  }, [feedUrl, from]);

  const f = spelling.normalize(from);
  const ok = !!f && !!to.trim() && f !== to.trim() && t.available;
  return (
    <div className="scrim" onClick={onClose}>
      <div className="sheet" role="dialog" aria-label="Correct to" onClick={(ev) => ev.stopPropagation()}>
        <div className="sheet-title">Correct to…</div>
        <label className="bm-note">
          <span className="muted small">The transcript says</span>
          <input value={from} maxLength={60} onChange={(ev) => setFrom(ev.target.value)} />
        </label>
        <label className="bm-note">
          <span className="muted small">Correct to</span>
          <input autoFocus value={to} maxLength={60} onChange={(ev) => setTo(ev.target.value)} onKeyDown={(ev) => ev.key === "Enter" && ok && (terms.addFix(feedUrl, store.findPodcast(feedUrl), f, to.trim()), onClose())} />
        </label>
        {f && (
          <div className="meta">
            {places(inEpisode)} in this episode, {inShow == null ? "counting the show…" : `${places(inShow)} in this show`}
          </div>
        )}
        <div className="meta small muted">
          Whole words only, any capitals. Shown in every transcript of {podcastTitle || "this show"} (the original stays underneath) and added to its
          Names and terms, so new transcripts spell it right.
        </div>
        {!t.available && <div className="meta small error">Not set up yet: run 021_podcast_terms.sql in the Supabase SQL Editor.</div>}
        <div className="actions">
          <button
            className="primary"
            disabled={!ok}
            onClick={() => {
              terms.addFix(feedUrl, store.findPodcast(feedUrl), f, to.trim());
              onClose();
            }}
          >
            Correct
          </button>
          <button onClick={onClose}>Cancel</button>
        </div>
      </div>
    </div>
  );
}

/** A fixed word: what the transcript said, with Remove. */
export function FixedWordSheet({ feedUrl, podcastTitle, original, shown, onClose }: { feedUrl: string; podcastTitle: string; original: string; shown: string; onClose: () => void }) {
  return (
    <div className="scrim" onClick={onClose}>
      <div className="sheet" role="dialog" aria-label="Word fix" onClick={(ev) => ev.stopPropagation()}>
        <div className="sheet-title">{shown}</div>
        <div className="meta">
          The transcript said “{original}”. Your fix shows “{shown}” in every transcript of {podcastTitle || "this show"}.
        </div>
        <div className="actions">
          <button
            onClick={() => {
              terms.removeFix(feedUrl, original);
              onClose();
            }}
          >
            Remove this fix
          </button>
          <button className="primary" onClick={onClose}>
            Close
          </button>
        </div>
      </div>
    </div>
  );
}

/** How often `from` appears in every saved transcript of the show. */
async function countInShow(feedUrl: string, from: string): Promise<number> {
  if (!spelling.normalize(from)) return 0;
  const n = notes.notesState();
  const ids = [...store.getState().episodes.values()].filter((e) => e.feed_url === feedUrl && n.transcripts.has(e.id)).map((e) => e.id);
  let total = 0;
  for (const id of ids) {
    const t = await notes.loadTranscript(id).catch(() => null);
    if (t) total += spelling.count(t.segments.map((s) => s.t).join("\n"), from);
  }
  return total;
}

/** The word under a point on the page, or null (uses the browser's caret lookup). */
function wordAt(x: number, y: number): string | null {
  const doc = document as Document & {
    caretPositionFromPoint?: (x: number, y: number) => { offsetNode: Node; offset: number } | null;
    caretRangeFromPoint?: (x: number, y: number) => Range | null;
  };
  let node: Node | null = null;
  let offset = 0;
  const pos = doc.caretPositionFromPoint?.(x, y);
  if (pos) {
    node = pos.offsetNode;
    offset = pos.offset;
  } else {
    const r = doc.caretRangeFromPoint?.(x, y);
    if (r) {
      node = r.startContainer;
      offset = r.startOffset;
    }
  }
  if (!node || node.nodeType !== Node.TEXT_NODE) return null;
  const text = node.textContent ?? "";
  const isPart = (c: string | undefined) => !!c && (spelling.isWordChar(c) || c === "'" || c === "’");
  let a = Math.min(offset, text.length);
  let b = a;
  if (!isPart(text[a]) && isPart(text[a - 1])) {
    a--;
    b = a;
  }
  while (a > 0 && isPart(text[a - 1])) a--;
  while (b < text.length && isPart(text[b])) b++;
  const w = spelling.cleanWord(text.slice(a, b));
  return w || null;
}

/**
 * One transcript line's text with the show's fixes applied. Long-press (touch, 500 ms) or right-click
 * a word to correct it, or a fixed word to see what the transcript said. A short tap still plays.
 */
export function FixedText({ text, fixes, onWord, onFixed }: {
  text: string;
  fixes: Fix[];
  onWord: ((word: string) => void) | null;
  onFixed: (original: string, shown: string) => void;
}) {
  const pieces = useMemo(() => spelling.apply(text, fixes), [text, fixes]);
  const timer = useRef<number | undefined>(undefined);
  const pressed = useRef(false);

  const pick = (target: EventTarget | null, x: number, y: number) => {
    const el = target instanceof HTMLElement ? target.closest<HTMLElement>("[data-original]") : null;
    if (el) {
      onFixed(el.dataset.original ?? "", el.textContent ?? "");
      return true;
    }
    if (!onWord) return false;
    const w = wordAt(x, y);
    if (w) onWord(w);
    return !!w;
  };

  const originals = useMemo(() => [...new Map(pieces.filter((p) => p.o != null).map((p) => [`${p.o}→${p.t}`, p])).values()], [pieces]);
  return (
    <span className="t-text">
      <span
        onContextMenu={(ev) => {
          if (pick(ev.target, ev.clientX, ev.clientY)) ev.preventDefault();
        }}
        onPointerDown={(ev) => {
          if (ev.pointerType === "mouse") return; // right-click covers the mouse
          pressed.current = false;
          const { clientX: x, clientY: y, target } = ev;
          window.clearTimeout(timer.current);
          timer.current = window.setTimeout(() => {
            pressed.current = pick(target, x, y);
          }, 500);
        }}
        onPointerUp={() => window.clearTimeout(timer.current)}
        onPointerCancel={() => window.clearTimeout(timer.current)}
        onPointerMove={(ev) => {
          if (Math.abs(ev.movementX) + Math.abs(ev.movementY) > 6) window.clearTimeout(timer.current);
        }}
        onClickCapture={(ev) => {
          // A long-press opened a sheet: don't also play from the line.
          if (pressed.current) {
            pressed.current = false;
            ev.stopPropagation();
          }
        }}
      >
        {pieces.map((p, i) =>
          p.o == null ? (
            <span key={i}>{p.t}</span>
          ) : (
            <span key={i} className="t-fix" data-original={p.o} title={`The transcript said “${p.o}”`}>
              {p.t}
            </span>
          ),
        )}
      </span>
      {originals.length > 0 && <span className="t-orig small muted">{originals.map((p) => `“${p.o}” → ${p.t}`).join(" · ")}</span>}
    </span>
  );
}
