// Row 35 (B4): when an episode counts as finished. The web player's copy of the phone's FinishRule
// (android/.../data/FinishRule.kt); both run shared/test-vectors/finishThreshold.json.

/** 0 = at the end only. */
export const FINISH_CHOICES_MS = [0, 30_000, 60_000, 120_000, 300_000, 600_000];

/** The threshold for a show: its own if set, else the app-wide one. The web has only the app-wide one (per-show is phone only). */
export function effectiveThreshold(appMs: number, showMs: number | null | undefined): number {
  return Math.max(0, showMs ?? appMs);
}

/**
 * True when leaving an episode at [positionMs] of [durationMs] counts as finishing it. Never for an
 * unknown length or position, and never before the halfway point.
 */
export function countsAsFinished(positionMs: number, durationMs: number, thresholdMs: number): boolean {
  if (!(thresholdMs > 0) || !(durationMs > 0) || !(positionMs > 0)) return false;
  if (positionMs * 2 < durationMs) return false;
  return durationMs - positionMs <= thresholdMs;
}

/** "At the end only", "30 seconds left", "1 minute left", "10 minutes left". */
export function finishLabel(ms: number): string {
  if (ms <= 0) return "At the end only";
  if (ms < 60_000) return `${Math.floor(ms / 1000)} seconds left`;
  if (ms === 60_000) return "1 minute left";
  return `${Math.floor(ms / 60_000)} minutes left`;
}
