// Row 36: triage and library extras on the web player (the phone has the same, see TriageLists.kt).
// New Episodes: date headings and "New since" (D7), the details sheet moves on (D8), by show and quick
// filters that say what they hide (D6), Part / Rerun labels (D11, D12), "why it's here" (D13).
// Queue: one-shot sorts with Undo (D5) and Loose ends (D14). Podcasts: the pinned shows' order (D16).
import { useEffect, useMemo, useState } from "react";
import * as store from "../store";
import * as T from "../triage";
import * as prefs from "../triagePrefs";
import type { EpisodeRow } from "../types";
import { formatDate, formatDuration } from "../util";
import { Art, EpisodeItem, EpisodeSheet, playEpisode, type SheetExtras } from "./common";
import { Glyph } from "./Icons";

export interface RowNotes extends SheetExtras {
  why?: string | null;
}

/** Part, rerun and "why it's here" for each New Episode, from the synced episodes of its show. */
export function useInboxNotes(s: store.State, inbox: EpisodeRow[]): Map<string, RowNotes> {
  return useMemo(() => {
    const shows = new Set(inbox.map((e) => e.feed_url));
    const byShow = new Map<string, T.TriageEp[]>();
    for (const e of s.episodes.values()) {
      if (!shows.has(e.feed_url)) continue;
      const list = byShow.get(e.feed_url) ?? [];
      list.push(T.fromRow(e));
      byShow.set(e.feed_url, list);
    }
    const out = new Map<string, RowNotes>();
    for (const group of byShow.values()) {
      const parts = T.partInfos(group);
      const byId = new Map(group.map((g) => [g.id, g]));
      for (const e of group) {
        if (!e.inInbox) continue;
        const part = parts.get(e.id);
        const rerun = T.rerun(e, group);
        const original = rerun?.originalId ? byId.get(rerun.originalId) : undefined;
        out.set(e.id, {
          chips: [part ? T.partLabel(part) : "", rerun ? "Rerun" : ""].filter(Boolean),
          rerunNote: original && T.playedOriginal(original) ? `You played the original on ${formatDate(original.lastPlayedAt ?? 0)}` : null,
          partButton: part ? T.partQueueLabel(T.partNumbers(part.earlierUnplayed, group)) : null,
          earlierParts: part?.earlierUnplayed ?? [],
          why: T.whyHere(e, group),
        });
      }
    }
    return out;
  }, [s.version, inbox.length]);
}

function sinceLabel(at: number): string {
  const d = new Date(at);
  const within = Date.now() - at < 6 * T.DAY_MS;
  const time = d.toLocaleTimeString(undefined, { hour: "2-digit", minute: "2-digit" });
  return within ? `${d.toLocaleDateString(undefined, { weekday: "short" })} ${time}` : `${formatDate(at)} ${time}`;
}

