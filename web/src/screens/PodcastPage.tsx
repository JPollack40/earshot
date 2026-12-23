import { useEffect, useMemo, useState } from "react";
import { fetchFeed, personsSummary, type ParsedFeed } from "../feed";
import * as store from "../store";
import { SKIPS_MS, SPEEDS } from "../types";
import { plainText, safeHtml, searchTerms, skipName, snippet, speedName } from "../util";
import { useArtColor } from "../appearance";
import { Art, EpisodeItem, playEpisode, type Nav } from "./common";
import { SimilarList } from "./Browse";
import { Glyph } from "./Icons";
import { RulesPanel } from "./Playlists";
import * as T from "../triage";
import * as prefs from "../triagePrefs";
import * as notes from "../notes";
import { NamesAndTermsSheet } from "./Spelling";
import * as podcastTerms from "../terms";

export function PodcastPage({ feedUrl, nav }: { feedUrl: string; nav: Nav }) {
  const s = store.useStore();
  const podcast = store.findPodcast(feedUrl, s);
  const url = podcast?.feed_url ?? feedUrl; // the library's spelling, so episode ids match the phone's
  const [feed, setFeed] = useState<ParsedFeed | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [query, setQuery] = useState("");
  const [searchOpen, setSearchOpen] = useState(false);
  const [showSettings, setShowSettings] = useState(false);
  const [showRules, setShowRules] = useState(false);
  const [showTerms, setShowTerms] = useState(false); // row 33 (E1)
  const [descOpen, setDescOpen] = useState(false);
  const [sort, setSort] = useState<"newest" | "oldest" | "number">("newest");
  const [podTab, setPodTab] = useState<"episodes" | "similar">("episodes");

  useEffect(() => {
    let cancelled = false;
    fetchFeed(url)
      .then((f) => {
        if (cancelled) return;
        podcastTerms.rememberPeople(url, (f.persons ?? []).map((p) => p.name)); // row 33: for the suggested Names and terms
        setFeed(f);
      })
      .catch((e) => !cancelled && setError(e instanceof Error ? e.message : String(e)));
    return () => {
      cancelled = true;
    };
  }, [url]);

  // Feed episodes, with this account's listening state where it has any.
  // Season and episode numbers come from the feed when the stored copy doesn't have them (phase 10).
  const episodes = useMemo(() => {
    const list = (feed?.episodes ?? []).map((e) => {
      const stored = s.episodes.get(e.id);
      return stored ? { ...stored, season: stored.season ?? e.season, episode_no: stored.episode_no ?? e.episode_no } : e;
    });
    if (sort === "oldest") return [...list].sort((a, b) => a.pub_date - b.pub_date);
    if (sort === "number") {
      // Numbers compare as numbers (2 before 10); unnumbered episodes last, oldest first.
      return [...list].sort(
        (a, b) =>
          Number(a.episode_no == null) - Number(b.episode_no == null) ||
          (a.season ?? 0) - (b.season ?? 0) ||
          (a.episode_no ?? 0) - (b.episode_no ?? 0) ||
          a.pub_date - b.pub_date,
      );
    }
    return list;
  }, [feed, s.version, sort]);
  const hasNumbers = useMemo(() => (feed?.episodes ?? []).some((e) => e.episode_no != null), [feed]);
  const index = useMemo(() => new Map(episodes.map((e) => [e.id, plainText(e.description)])), [feed]);
  const terms = searchTerms(query);
  const shown = terms.length
    ? episodes.filter((e) => {
        const text = (e.title + "\n" + (index.get(e.id) ?? "")).toLowerCase();
        return terms.every((t) => text.includes(t));
      })
    : episodes;

  // Row 36 (D9): a filter chip, remembered per podcast; the line under it says what it hides.
  const [pageFilter, setPageFilterState] = useState<T.PageFilter>(() => prefs.getPageFilter(url));
  useEffect(() => setPageFilterState(prefs.getPageFilter(url)), [url]);
  const choose = (f: T.PageFilter) => {
    setPageFilterState(f);
    prefs.setPageFilter(url, f);
  };
  const n = notes.useNotes();
  const triage = useMemo(
    () => episodes.map((e) => T.fromRow(e, { show: "p", bookmarked: notes.bookmarks(n, e.id).length > 0 })),
    [episodes, n],
  );
  const filtered = T.pageFilter(triage, pageFilter);
  const keepIds = new Set(filtered.shown.map((e) => e.id));
  const listed = terms.length ? shown : shown.filter((e) => keepIds.has(e.id));
  // Row 36 (D12): "Part 2 of 3", and "Queue part 1 first" in the details.
  const parts = useMemo(() => T.partInfos(triage), [triage]);
  const partExtras = (id: string) => {
    const info = parts.get(id);
    if (!info) return undefined;
    return { chips: [T.partLabel(info)], partButton: T.partQueueLabel(T.partNumbers(info.earlierUnplayed, triage)), earlierParts: info.earlierUnplayed };
  };

  const subscribed = !!podcast?.subscribed;
  const trailer = feed?.trailerId ? feed.episodes.find((e) => e.id === feed.trailerId) : undefined;
  const title = feed?.title || podcast?.title || url;
  const image = feed?.imageUrl ?? podcast?.image_url;
  const tint = useArtColor(image, url);

  return (
    <>
      <header className="bar">
        <button className="icon" title="Back" onClick={nav.back}>
          <Glyph name="arrowLeft" text="←" />
        </button>
        {searchOpen ? (
          <input
            className="search"
            autoFocus
            placeholder="Search episodes and show notes"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            onKeyDown={(e) => e.key === "Escape" && (setQuery(""), setSearchOpen(false))}
          />
        ) : (
          <h1 className="ellipsis">{title}</h1>
        )}
        <span className="spacer" />
        <button className="icon" title={searchOpen ? "Close search" : "Search this podcast"} onClick={() => (setSearchOpen(!searchOpen), setQuery(""))}>
          {searchOpen ? <Glyph name="close" text="✕" /> : <Glyph name="search" text="🔍" />}
        </button>
        {subscribed && (
          <button className="icon" title="Automation: where new episodes go, tidy-up" aria-pressed={showRules} onClick={() => setShowRules(!showRules)}>
            <Glyph name="rules" text="⚡" />
          </button>
        )}
        {subscribed && (
          <button className="icon" title="Playback settings" onClick={() => setShowSettings(!showSettings)}>
            <Glyph name="sliders" text="⚙" />
          </button>
        )}
      </header>

      {terms.length > 0 ? (
        <div className="subbar muted small">
          {shown.length} of {episodes.length} episodes match
        </div>
      ) : (
        <div className="podcast-head" style={{ "--tint": tint } as React.CSSProperties}>
          <Art url={image} size={88} />
          <div className="grow">
            <div className="big">{title}</div>
            <div className="meta">{feed?.author || podcast?.author}</div>
            <div className="meta">{feed ? `${episodes.length} episodes` : error ? "" : "Loading…"}</div>
            {feed?.persons?.length ? <div className="meta">{personsSummary(feed.persons)}</div> : null}
            {feed?.complete && <div className="meta">Finished show: the phone doesn't check it for new episodes automatically.</div>}
            {podcast?.ad_trim && <div className="meta">Trimming inserted ads at the {podcast.ad_trim}</div>}
            <div className="actions">
              {feed?.fundingUrl && (
                <a className="button" href={feed.fundingUrl} target="_blank" rel="noreferrer" title={feed.fundingText ?? "Support this show"}>
                  ♥ {(feed.fundingText ?? "Support this show").slice(0, 40)}
                </a>
              )}
              <select value={sort} title="Episode order" onChange={(e) => setSort(e.target.value as typeof sort)}>
                <option value="newest">Newest first</option>
                <option value="oldest">Oldest first</option>
                {hasNumbers && <option value="number">By episode number</option>}
              </select>
              {subscribed ? (
                <>
                  <button title="Names and terms: spell names right in new transcripts" onClick={() => setShowTerms(true)}>Names and terms</button>
                  <button aria-pressed={podcast!.pinned} onClick={() => store.setPinned(podcast!.feed_url, !podcast!.pinned)}>{podcast!.pinned ? "Unpin" : "Pin to top"}</button>
                  <button onClick={() => confirm(`Unsubscribe from ${title}? Episodes in your queue stay until you play or remove them.`) && (store.unsubscribe(podcast!.feed_url), nav.back())}>
                    Unsubscribe
                  </button>
                </>
              ) : (
                <>
                  <button className="primary" disabled={!feed} onClick={() => feed && store.subscribe(url, feed)}>
                    Subscribe
                  </button>
                  {trailer && <button onClick={() => playEpisode(trailer, feed ?? undefined)}>Play trailer</button>}
                  <span className="muted small">Not subscribed. Episodes you play or queue stay in your queue until played.</span>
                </>
              )}
            </div>
          </div>
        </div>
      )}

      {showSettings && podcast && !terms.length && (
        <div className="panel">
          <div className="muted small">This podcast's playback settings. "Default" follows the app-wide setting.</div>
          <label>
            Speed{" "}
            <select value={podcast.speed ?? ""} onChange={(e) => store.updatePodcastPlayback(podcast.feed_url, { speed: e.target.value ? Number(e.target.value) : null })}>
              <option value="">Default ({speedName(s.defaults.speed)})</option>
              {SPEEDS.map((v) => (
                <option key={v} value={v}>
                  {speedName(v)}
                </option>
              ))}
            </select>
          </label>
          <TriState label="Smart Speed" value={podcast.smart_speed} def={s.defaults.smartSpeed} onChange={(v) => store.updatePodcastPlayback(podcast.feed_url, { smart_speed: v })} />
          <TriState label="Voice Boost" value={podcast.voice_boost} def={s.defaults.voiceBoost} onChange={(v) => store.updatePodcastPlayback(podcast.feed_url, { voice_boost: v })} />
          <label>
            Skip back{" "}
            <select value={podcast.skip_back_ms ?? ""} onChange={(e) => store.updatePodcastPlayback(podcast.feed_url, { skip_back_ms: e.target.value ? Number(e.target.value) : null })}>
              <option value="">Default ({skipName(s.defaults.skipBackMs)})</option>
              {SKIPS_MS.map((v) => (
                <option key={v} value={v}>
                  {skipName(v)}
                </option>
              ))}
            </select>
          </label>
          <label title="Some shows stitch ads onto every download, making the file longer than the feed says. Earshot can skip that extra time (10 s to 20 min) where this show puts its ads.">
            Trim inserted ads{" "}
            <select value={podcast.ad_trim ?? ""} onChange={(e) => store.setAdTrim(podcast.feed_url, e.target.value || null)}>
              <option value="">Off</option>
              <option value="start">At the start</option>
              <option value="end">At the end</option>
            </select>
          </label>
          <label>
            Skip forward{" "}
            <select value={podcast.skip_forward_ms ?? ""} onChange={(e) => store.updatePodcastPlayback(podcast.feed_url, { skip_forward_ms: e.target.value ? Number(e.target.value) : null })}>
              <option value="">Default ({skipName(s.defaults.skipForwardMs)})</option>
              {SKIPS_MS.map((v) => (
                <option key={v} value={v}>
                  {skipName(v)}
                </option>
              ))}
            </select>
          </label>
        </div>
      )}

      {showRules && podcast && !terms.length && <RulesPanel key={podcast.feed_url} podcast={podcast} />}
      {showTerms && podcast && <NamesAndTermsSheet feedUrl={podcast.feed_url} title={title} onClose={() => setShowTerms(false)} />}

      {!terms.length && feed?.description && (
        <div className={`notes podcast-desc ${descOpen ? "open" : ""}`} onClick={() => setDescOpen(!descOpen)} dangerouslySetInnerHTML={{ __html: safeHtml(feed.description) }} />
      )}
      {error && <div className="error pad">Couldn't load this feed: {error}</div>}

      {!terms.length && (
        <div className="pod-tabs" role="tablist">
          <button role="tab" aria-selected={podTab === "episodes"} className={podTab === "episodes" ? "on" : ""} onClick={() => setPodTab("episodes")}>
            Episodes
          </button>
          <button role="tab" aria-selected={podTab === "similar"} className={podTab === "similar" ? "on" : ""} onClick={() => setPodTab("similar")}>
            You might like
          </button>
        </div>
      )}

      {podTab === "similar" && !terms.length ? (
        <SimilarList feedUrl={url} title={feed?.title ?? podcast?.title ?? ""} nav={nav} />
      ) : (
      <section className="list">
        {!terms.length && (
          <>
            <div className="chip-bar">
              {(Object.keys(T.PAGE_FILTER_LABELS) as T.PageFilter[])
                .filter((f) => f !== "downloaded") // downloads are the phone's
                .map((f) => (
                  <button key={f} className={`filter-chip ${pageFilter === f ? "on" : ""}`} aria-pressed={pageFilter === f} onClick={() => choose(f)}>
                    {T.PAGE_FILTER_LABELS[f]}
                  </button>
                ))}
            </div>
            {filtered.text && (
              <div className="subbar">
                <span className="accent small">{filtered.text}</span>
                <span className="spacer" />
                <button className="text" onClick={() => choose("all")}>
                  Show
                </button>
              </div>
            )}
          </>
        )}
        {listed.map((e) => (
          <EpisodeItem
            key={e.id}
            e={e}
            art={image}
            feed={feed ?? undefined}
            snippet={terms.length ? snippet(index.get(e.id) ?? "", terms) : null}
            markRange={subscribed ? episodes : undefined}
            chips={partExtras(e.id)?.chips}
            sheetExtras={partExtras(e.id)}
          />
        ))}
      </section>
      )}
    </>
  );
}

function TriState({ label, value, def, onChange }: { label: string; value: boolean | null; def: boolean; onChange: (v: boolean | null) => void }) {
  return (
    <label>
      {label}{" "}
      <select value={value == null ? "" : value ? "on" : "off"} onChange={(e) => onChange(e.target.value === "" ? null : e.target.value === "on")}>
        <option value="">Default ({def ? "on" : "off"})</option>
        <option value="on">On</option>
        <option value="off">Off</option>
      </select>
    </label>
  );
}
