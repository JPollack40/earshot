// Row 34, "Where was I, first steps" (same rules as the phone's HistoryScreen.kt, maths in ../history.ts).
//  - D2: Recently played, every episode touched (finished or not) by day, with how far and on which
//    device, searchable. Today and yesterday are open; older days are collapsed under their header.
//  - B1: the player's History button, this episode's recent positions; click one to go there.

import { useEffect, useMemo, useState } from "react";
import * as H from "../history";
import * as player from "../player";
import * as store from "../store";
import { formatClock, formatDuration } from "../util";
import { PodcastLink, playEpisode, type Nav } from "./common";
import { Glyph } from "./Icons";

const time = (ms: number) => new Date(ms).toLocaleTimeString(undefined, { hour: "numeric", minute: "2-digit" });

function dayTitle(dayStart: number): string {
  const today = H.startOfDay(Date.now());
  const yesterday = H.startOfDay(today - 1);
  if (dayStart === today) return "Today";
  if (dayStart === yesterday) return "Yesterday";
  const d = new Date(dayStart);
  const sameYear = d.getFullYear() === new Date().getFullYear();
  return d.toLocaleDateString(undefined, { weekday: "long", month: "long", day: "numeric", ...(sameYear ? {} : { year: "numeric" }) });
}

function whenLabel(ms: number): string {
  const day = H.startOfDay(ms);
  const today = H.startOfDay(Date.now());
  const d = day === today ? "Today" : day === H.startOfDay(today - 1) ? "Yesterday" : new Date(ms).toLocaleDateString(undefined, { weekday: "short", month: "short", day: "numeric" });
  return `${d} ${time(ms)}`;
}

const NOT_SET_UP = /does not exist|could not find the|schema cache/i;

