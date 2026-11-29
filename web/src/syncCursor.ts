// Row 27 (A11): where each sync pull starts, so a row committed late is still picked up.
//
// Every accepted write gets a number (rev) from one Postgres sequence, and a pull asks for "rev above the last
// one I trust". Sequence numbers are handed out when a row is written, not when its transaction commits, so a
// slow transaction (the server's 15-minute new-episodes job, a big batch from the other device) can make rev 100
// visible after a pull has already seen rev 101. A plain "highest rev seen" cursor then skips 100 for good.
//
// So the cursor trusts a rev only once a pull that started at least OVERLAP_MS after that rev was seen has
// finished: until then each pull asks again from the trusted point (floor). Rows arrive twice in that window,
// which is harmless because every merge keeps the newer change (changed_at) and ignores an equal or older one.
// To keep a first sync or a big batch from being fetched again in full, a pull never goes back more than
// OVERLAP_MAX_REVS below the highest rev seen. The phone's copy is PullCursor.kt; both follow
// shared/test-vectors/pullCursor.json.

/** A transaction that commits later than this after its rows were numbered can still be missed. */
export const OVERLAP_MS = 3 * 60_000;
/** A pull never asks again for more than this many numbers below the highest seen (the sequence is shared by everyone). */
export const OVERLAP_MAX_REVS = 1000;
/** Oldest checkpoints are dropped past this many (that only delays trusting a rev, never trusts one early). */
export const MAX_CHECKPOINTS = 50;

export interface PullCursor {
  /** Every row with a rev at or below this has been seen. */
  floor: number;
  /** The highest rev seen. */
  top: number;
  /** [time a pull started (ms), highest rev it had seen]: revs not trusted yet, oldest first. */
  checkpoints: [number, number][];
}

export const newCursor = (): PullCursor => ({ floor: 0, top: 0, checkpoints: [] });

/** Ask for rows with a rev above this. */
export function pullFrom(c: PullCursor): number {
  return Math.max(c.floor, c.top - OVERLAP_MAX_REVS);
}

/**
 * Records a pull that started at [startedAt] (ms) and has seen up to rev [highest] (0 when it saw nothing). Call
 * after each page with complete = false and once at the end with complete = true: only a finished pull makes older
 * checkpoints trusted, because only then has it fetched everything they cover.
 */
export function afterPull(c: PullCursor, startedAt: number, highest: number, complete: boolean): PullCursor {
  let floor = c.floor;
  let checkpoints = c.checkpoints.slice();
  if (complete) {
    const keep: [number, number][] = [];
    for (const cp of checkpoints) {
      if (cp[0] <= startedAt - OVERLAP_MS) floor = Math.max(floor, cp[1]);
      else keep.push(cp);
    }
    checkpoints = keep;
  }
  if (highest > floor) {
    const last = checkpoints[checkpoints.length - 1];
    if (last && last[0] === startedAt) checkpoints[checkpoints.length - 1] = [startedAt, Math.max(last[1], highest)];
    else if (!last || highest > last[1]) checkpoints.push([startedAt, highest]);
  }
  while (checkpoints.length > MAX_CHECKPOINTS) checkpoints.shift();
  return { floor, top: Math.max(c.top, highest, floor), checkpoints };
}
