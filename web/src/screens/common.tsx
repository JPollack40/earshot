import { useEffect, useRef, useState } from "react";
import type { Route } from "../App";
import type { Tab } from "./Library";
import type { ParsedFeed } from "../feed";
import { PlayHighlightsButton } from "./Highlights";
import * as player from "../player";
import * as store from "../store";
import type { EpisodeRow } from "../types";
import { episodeMeta, safeHtml } from "../util";
import * as notes from "../notes";
import { pickRange, type Direction } from "../markRange";
import { Glyph } from "./Icons";
import { SendDialog } from "./ForYou";
import { snoozeChoices, snoozeUntil, weekdayOf } from "../snooze";
import * as social from "../social";
import { queueEarlierFirst } from "../triage";

export interface Nav {
  open: (r: Route) => void;
  back: () => void;
  home: () => void;
  showTab: (t: Tab) => void;
}

/** The app's navigation, for places that aren't handed it (the episode sheet). Set by App. */
export const navHolder: { current: Nav | null } = { current: null };

/** Playing an episode puts it at the top of the queue, as on the phone. */
export function playEpisode(e: EpisodeRow, feed?: ParsedFeed) {
  store.queueFirst(e, feed);
  const row = store.getState().episodes.get(e.id) ?? e;
  player.load(row, true);
}

/** Opens a podcast's page (phase 7: tapping a podcast's name or artwork anywhere). */
export function openPodcast(feedUrl: string) {
  if (feedUrl) navHolder.current?.open({ name: "podcast", feedUrl });
}

/**
 * A podcast's name that opens the podcast. Used inside rows that are buttons themselves, so it's a
 * span with the link role that stops the click from reaching the row.
 */
export function PodcastLink({ feedUrl, title, className }: { feedUrl: string; title: string | undefined; className?: string }) {
  if (!title) return null;
  if (!feedUrl) return <span className={className}>{title}</span>;
  const go = (ev: React.SyntheticEvent) => {
    ev.stopPropagation();
    ev.preventDefault();
    openPodcast(feedUrl);
  };
  return (
    <span
      role="link"
      tabIndex={0}
      className={`plink ${className ?? ""}`}
      title={`Open ${title}`}
      onClick={go}
      onKeyDown={(ev) => (ev.key === "Enter" || ev.key === " ") && go(ev)}
    >
      {title}
    </span>
  );
}

/** Artwork that opens its podcast when clicked. */
export function ArtLink({ url, size = 40, feedUrl }: { url: string | null | undefined; size?: number; feedUrl: string }) {
  return (
    <button className="art-button" title="Open podcast" onClick={() => openPodcast(feedUrl)}>
      <Art url={url} size={size} />
    </button>
  );
}

export function Art({ url, size = 40 }: { url: string | null | undefined; size?: number }) {
  return url ? (
    <img className="art" src={url} width={size} height={size} loading="lazy" alt="" />
  ) : (
    <div className="art" style={{ width: size, height: size }} />
  );
}

export function EpisodeItem({
  e,
  podcastTitle,
  art,
  snippet,
  feed,
  extra,
  draggable,
  onDragStart,
  onDropOn,
  markRange,
  chips,
  why,
  onOpen,
  sheetExtras,
}: {
  e: EpisodeRow;
  podcastTitle?: string;
  art?: string | null;
  snippet?: string | null;
  feed?: ParsedFeed;
  extra?: React.ReactNode;
  draggable?: boolean;
  onDragStart?: () => void;
  onDropOn?: () => void;
  /** The podcast's whole episode list, for "Mark older/newer played" (podcast pages only). */
  markRange?: EpisodeRow[];
  /** Row 36: small labels ("Part 2 of 3", "Rerun") and a quiet "why it's here" line. */
  chips?: string[];
  why?: string | null;
  /** Row 36: the list opens the details itself (New Episodes' "3 of 12"). */
  onOpen?: () => void;
  /** Row 36: part details for the sheet this row opens. */
  sheetExtras?: SheetExtras;
}) {
  const p = player.usePlayer();
  const [open, setOpen] = useState(false);
  const isCurrent = p.episode?.id === e.id;
  const progress = !e.played && e.position_ms > 0 && e.duration_ms > 0 ? Math.min(1, e.position_ms / e.duration_ms) : 0;
  return (
    <>
      <div
        className={`row ${e.played ? "played" : ""}`}
        draggable={draggable}
        onDragStart={onDragStart}
        onDragOver={(ev) => onDropOn && ev.preventDefault()}
        onDrop={(ev) => {
          ev.preventDefault();
          onDropOn?.();
        }}
      >
        {draggable && <span className="handle" title="Drag to reorder">≡</span>}
        {podcastTitle ? <ArtLink url={e.image_url ?? art} feedUrl={e.feed_url} /> : <Art url={e.image_url ?? art} />}
        <button className="row-main" onClick={() => (onOpen ? onOpen() : setOpen(true))}>
          <div className={`title ${isCurrent ? "current" : ""}`}>{e.title}</div>
          <div className="meta">
            {podcastTitle ? (
              <>
                <PodcastLink feedUrl={e.feed_url} title={podcastTitle} />
                {episodeMeta(e) ? ` • ${episodeMeta(e)}` : ""}
              </>
            ) : (
              episodeMeta(e)
            )}
          </div>
          {chips && chips.length > 0 && (
            <div className="chips">
              {chips.map((c) => (
                <span key={c} className="chip">
                  {c}
                </span>
              ))}
            </div>
          )}
          {why && <div className="meta why">{why}</div>}
          {snippet && <div className="meta snippet">{snippet}</div>}
          {progress > 0 && (
            <div className="progress">
              <div style={{ width: `${progress * 100}%` }} />
            </div>
          )}
        </button>
        {extra}
        <button
          className="icon play"
          title={isCurrent && p.playing ? "Pause" : "Play"}
          onClick={() => (isCurrent ? player.toggle() : playEpisode(e, feed))}
        >
          <Glyph name={isCurrent && p.playing ? "pause" : "play"} text={isCurrent && p.playing ? "❚❚" : "▶"} />
        </button>
      </div>
      {open && (
        <EpisodeSheet e={store.getState().episodes.get(e.id) ?? e} podcastTitle={podcastTitle} feed={feed} markRange={markRange} extras={sheetExtras} onClose={() => setOpen(false)} />
      )}
    </>
  );
}

