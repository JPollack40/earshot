import { generate, useAiState, useEpisodeAi } from "../ai";
import * as player from "../player";
import { highlightIndex } from "../skipSpans";
import * as store from "../store";
import type { EpisodeRow } from "../types";

// Phase 19 (A7): the highlights preview: only the key passages, back to back. Your place in the episode stays put.

/** "Highlight 2 of 6" with Keep playing and Stop while a preview plays; what to do with the episode after it. */
export function HighlightsControls({ className = "chip" }: { className?: string }) {
  const p = player.usePlayer();
  const h = p.highlights;
  if (h && h.episodeId === p.episode?.id) {
    const i = highlightIndex(h.ranges, p.positionMs);
    return (
      <>
        <span className="small" title={h.ranges[i]?.label}>
          Highlight {i + 1} of {h.ranges.length}
        </span>
        <button className={`${className} on`} onClick={player.keepFromHighlights}>
          Keep playing from here
        </button>
        <button className={className} onClick={() => player.endHighlights()}>
          Stop
        </button>
      </>
    );
  }
  const done = p.highlightsDone;
  if (!done) return null;
  const queued = store.episode(done.id)?.queue_position != null;
  return (
    <>
      <span className="small">That was the highlights.</span>
      <button
        className={`${className} on`}
        onClick={() => {
          player.clearHighlightsDone();
          player.play();
        }}
      >
        Play it all
      </button>
      {!queued && (
        <button
          className={className}
          onClick={() => {
            player.clearHighlightsDone();
            store.queueLast(store.episode(done.id) ?? done);
          }}
        >
          Add to queue
        </button>
      )}
      <button className={className} onClick={player.clearHighlightsDone}>
        No thanks
      </button>
    </>
  );
}

/** Plays the highlights, asking for them first when there are none yet (from the transcript, only on this click). */
export function PlayHighlightsButton({ episode, podcastTitle, className, onStarted }: { episode: EpisodeRow; podcastTitle: string; className?: string; onStarted?: () => void }) {
  const ai = useEpisodeAi(episode.id);
  const s = useAiState();
  const key = `${episode.id}|highlights`;
  const busy = s.running.has(key);
  const start = async (again: boolean) => {
    const before = player.snapshot();
    let ranges = again ? undefined : ai.highlights;
    if (!ranges?.length) ranges = (await generate(episode, podcastTitle, "highlights"))?.highlights;
    if (!ranges?.length) return;
    // Picking them can take a minute or two: never cut into something started or paused meanwhile.
    const now = player.snapshot();
    if (now.episode?.id !== before.episode?.id || now.playing !== before.playing) return;
    player.playHighlights(episode, ranges);
    onStarted?.();
  };
  return (
    <>
      <button className={className} disabled={busy} title="Only the key passages, about 5 minutes in all. Your place in the episode doesn't move." onClick={() => void start(false)}>
        {busy ? "Picking highlights…" : "Play highlights"}
      </button>
      {!!ai.highlights?.length && !busy && (
        <button className={className} onClick={() => void start(true)}>
          Pick highlights again
        </button>
      )}
      {s.errors.get(key) && <div className="error small">{s.errors.get(key)}</div>}
    </>
  );
}