export function NewEpisodesTab({ inbox, titleOf, artOf, tidy }: { inbox: EpisodeRow[]; titleOf: (f: string) => string | undefined; artOf: (f: string) => string | null | undefined; tidy: React.ReactNode }) {
  const s = store.useStore();
  const [view, setView] = useState(prefs.getInboxView);
  const [autoAdvance, setAutoAdvance] = useState(prefs.getAutoAdvance);
  const [whyOn, setWhyOn] = useState(prefs.getWhyHere);
  const [optionsOpen, setOptionsOpen] = useState(false);
  const [openId, setOpenId] = useState<string | null>(null);
  const [snoozedOpen, setSnoozedOpen] = useState(false);
  const snoozed = store.snoozed(s);
  const [expanded, setExpanded] = useState<Set<string>>(new Set());
  // D7: read when the tab opens and kept while she is here; moved on when she leaves it.
  const [lastLooked] = useState(prefs.getLastLooked);
  useEffect(() => () => prefs.setLastLooked(Date.now()), []);
  const notes = useInboxNotes(s, inbox);

  const change = (v: prefs.InboxView) => {
    setView(v);
    prefs.setInboxView(v);
  };
  const byId = new Map(inbox.map((e) => [e.id, e]));
  const pinnedShows = new Set(store.library(s).filter((p) => p.pinned).map((p) => p.feed_url));
  const triage = inbox.map((e) => T.fromRow(e, { showTitle: titleOf(e.feed_url) ?? "", pinned: pinnedShows.has(e.feed_url) }));
  const filtered = T.inboxFilter(triage, view.pinned, view.short, false);
  const entries = T.inboxEntries(filtered.shown, T.todayStart(), lastLooked);
  const groups = T.groupByShow(filtered.shown);
  const shownIds = view.byShow ? groups.flatMap((g) => g.episodes.map((e) => e.id)) : entries.flatMap((x) => (x.kind === "item" ? [x.ep.id] : []));
  const filtering = view.pinned || view.short;
  const rowsOf = (ids: string[]) => ids.map((id) => byId.get(id)).filter((x): x is EpisodeRow => !!x);

  const item = (e: EpisodeRow) => {
    const n = notes.get(e.id);
    return (
      <EpisodeItem
        key={e.id}
        e={e}
        podcastTitle={titleOf(e.feed_url)}
        art={artOf(e.feed_url)}
        chips={n?.chips}
        why={whyOn ? n?.why : null}
        onOpen={() => setOpenId(e.id)}
        extra={
          <>
            <button className="icon" title="Add to the end of the queue" onClick={() => store.queueLast(e)}>
              <Glyph name="queueLast" text="⤓" />
            </button>
            <button className="icon" title="Archive" onClick={() => store.archive(e)}>
              <Glyph name="close" text="✕" />
            </button>
          </>
        }
      />
    );
  };

  const open = openId ? byId.get(openId) : undefined;
  const index = openId ? shownIds.indexOf(openId) : -1;

  return (
    <section className="list">
      <div className="subbar">
        <span className="muted small">{inbox.length ? `${inbox.length} new` : ""}</span>
        <span className="spacer" />
        {tidy}
        <button className="text" aria-expanded={optionsOpen} onClick={() => setOptionsOpen(!optionsOpen)}>
          View
        </button>
        {inbox.length > 0 &&
          (filtering ? (
            // Only what is shown: the filters never act on what they hide.
            <button className="text" disabled={!filtered.shown.length} onClick={() => store.archiveMany(rowsOf(filtered.shown.map((x) => x.id)))}>
              Archive shown
            </button>
          ) : (
            <button className="text" onClick={store.archiveAll}>
              Archive all
            </button>
          ))}
      </div>
      <div className="chip-bar">
        <button className={`filter-chip ${view.byShow ? "on" : ""}`} aria-pressed={view.byShow} onClick={() => change({ ...view, byShow: !view.byShow })}>
          By show
        </button>
        <button className={`filter-chip ${view.pinned ? "on" : ""}`} aria-pressed={view.pinned} onClick={() => change({ ...view, pinned: !view.pinned })}>
          Pinned
        </button>
        <button className={`filter-chip ${view.short ? "on" : ""}`} aria-pressed={view.short} onClick={() => change({ ...view, short: !view.short })}>
          Short
        </button>
      </div>
      {optionsOpen && (
        <div className="panel">
          <label className="tick">
            <input
              type="checkbox"
              checked={autoAdvance}
              onChange={(ev) => {
                setAutoAdvance(ev.target.checked);
                prefs.setAutoAdvance(ev.target.checked);
              }}
            />
            After Queue or Archive in an episode's details, open the next one
          </label>
          <label className="tick">
            <input
              type="checkbox"
              checked={whyOn}
              onChange={(ev) => {
                setWhyOn(ev.target.checked);
                prefs.setWhyHere(ev.target.checked);
              }}
            />
            Show "why it's here" lines
          </label>
        </div>
      )}
      {filtered.text && (
        <div className="subbar">
          <span className="accent small">{filtered.text}</span>
          <span className="spacer" />
          <button className="text" onClick={() => change({ ...view, pinned: false, short: false })}>
            Show all
          </button>
        </div>
      )}
      {inbox.length === 0 && <div className="empty">All caught up. New episodes from your podcasts show up here.</div>}
      {!view.byShow &&
        entries.map((x) =>
          x.kind === "heading" ? (
            <div key={`h:${x.label}`} className="list-heading">
              {x.label}
            </div>
          ) : x.kind === "new" ? (
            <div key="new-since" className="new-since">
              <span>
                New since {sinceLabel(lastLooked)} · {x.count}
              </span>
            </div>
          ) : (
            byId.get(x.ep.id) && item(byId.get(x.ep.id)!)
          ),
        )}
      {view.byShow &&
        groups.map((g) => {
          const isOpen = expanded.has(g.show);
          const eps = rowsOf(g.episodes.map((e) => e.id));
          return (
            <div key={`g:${g.show}`}>
              <div className="row show-group">
                <Art url={artOf(g.show)} size={36} />
                <button
                  className="row-main"
                  aria-expanded={isOpen}
                  onClick={() => {
                    const next = new Set(expanded);
                    if (isOpen) next.delete(g.show);
                    else next.add(g.show);
                    setExpanded(next);
                  }}
                >
                  <div className="title">{g.showTitle || titleOf(g.show)}</div>
                  <div className="meta">
                    {g.episodes.length} new · newest {formatDate(g.episodes[0].pubDate ?? 0)} {isOpen ? "▴" : "▾"}
                  </div>
                </button>
                {/* Oldest first, so a show's episodes play in order. */}
                <button className="text" onClick={() => store.queueManyLast([...eps].reverse())}>
                  Queue all
                </button>
                <button className="text" onClick={() => store.archiveMany(eps)}>
                  Archive all
                </button>
                {eps.length > 1 && (
                  <button className="text" onClick={() => store.archiveMany(eps.slice(1))}>
                    Keep newest
                  </button>
                )}
              </div>
              {isOpen && eps.map(item)}
            </div>
          );
        })}
      {snoozed.length > 0 && (
        <>
          <button className="text" aria-expanded={snoozedOpen} onClick={() => setSnoozedOpen(!snoozedOpen)}>
            Snoozed ({snoozed.length}) {snoozedOpen ? "▴" : "▾"}
          </button>
          {snoozedOpen &&
            snoozed.map((e) => (
              <div key={`z:${e.id}`} className="row">
                <Art url={e.image_url ?? artOf(e.feed_url)} size={36} />
                <div className="row-main">
                  <div className="title">{e.title}</div>
                  <div className="meta">
                    {titleOf(e.feed_url)} · back {formatDate(e.snoozed_until!)}
                  </div>
                </div>
                <button className="text" onClick={() => store.wake(e)}>
                  Bring back
                </button>
              </div>
            ))}
        </>
      )}
      {open && (
        <EpisodeSheet
          e={s.episodes.get(open.id) ?? open}
          podcastTitle={titleOf(open.feed_url)}
          extras={notes.get(open.id)}
          stepper={
            index >= 0
              ? {
                  index,
                  total: shownIds.length,
                  onPrev: index > 0 ? () => setOpenId(shownIds[index - 1]) : undefined,
                  onNext: index < shownIds.length - 1 ? () => setOpenId(shownIds[index + 1]) : undefined,
                  advance: autoAdvance ? () => setOpenId(T.advanceTarget(shownIds, open.id)) : undefined,
                }
              : undefined
          }
          onClose={() => setOpenId(null)}
        />
      )}
    </section>
  );
}

