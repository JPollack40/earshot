// Row 36: this browser's triage preferences (per viewer conveniences, like the phone's own settings).
// localStorage can be missing or blocked (private windows), so every read and write is guarded.
import type { PageFilter } from "./triage";

function read<T>(key: string, fallback: T): T {
  try {
    const v = localStorage.getItem(`earshot.${key}`);
    return v == null ? fallback : (JSON.parse(v) as T);
  } catch {
    return fallback;
  }
}

function write(key: string, value: unknown) {
  try {
    localStorage.setItem(`earshot.${key}`, JSON.stringify(value));
  } catch {
    // Not saved; the page still works.
  }
}

export interface InboxView {
  byShow: boolean;
  pinned: boolean;
  short: boolean;
}

export const getInboxView = (): InboxView => ({ byShow: false, pinned: false, short: false, ...read<Partial<InboxView>>("inboxView", {}) });
export const setInboxView = (v: InboxView) => write("inboxView", v);

/** D7: when New Episodes was last left here (ms). 0 = never. */
export const getLastLooked = (): number => read("inboxLastLooked", 0);
export const setLastLooked = (at: number) => write("inboxLastLooked", at);

/** D8 and D13 switches (on unless turned off). */
export const getAutoAdvance = (): boolean => read("autoAdvance", true);
export const setAutoAdvance = (on: boolean) => write("autoAdvance", on);
export const getWhyHere = (): boolean => read("whyHere", true);
export const setWhyHere = (on: boolean) => write("whyHere", on);

/** D9: the chip last chosen on each podcast's page, by feed address. */
export function getPageFilter(feedUrl: string): PageFilter {
  return read<Record<string, PageFilter>>("pageFilters", {})[feedUrl] ?? "all";
}
export function setPageFilter(feedUrl: string, f: PageFilter) {
  const all = read<Record<string, PageFilter>>("pageFilters", {});
  if (f === "all") delete all[feedUrl];
  else all[feedUrl] = f;
  write("pageFilters", all);
}

/** D14: loose ends let go here (episode ids, newest 200). */
export const getLetGo = (): string[] => read<string[]>("looseEndsLetGo", []);
export const setLetGo = (ids: string[]) => write("looseEndsLetGo", ids.slice(-200));
