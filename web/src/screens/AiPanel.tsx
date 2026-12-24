import { useState } from "react";
import { AD_SKIP_LABELS, AD_TO_END, askEpisode, generate, useAiState, useEpisodeAi, type AiKind, type EpisodeAnswer } from "../ai";
import type { Chapter } from "../feed";
import { parseTopics, sameTopic, unchecked } from "../skipSpans";
import { PlayHighlightsButton } from "./Highlights";
import * as notes from "../notes";
import * as player from "../player";
import * as store from "../store";
import type { EpisodeRow, PlaybackDefaults } from "../types";
import { formatClock } from "../util";

/**
 * Phase 11: a summary with key moments, chapters and ads, made on request from the playing
 * episode's transcript by Gemini (on the server). Shared with the phone. Times jump there.
 */
export function AiPanel({ episode, podcastTitle, prefs, chapters }: { episode: EpisodeRow; podcastTitle: string; prefs: PlaybackDefaults; chapters: Chapter[] }) {
  const ai = useEpisodeAi(episode.id);
  const s = useAiState();
  const key = (k: AiKind) => `${episode.id}|${k}`;
  const busy = (k: AiKind) => s.running.has(key(k));
  const err = (k: AiKind) => s.errors.get(key(k));
  // Phase 19 (A6): Find ads also looks for the muted topics this episode hasn't been checked for.
  const muted = store.useStore().defaults.mutedTopics ?? [];
  const left = unchecked(muted, ai.topics?.asked ?? []);
  const topicsHere = (ai.topics?.spans ?? []).filter((t) => muted.some((m) => sameTopic(m, t.label)));
  const [topicText, setTopicText] = useState<string | null>(null);
  const make = async (k: AiKind) => {
    await generate(episode, podcastTitle, k, k === "topics" ? muted : undefined);
    if (k === "ads" && left.length) await generate(episode, podcastTitle, "topics", muted);
  };
  const hasOwn = chapters.length > 0 && !chapters.some((c) => c.generated);
  // Own transcript: a feed transcript can leave out the ads, so offer one made by Deepgram.
  const n = notes.useNotes();
  const feedTranscript = n.transcripts.get(episode.id)?.source === "feed";
  const transcribing = n.transcribing.get(episode.id);
  // Phase 13: Ask about this episode (kept while this episode is shown).
  const [question, setQuestion] = useState("");
  const [answer, setAnswer] = useState<(EpisodeAnswer & { episodeId: string }) | null>(null);
  const [asking, setAsking] = useState(false);
  const [askError, setAskError] = useState<string | null>(null);
  const ask = () => {
    const q = question.trim();
    if (!q || asking) return;
    setAsking(true);
    setAskError(null);
    askEpisode(episode, podcastTitle, q)
      .then((a) => setAnswer({ ...a, episodeId: episode.id }))
      .catch((e: unknown) => setAskError(e instanceof Error ? e.message : String(e)))
      .finally(() => setAsking(false));
  };

  const Button = ({ kind, label, again }: { kind: AiKind; label: string; again: boolean }) => (
    <>
      <button className="chip" disabled={busy(kind)} onClick={() => void make(kind)}>
        {busy(kind) ? "Working…" : again ? `${label} again` : label}
      </button>
      {err(kind) && <div className="error small">{err(kind)}</div>}
    </>
  );

  return (
    <div className="ai-panel">
      <div className="muted small">Made by Gemini from this episode's transcript (it needs a timed transcript). It can make mistakes.</div>

      <h5>Ask about this episode</h5>
      <form
        className="ai-ask"
        onSubmit={(ev) => {
          ev.preventDefault();
          ask();
        }}
      >
        <input value={question} placeholder="e.g. What did they say about sleep?" onChange={(ev) => setQuestion(ev.target.value)} />
        <button className="chip" type="submit" disabled={asking || !question.trim()}>
          {asking ? "Working…" : "Ask"}
        </button>
      </form>
      {askError && <div className="error small">{askError}</div>}
      {answer && answer.episodeId === episode.id && (
        <>
          <div className="muted small">{answer.question}</div>
          {answer.answer
            .split("\n")
            .filter((t) => t.trim())
            .map((t, i) => (
              <p key={i}>{t.trim()}</p>
            ))}
          {answer.quotes.map((q, i) => (
            <button
              key={i}
              className={q.found === false ? "ai-time ai-quote-missing" : "ai-time"}
              onClick={() => player.seekTo(q.atMs)}
              title={q.found === true ? "Found in the transcript" : q.found === false ? "Not found in the transcript near this time" : undefined}
            >
              <span className="time">{formatClock(q.atMs)}</span>
              {q.found === true && (
                <span className="ai-quote-tick" aria-label="Found in the transcript">
                  ✓{" "}
                </span>
              )}
              “{q.text}”
              {q.found === false && <span className="ai-quote-note"> not found in the transcript</span>}
            </button>
          ))}
        </>
      )}

      <h5>Summary</h5>
      {ai.summary && (
        <>
          {ai.summary.text
            .split("\n")
            .filter((t) => t.trim())
            .map((t, i) => (
              <p key={i}>{t.trim()}</p>
            ))}
          {ai.summary.points.map((p) => (
            <button key={p.atMs} className="ai-time" onClick={() => player.seekTo(p.atMs)}>
              <span className="time">{formatClock(p.atMs)}</span> {p.text}
            </button>
          ))}
        </>
      )}
      <Button kind="summary" label="Summarise this episode" again={!!ai.summary} />

      <h5>Mentioned in this episode</h5>
      {ai.mentions?.length === 0 && <div className="muted small">Nothing to look up was found in this episode.</div>}
      {ai.mentions?.map((m) => (
        <button key={`${m.atMs}:${m.name}`} className="ai-time" onClick={() => player.seekTo(m.atMs)}>
          <span className="time">{formatClock(m.atMs)}</span> {m.name} ({m.type}){m.note && `: ${m.note}`}
        </button>
      ))}
      <Button kind="mentions" label="Find mentions" again={!!ai.mentions} />

      <h5>Highlights</h5>
      <div className="muted small">Plays only the key passages, about 5 minutes in all. Your place in the episode doesn't move.</div>
      {ai.highlights?.map((h) => (
        <button key={h.startMs} className="ai-time" onClick={() => player.seekTo(h.startMs)}>
          <span className="time">{formatClock(h.startMs)}</span> {h.label || "Highlight"} ({formatClock(h.endMs - h.startMs)})
        </button>
      ))}
      <PlayHighlightsButton episode={episode} podcastTitle={podcastTitle} className="chip" />

      <h5>Muted topics</h5>
      <div className="muted small">
        {!muted.length
          ? "Name topics you'd rather not hear, and a Skip topic button shows where they come up. Never skipped by itself."
          : left.length
            ? `Not checked yet for: ${left.join(", ")}.`
            : topicsHere.length
              ? "A Skip topic button shows at these places."
              : "None of your muted topics came up."}
      </div>
      {topicsHere.map((t) => (
        <button key={t.startMs} className="ai-time" onClick={() => player.seekTo(t.startMs)}>
          <span className="time">{formatClock(t.startMs)}</span> {t.label} ({formatClock(t.endMs - t.startMs)})
        </button>
      ))}
      {muted.length > 0 && (
        <button className="chip" disabled={busy("topics")} onClick={() => void make("topics")}>
          {busy("topics") ? "Working…" : ai.topics ? "Look again" : "Look for muted topics"}
        </button>
      )}
      {err("topics") && <div className="error small">{err("topics")}</div>}
      {topicText == null ? (
        <button className="chip" onClick={() => setTopicText(muted.join(", "))}>
          {muted.length ? "Edit my topics" : "Add topics"}
        </button>
      ) : (
        <form
          className="ai-ask"
          onSubmit={(ev) => {
            ev.preventDefault();
            store.updateDefaults({ mutedTopics: parseTopics(topicText) });
            setTopicText(null);
          }}
        >
          <input autoFocus value={topicText} aria-label="Muted topics, separated by commas" placeholder="e.g. election, spoilers for Severance" onChange={(ev) => setTopicText(ev.target.value)} />
          <button className="chip" type="submit">
            Save
          </button>
        </form>
      )}

      <h5>Chapters</h5>
      <div className="muted small">
        {hasOwn
          ? `This episode has its own chapters (${chapters.length}), so generated ones aren't used.`
          : ai.chapters
            ? `${ai.chapters.length} chapters made from the transcript (in the chapter list).`
            : "No chapters yet. Make some from the transcript to navigate it and skip parts."}
      </div>
      {!hasOwn && <Button kind="chapters" label="Make chapters" again={!!ai.chapters} />}

      <h5>Ads</h5>
      {ai.ads && ai.ads.length === 0 && <div className="muted small">No ads were found in this episode.</div>}
      {ai.ads?.map((a) => (
        <button key={a.startMs} className="ai-time" onClick={() => player.seekTo(a.startMs)}>
          <span className="time">{formatClock(a.startMs)}</span> {a.label} ({a.endMs >= AD_TO_END ? "to the end" : formatClock(a.endMs - a.startMs)})
        </button>
      ))}
      <Button kind="ads" label="Find ads" again={!!ai.ads} />
      {feedTranscript && (
        <>
          <div className="muted small">
            This transcript came from the podcast's feed, which can leave out the ads. Make your own from the audio with Deepgram (about
            40 cents an hour of audio from your credit); the ads are found again when it's done. Keep the page open while it runs.
          </div>
          <button className="chip" disabled={transcribing?.kind === "running"} onClick={() => void notes.transcribeWithGemini(episode)}>
            {transcribing?.kind === "running" ? "Making your transcript…" : "Make my own transcript"}
          </button>
          {transcribing?.kind === "failed" && <div className="error small">{transcribing.error}</div>}
        </>
      )}
      <label className="small">
        Found ads (all episodes){" "}
        <select value={prefs.adSkip ?? "button"} onChange={(ev) => store.updateDefaults({ adSkip: ev.target.value })}>
          {Object.entries(AD_SKIP_LABELS).map(([v, l]) => (
            <option key={v} value={v}>
              {l}
            </option>
          ))}
        </select>
      </label>
    </div>
  );
}