/** Row 36: what the details sheet adds for parts and reruns (D11, D12). */
export interface SheetExtras {
  chips?: string[];
  rerunNote?: string | null;
  /** "Queue part 1 first" and the earlier parts it queues. */
  partButton?: string | null;
  earlierParts?: string[];
}

/** Row 36 (D8): "3 of 12" with arrows; with [advance], Queue and Archive move on instead of closing. */
export interface SheetStepper {
  index: number;
  total: number;
  onPrev?: () => void;
  onNext?: () => void;
  advance?: () => void;
}

export function EpisodeSheet({
  e,
  podcastTitle,
  feed,
  markRange,
  extras,
  stepper,
  onClose,
}: {
  e: EpisodeRow;
  podcastTitle?: string;
  feed?: ParsedFeed;
  markRange?: EpisodeRow[];
  extras?: SheetExtras;
  stepper?: SheetStepper;
  onClose: () => void;
}) {
  const act = (f: () => void) => () => {
    f();
    onClose();
  };
  // Queue and Archive: the next episode (D8), else close.
  const triage = (f: () => void) => () => {
    f();
    if (stepper?.advance) stepper.advance();
    else onClose();
  };
  const p = player.usePlayer();
  // Phase 7b: what "Mark older/newer played" would change (queued and loaded episodes are left alone).
  const older = markRange ? pickRange(markRange, e, "older", p.episode?.id) : null;
  const newer = markRange ? pickRange(markRange, e, "newer", p.episode?.id) : null;
  const markRangePlayed = (direction: Direction) => {
    const pick = direction === "older" ? older : newer;
    if (!pick || !pick.rows.length) return;
    const n = pick.rows.length;
    const show = feed?.title || podcastTitle || "this podcast";
    const skippedNote = pick.skipped
      ? ` ${pick.skipped} queued or playing episode${pick.skipped === 1 ? " is" : "s are"} left alone.`
      : "";
    const ok = confirm(
      `Mark ${n} ${direction} episode${n === 1 ? "" : "s"} played?\n\nEvery unplayed episode of ${show} released ${
        direction === "older" ? "before" : "after"
      } "${e.title}" will be marked played.${skippedNote}`,
    );
    if (!ok) return;
    store.markPlayedMany(pick.rows);
    onClose();
  };
  const n = notes.useNotes();
  const hasTranscript = n.transcripts.has(e.id);
  const transcribing = n.transcribing.get(e.id);
  const bookmarkCount = notes.bookmarks(n, e.id).length;
  // Row 33b: Send to a friend (from where you are in it, when started), and follow the episode's people.
  const [sending, setSending] = useState(false);
  const people = feed?.episodePersons?.[e.id] ?? [];
  if (sending) {
    const pod = store.getState().podcasts.get(e.feed_url);
    return (
      <SendDialog
        e={e}
        podcastTitle={podcastTitle ?? pod?.title ?? feed?.title ?? ""}
        imageUrl={pod?.image_url ?? feed?.imageUrl ?? null}
        startMs={e.played ? 0 : e.position_ms}
        endMs={null}
        onClose={onClose}
      />
    );
  }
  return (
    <Sheet label={e.title} onClose={onClose}>
      {stepper && (
        <div className="sheet-stepper">
          <span className="muted small">
            {stepper.index + 1} of {stepper.total}
          </span>
          <span className="spacer" />
          <button className="icon" title="Previous episode" disabled={!stepper.onPrev} onClick={stepper.onPrev}>
            ‹
          </button>
          <button className="icon" title="Next episode" disabled={!stepper.onNext} onClick={stepper.onNext}>
            ›
          </button>
        </div>
      )}
      <div className="sheet-title">{e.title}</div>
      {extras?.chips && extras.chips.length > 0 && (
        <div className="chips">
          {extras.chips.map((c) => (
            <span key={c} className="chip">
              {c}
            </span>
          ))}
          {extras.rerunNote && <span className="muted small">{extras.rerunNote}</span>}
        </div>
      )}
      <div className="meta">
        {podcastTitle ? (
          <>
            <PodcastLink feedUrl={e.feed_url} title={podcastTitle} />
            {episodeMeta(e) ? ` • ${episodeMeta(e)}` : ""}
          </>
        ) : (
          episodeMeta(e)
        )}
      </div>
      <div className="actions">
        <button onClick={act(() => playEpisode(e, feed))}>Play</button>
        {e.queue_position == null ? (
          <>
            <button onClick={triage(() => store.queueNext(e, feed))}>Play next</button>
            <button onClick={triage(() => store.queueLast(e, feed))}>Play last</button>
          </>
        ) : (
          <>
            <button onClick={act(() => store.moveInQueue(e.id, 0))}>Move to top</button>
            <button onClick={act(() => store.moveInQueue(e.id, store.queue().length))}>Move to bottom</button>
            <button onClick={act(() => store.removeFromQueue(e))}>Remove from queue</button>
          </>
        )}
        <button onClick={act(() => store.setPlayed(e, !e.played, feed))}>{e.played ? "Mark unplayed" : "Mark played"}</button>
        {e.in_inbox && <button onClick={triage(() => store.archive(e))}>Archive</button>}
        {e.in_inbox && store.canSnooze() && (
          <select
            aria-label="Snooze until"
            value=""
            onChange={(ev) => {
              const days = Number(ev.target.value);
              if (days) triage(() => store.snooze(e, snoozeUntil(new Date(), days)))();
            }}
          >
            <option value="">Snooze…</option>
            {snoozeChoices(weekdayOf(new Date())).map((c) => (
              <option key={c.days} value={c.days}>
                {c.label}
              </option>
            ))}
          </select>
        )}
        {/* Row 36 (D10): a keep-flag, synced with the phone. */}
        <button onClick={() => store.setStarred(e, !e.starred, feed)} aria-pressed={!!e.starred}>
          {e.starred ? "★ Starred" : "☆ Star"}
        </button>
        <button onClick={() => setSending(true)}>Send to a friend</button>
      </div>
      {people.length > 0 && (
        <div className="actions">
          {[...new Set(people.map((p) => p.name))].slice(0, 4).map((name) => (
            <button key={name} title="Their new episodes on other shows show up in Friends and alerts" onClick={act(() => void social.follow(name).catch(() => {}))}>
              Follow {name}
            </button>
          ))}
        </div>
      )}
      {extras?.partButton && extras.earlierParts && extras.earlierParts.length > 0 && (
        <div className="actions">
          <button
            onClick={triage(() => {
              const all = store.getState().episodes;
              const order = queueEarlierFirst(store.queue().map((q) => q.id), e.id, extras.earlierParts!);
              // Earlier parts and this one join the queue (and leave New Episodes) in that order.
              store.queueManyAt(order, [...extras.earlierParts!, e.id].map((id) => all.get(id) ?? (id === e.id ? e : undefined)).filter((x): x is EpisodeRow => !!x));
            })}
          >
            {extras.partButton}
          </button>
        </div>
      )}
      {(older?.rows.length || newer?.rows.length) ? (
        <div className="actions">
          {/* The list is newest first, so newer episodes are above this one and older below. */}
          {!!newer?.rows.length && <button onClick={() => markRangePlayed("newer")}>Mark newer played</button>}
          {!!older?.rows.length && <button onClick={() => markRangePlayed("older")}>Mark older played</button>}
        </div>
      ) : null}
      {n.available && (
        <div className="actions">
          <button onClick={act(() => navHolder.current?.open({ name: "transcript", episodeId: e.id }))}>
            {transcribing?.kind === "running" ? "Transcript (transcribing…)" : bookmarkCount ? `Transcript · ${bookmarkCount} bookmark${bookmarkCount === 1 ? "" : "s"}` : "Transcript"}
          </button>
          {hasTranscript && <PlayHighlightsButton episode={e} podcastTitle={podcastTitle ?? feed?.title ?? ""} onStarted={onClose} />}
          {!hasTranscript && !e.transcript_url && transcribing?.kind !== "running" && (
            <button
              title="Uses your free Deepgram credit; keep the page open while it runs (about a minute)"
              onClick={act(() => {
                void notes.transcribeWithGemini(e);
                navHolder.current?.open({ name: "transcript", episodeId: e.id });
              })}
            >
              Transcribe
            </button>
          )}
        </div>
      )}
      <div className="notes" dangerouslySetInnerHTML={{ __html: safeHtml(e.description) }} />
    </Sheet>
  );
}