/** D5: one-shot queue sorts, with Undo (puts the old order back). */
export function QueueSortBar({ queue, titleOf, playingId }: { queue: EpisodeRow[]; titleOf: (f: string) => string | undefined; playingId?: string }) {
  const [undo, setUndo] = useState<{ order: string[]; label: string } | null>(null);
  const [keep, setKeep] = useState<number | null>(null);
  if (queue.length < 2 && !undo) return null;
  const keepTop = keep ?? (queue[0]?.id === playingId ? 1 : 0);
  const sort = (how: T.QueueSort) => {
    const before = queue.map((e) => e.id);
    const after = T.sortQueue(
      queue.map((e) => T.fromRow(e, { showTitle: titleOf(e.feed_url) ?? "" })),
      how,
      keepTop,
    );
    if (after.join() === before.join()) {
      setUndo(null);
      return;
    }
    store.setQueueOrder(after);
    setUndo({ order: before, label: T.QUEUE_SORT_LABELS[how].toLowerCase() });
  };
  return (
    <div className="subbar">
      <label className="small">
        Sort once{" "}
        <select
          value=""
          onChange={(ev) => {
            if (ev.target.value) sort(ev.target.value as T.QueueSort);
          }}
        >
          <option value="">Choose…</option>
          {(Object.keys(T.QUEUE_SORT_LABELS) as T.QueueSort[]).map((k) => (
            <option key={k} value={k}>
              {T.QUEUE_SORT_LABELS[k]}
            </option>
          ))}
        </select>
      </label>
      <label className="small" style={{ marginLeft: 12 }}>
        Keep top{" "}
        <select value={keepTop} onChange={(ev) => setKeep(Number(ev.target.value))}>
          {[0, 1, 3, 5].map((n) => (
            <option key={n} value={n}>
              {n === 0 ? "none" : n}
            </option>
          ))}
        </select>
      </label>
      <span className="spacer" />
      {undo && (
        <>
          <span className="muted small">Sorted: {undo.label}</span>
          <button
            className="text"
            onClick={() => {
              store.setQueueOrder(undo.order);
              setUndo(null);
            }}
          >
            Undo
          </button>
        </>
      )}
    </div>
  );
}