export function RecentlyPlayedPage({ nav }: { nav: Nav }) {
  const s = store.useStore();
  const [rows, setRows] = useState<H.HistoryListen[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [query, setQuery] = useState("");
  const [toggled, setToggled] = useState<Map<number, boolean>>(() => new Map());
  const [message, setMessage] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    H.loadHistory()
      .then((r) => !cancelled && setRows(r))
      .catch((e) => {
        if (cancelled) return;
        const msg = e instanceof Error ? e.message : String(e);
        setError(NOT_SET_UP.test(msg) ? "The listening history table isn't set up yet (run 003_automation_playlists.sql)." : msg);
        setRows([]);
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const days = useMemo(() => (rows ? H.groupByDay(rows, query) : null), [rows, query]);
  const yesterday = H.startOfDay(H.startOfDay(Date.now()) - 1);

  const play = (id: string) => {
    const e = store.getState().episodes.get(id);
    if (!e) {
      setMessage("That episode isn't in your library any more");
      return;
    }
    playEpisode(e);
  };

  return (
    <>
      <header className="bar">
        <button className="icon" title="Back" onClick={nav.back}>
          <Glyph name="arrowLeft" text="←" />
        </button>
        <h1 className="grow ellipsis">Recently played</h1>
      </header>
      <div className="subbar">
        <input
          className="search grow"
          placeholder="Search episodes and podcasts"
          aria-label="Search Recently played"
          value={query}
          onChange={(ev) => setQuery(ev.target.value)}
          onKeyDown={(ev) => ev.key === "Escape" && setQuery("")}
        />
        {query && (
          <button className="text" onClick={() => setQuery("")}>
            Clear
          </button>
        )}
      </div>
      {message && (
        <div className="subbar small">
          <span className="error">{message}</span>
          <span className="spacer" />
          <button className="text" onClick={() => setMessage(null)}>
            OK
          </button>
        </div>
      )}
      {error && <div className="empty error">{error}</div>}
      {days == null && <div className="empty">Loading…</div>}
      {days && !days.length && !error && (
        <div className="empty">{query.trim() ? `Nothing played matches "${query.trim()}".` : "Nothing played yet. Episodes you listen to on the web, the phone or in the car show up here."}</div>
      )}
      <section className="list history">
        {days?.map((day, i) => {
          const open = query.trim() !== "" || (toggled.get(day.dayStart) ?? H.openByDefault(i, day.dayStart, yesterday));
          const listened = day.episodes.reduce((n, e) => n + e.listenedMs, 0);
          return (
            <div key={day.dayStart} className="history-day">
              <button
                className="row history-head"
                aria-expanded={open}
                onClick={() => setToggled((m) => new Map(m).set(day.dayStart, !open))}
              >
                <div className="row-main">
                  <div className="title">{dayTitle(day.dayStart)}</div>
                  <div className="meta">
                    {day.episodes.length} episode{day.episodes.length === 1 ? "" : "s"} · {formatDuration(listened) || "under a minute"}
                  </div>
                </div>
                <span className={`history-caret ${open ? "open" : ""}`} aria-hidden="true">
                  ›
                </span>
              </button>
              {open &&
                day.episodes.map((e) => {
                  const ep = s.episodes.get(e.episodeId);
                  return (
                    <div key={e.episodeId} className="row history-row">
                      <button className="row-main" title="Play" onClick={() => play(e.episodeId)}>
                        <div className="title">{e.episodeTitle || ep?.title || "Episode"}</div>
                        <div className="meta">
                          {time(e.lastAt)} · {H.howFar(e.lastPositionMs, ep?.duration_ms ?? 0, !!ep?.played)} · {e.devices.map(H.deviceLabel).join(", ")}
                        </div>
                      </button>
                      <div className="meta history-pod">
                        <PodcastLink feedUrl={e.feedUrl} title={e.podcastTitle} />
                      </div>
                    </div>
                  );
                })}
            </div>
          );
        })}
      </section>
    </>
  );
}

/** B1: "History" in the player, this episode's recent positions (from the listening history). */
export function HistoryButton({ className }: { className?: string }) {
  const p = player.usePlayer();
  const [open, setOpen] = useState(false);
  if (!p.episode) return null;
  return (
    <>
      <button className={className ?? "chip"} title="Where was I: this episode's recent positions" onClick={() => setOpen(true)}>
        <Glyph name="history" text="⟲" />
        <span>History</span>
      </button>
      {open && <HistorySheet episodeId={p.episode.id} onClose={() => setOpen(false)} />}
    </>
  );
}

function HistorySheet({ episodeId, onClose }: { episodeId: string; onClose: () => void }) {
  const [points, setPoints] = useState<H.TrailPoint[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    const now = player.snapshot();
    const current = now.episode?.id === episodeId ? now.positionMs : null;
    H.loadEpisodeHistory(episodeId)
      .then((rows) => !cancelled && setPoints(H.trail(rows, [], current)))
      .catch((e) => {
        if (cancelled) return;
        setError(e instanceof Error ? e.message : String(e));
        setPoints([]);
      });
    return () => {
      cancelled = true;
    };
  }, [episodeId]);

  useEffect(() => {
    const onKey = (ev: KeyboardEvent) => ev.key === "Escape" && onClose();
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  const go = (ms: number) => {
    player.seekTo(ms);
    onClose();
  };

  return (
    <div className="scrim" role="presentation" onClick={onClose}>
      <div className="sheet history-sheet" role="dialog" aria-label="Where was I" onClick={(e) => e.stopPropagation()}>
        <div className="sheet-title">Where was I</div>
        {error && <div className="meta error">{error}</div>}
        {points == null && <div className="meta">Loading…</div>}
        {points && !points.length && !error && <div className="meta">No earlier places in this episode yet. Places where you stopped or started listening show up here.</div>}
        {points?.map((pt) => (
          <button key={`${pt.at}-${pt.kind}-${pt.positionMs}`} className="row history-point" title={`Go to ${formatClock(pt.positionMs)}`} onClick={() => go(pt.positionMs)}>
            <span className="time">{formatClock(pt.positionMs)}</span>
            <span className="row-main">
              <span className="title">
                {pt.kind === "STOPPED" ? "Stopped here" : pt.kind === "STARTED" ? "Started here" : `Jumped to ${formatClock(pt.toMs ?? 0)}`} ({pt.kind === "LEFT" ? pt.detail : H.deviceLabel(pt.detail).toLowerCase()})
              </span>
              <span className="meta">{whenLabel(pt.at)}</span>
            </span>
          </button>
        ))}
        <div className="actions">
          <button className="text" onClick={onClose}>
            Close
          </button>
        </div>
      </div>
    </div>
  );
}