// ---------------------------------------------------------------- dialogs (row 31, G7)

const FOCUSABLE = 'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';
/** Open sheets, newest last: Escape and Tab belong to the top one only. */
const openSheets: HTMLElement[] = [];

/**
 * A sheet that behaves as a proper dialog: aria-modal, focus moves in when it opens (to the first
 * control, or an autoFocus field), Tab stays inside, Escape or a click on the dimmed area closes it,
 * and focus returns to whatever opened it.
 */
export function Sheet({ label, className, onClose, children }: { label: string; className?: string; onClose: () => void; children: React.ReactNode }) {
  const ref = useRef<HTMLDivElement>(null);
  const closeRef = useRef(onClose);
  closeRef.current = onClose;
  // What had focus before the sheet: read while rendering, before an autoFocus field inside takes it.
  const openerRef = useRef<HTMLElement | null | undefined>(undefined);
  if (openerRef.current === undefined) openerRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    const opener = openerRef.current;
    openSheets.push(el);
    if (!el.contains(document.activeElement)) (el.querySelector<HTMLElement>(FOCUSABLE) ?? el).focus({ preventScroll: true });
    const onKey = (ev: KeyboardEvent) => {
      if (openSheets[openSheets.length - 1] !== el) return;
      if (ev.key === "Escape") {
        ev.preventDefault();
        closeRef.current();
      } else if (ev.key === "Tab") {
        const items = Array.from(el.querySelectorAll<HTMLElement>(FOCUSABLE)).filter((x) => x.offsetParent !== null || x === document.activeElement);
        if (!items.length) {
          ev.preventDefault();
          el.focus();
          return;
        }
        const first = items[0];
        const last = items[items.length - 1];
        const at = document.activeElement;
        if (ev.shiftKey && (at === first || at === el)) {
          ev.preventDefault();
          last.focus();
        } else if (!ev.shiftKey && (at === last || !el.contains(at))) {
          ev.preventDefault();
          first.focus();
        }
      }
    };
    document.addEventListener("keydown", onKey);
    return () => {
      document.removeEventListener("keydown", onKey);
      const i = openSheets.indexOf(el);
      if (i >= 0) openSheets.splice(i, 1);
      if (opener && opener.isConnected) opener.focus({ preventScroll: true });
    };
  }, []);
  return (
    <div className="scrim" role="presentation" onMouseDown={(ev) => ev.target === ev.currentTarget && onClose()}>
      <div ref={ref} className={`sheet ${className ?? ""}`} role="dialog" aria-modal="true" aria-label={label} tabIndex={-1}>
        {children}
      </div>
    </div>
  );
}

/** Copies text to the clipboard (with a fallback for older browsers). */
export async function copyText(text: string) {
  try {
    await navigator.clipboard.writeText(text);
  } catch {
    const t = document.createElement("textarea");
    t.value = text;
    document.body.appendChild(t);
    t.select();
    document.execCommand("copy");
    t.remove();
  }
}

/** A player error, with a button that copies everything needed to look into it (plus recent errors). */
export function PlayerError({ className }: { className?: string }) {
  const p = player.usePlayer();
  const [copied, setCopied] = useState(false);
  if (!p.error) return null;
  const copy = async () => {
    const earlier = player.errorLog().slice(1, 6);
    const text = [p.errorDetails ?? p.error, ...(earlier.length ? ["", "Earlier errors in this browser:", ...earlier.map((e) => "---\n" + e)] : [])].join("\n");
    await copyText(text);
    setCopied(true);
    window.setTimeout(() => setCopied(false), 2000);
  };
  return (
    <div className={`player-error ${className ?? ""}`}>
      <span className="error small" title={p.error}>
        {p.error}
      </span>
      <button className="text small" title="Copy the error details to paste into a message" onClick={() => void copy()}>
        {copied ? "Copied" : "Copy details"}
      </button>
    </div>
  );
}