/** D14: Loose ends, a small row in Continue listening. No notification. */
export function LooseEnds({ continuing, titleOf, artOf }: { continuing: EpisodeRow[]; titleOf: (f: string) => string | undefined; artOf: (f: string) => string | null | undefined }) {
  const [letGo, setLetGo] = useState(prefs.getLetGo);
  const [lastLetGo, setLastLetGo] = useState<string | null>(null);
  const ends = T.looseEnds(continuing.map((e) => T.fromRow(e)), Date.now(), new Set(letGo)).slice(0, 3);
  const save = (ids: string[]) => {
    setLetGo(ids);
    prefs.setLetGo(ids);
  };
  if (!ends.length && !lastLetGo) return null;
  return (
    <>
      <div className="subbar">
        <span className="muted small">Loose ends · nearly finished, untouched for 3 days</span>
        <span className="spacer" />
        {lastLetGo && (
          <button
            className="text"
            onClick={() => {
              save(letGo.filter((id) => id !== lastLetGo));
              setLastLetGo(null);
            }}
          >
            Undo let go
          </button>
        )}
      </div>
      {ends.map((t) => {
        const e = continuing.find((c) => c.id === t.id)!;
        return (
          <EpisodeItem
            key={`l:${e.id}`}
            e={e}
            podcastTitle={titleOf(e.feed_url)}
            art={artOf(e.feed_url)}
            extra={
              <span className="loose-actions">
                <span className="muted small">{formatDuration(Math.max(0, e.duration_ms - e.position_ms))} left</span>
                <button className="text" onClick={() => playEpisode(e)}>
                  Finish
                </button>
                <button className="text" onClick={() => store.setPlayed(e, true)}>
                  Mark played
                </button>
                <button
                  className="text"
                  title="Stop offering it here; it stays in Continue listening"
                  onClick={() => {
                    save([...letGo, e.id]);
                    setLastLetGo(e.id);
                  }}
                >
                  Let go
                </button>
              </span>
            }
          />
        );
      })}
    </>
  );
}

/** The ids [LooseEnds] shows, so Continue listening doesn't list them twice. */
export function looseEndIds(continuing: EpisodeRow[]): Set<string> {
  return new Set(T.looseEnds(continuing.map((e) => T.fromRow(e)), Date.now(), new Set(prefs.getLetGo())).slice(0, 3).map((e) => e.id));
}

/** D16: the pinned shows' order (the phone and the car follow it). */
export function PinnedOrder() {
  const s = store.useStore();
  const pinned = store.library(s).filter((p) => p.pinned);
  if (pinned.length < 2) return <div className="panel muted small">Pin two or more shows to put them in your own order.</div>;
  return (
    <div className="panel pinned-order">
      <div className="muted small wide">Pinned shows come first, in this order, here, on the phone and in the car.</div>
      {pinned.map((p, i) => (
        <div key={p.feed_url} className="row wide">
          <Art url={p.image_url} size={32} />
          <span className="row-main ellipsis">{p.title}</span>
          <button className="icon" title="Move up" aria-label={`Move ${p.title} up`} disabled={i === 0} onClick={() => store.movePinned(p.feed_url, -1)}>
            ↑
          </button>
          <button className="icon" title="Move down" aria-label={`Move ${p.title} down`} disabled={i === pinned.length - 1} onClick={() => store.movePinned(p.feed_url, 1)}>
            ↓
          </button>
        </div>
      ))}
    </div>
  );
}
