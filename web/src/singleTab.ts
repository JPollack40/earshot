import { useSyncExternalStore } from "react";

// Row 31 (G2): only one Earshot tab plays. A tab that starts playing says so on a BroadcastChannel;
// any other tab that is playing pauses and shows "Playing in another tab. Play here instead".
// Without this, two tabs each play and each upload positions, so the saved position ping-pongs.

export const CHANNEL_NAME = "earshot-playback";

export type TabMessage =
  | { type: "playing"; tab: string; episodeId: string | null }
  | { type: "stopped"; tab: string };

/** The part of BroadcastChannel this uses (a fake in tests). */
export interface ChannelLike {
  postMessage(msg: TabMessage): void;
  onmessage: ((ev: { data: unknown }) => void) | null;
  close(): void;
}

export interface SingleTabDeps {
  tabId: string;
  channel: ChannelLike;
  isPlaying: () => boolean;
  pause: () => void;
}

export interface SingleTab {
  /** This tab started playing: tell the others. */
  announcePlaying(episodeId: string | null): void;
  /** This tab stopped (paused, or is closing). */
  announceStopped(): void;
  /** True while another tab took over playback from this one. */
  elsewhere(): boolean;
  subscribe(l: () => void): () => void;
  close(): void;
}

function isMessage(d: unknown): d is TabMessage {
  if (!d || typeof d !== "object") return false;
  const m = d as Record<string, unknown>;
  return (m.type === "playing" || m.type === "stopped") && typeof m.tab === "string";
}

export function createSingleTab({ tabId, channel, isPlaying, pause }: SingleTabDeps): SingleTab {
  let elsewhere = false;
  /** The tab that took over from this one (only its "stopped" clears the message). */
  let takenBy: string | null = null;
  const listeners = new Set<() => void>();
  const setElsewhere = (v: boolean) => {
    if (v === elsewhere) return;
    elsewhere = v;
    for (const l of listeners) l();
  };
  channel.onmessage = (ev) => {
    const m = ev.data;
    if (!isMessage(m) || m.tab === tabId) return;
    if (m.type === "playing") {
      if (isPlaying()) {
        pause();
        takenBy = m.tab;
        setElsewhere(true);
      } else if (elsewhere) {
        takenBy = m.tab; // a third tab took over: keep the message, follow the new one
      }
    } else if (m.type === "stopped" && m.tab === takenBy) {
      takenBy = null;
      setElsewhere(false);
    }
  };
  return {
    announcePlaying(episodeId) {
      takenBy = null;
      setElsewhere(false);
      channel.postMessage({ type: "playing", tab: tabId, episodeId });
    },
    announceStopped() {
      channel.postMessage({ type: "stopped", tab: tabId });
    },
    elsewhere: () => elsewhere,
    subscribe(l) {
      listeners.add(l);
      return () => listeners.delete(l);
    },
    close() {
      channel.onmessage = null;
      channel.close();
    },
  };
}

// ---------------------------------------------------------------- the app's instance

let instance: SingleTab | null = null;

/** Starts tab coordination (once); [isPlaying] / [pause] reach the player. Returns null without BroadcastChannel. */
export function startSingleTab(isPlaying: () => boolean, pause: () => void): SingleTab | null {
  if (instance) return instance;
  if (typeof BroadcastChannel === "undefined") return null;
  const tabId = typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}-${Math.random()}`;
  const channel = new BroadcastChannel(CHANNEL_NAME) as unknown as ChannelLike;
  instance = createSingleTab({ tabId, channel, isPlaying, pause });
  return instance;
}

export const singleTab = (): SingleTab | null => instance;

/** True while another tab is playing in this one's place. */
export function usePlayingElsewhere(): boolean {
  return useSyncExternalStore(
    (l) => instance?.subscribe(l) ?? (() => {}),
    () => instance?.elsewhere() ?? false,
  );
}
