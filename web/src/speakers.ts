import { useSyncExternalStore } from "react";
import { supabase } from "./supabase";
import { speakerName } from "./transcript";

// Row 33b: the names you gave a transcript's speakers, synced with your phone (speaker_names,
// supabase/migrations/023_friends_sends.sql; last change wins). Never shared with friends.

export interface SpeakerNamesRow {
  episode_id: string;
  names: Record<string, string>;
  changed_at: number;
  rev?: number;
}

let rows = new Map<string, SpeakerNamesRow>();
let version = 0;
let lastRev = 0;
/** False until 023 has been run. */
let available = true;
const listeners = new Set<() => void>();

function emit() {
  version++;
  for (const l of listeners) l();
}

export function useSpeakerNames(): number {
  return useSyncExternalStore(
    (l) => {
      listeners.add(l);
      return () => listeners.delete(l);
    },
    () => version,
  );
}

export const speakersAvailable = () => available;

/** Your names for one episode's speakers. */
export function namesFor(episodeId: string): Record<string, string> {
  return rows.get(episodeId)?.names ?? {};
}

/** What to show for [sp]: your name, else "Speaker N" (or the feed's own name). */
export function speakerLabel(episodeId: string, sp: string): string {
  return namesFor(episodeId)[sp] || speakerName(sp);
}

/** Last change wins; a newer local change is kept. */
export function applyRow(local: SpeakerNamesRow | undefined, remote: SpeakerNamesRow): boolean {
  return !local || remote.changed_at >= local.changed_at;
}

/** Pulls changed rows. Called by store.pull; quiet until 023 has been run. */
export async function pullSpeakerNames() {
  if (!available) return;
  for (;;) {
    const { data, error } = await supabase.from("speaker_names").select("episode_id, names, changed_at, rev").gt("rev", lastRev).order("rev").limit(1000);
    if (error) {
      if (/does not exist|could not find the table|schema cache/i.test(error.message)) available = false;
      return;
    }
    let changed = false;
    for (const r of data as SpeakerNamesRow[]) {
      if (applyRow(rows.get(r.episode_id), r)) {
        rows.set(r.episode_id, { ...r, names: r.names ?? {} });
        changed = true;
      }
      lastRev = Math.max(lastRev, r.rev ?? 0);
    }
    if (changed) emit();
    if (data.length < 1000) return;
  }
}

/** Names [sp] in [episodeId] (blank clears it) and uploads it. */
export async function setSpeakerName(episodeId: string, sp: string, name: string): Promise<void> {
  const names = { ...namesFor(episodeId) };
  const clean = name.trim().slice(0, 60);
  if (clean) names[sp] = clean;
  else delete names[sp];
  const row: SpeakerNamesRow = { episode_id: episodeId, names, changed_at: Math.max(Date.now(), (rows.get(episodeId)?.changed_at ?? 0) + 1) };
  rows.set(episodeId, row);
  emit();
  const { error } = await supabase.from("speaker_names").upsert(row, { onConflict: "user_id,episode_id" });
  if (error) throw new Error(`Couldn't save the name: ${error.message}`);
}

export function resetSpeakerNames() {
  rows = new Map();
  lastRev = 0;
  available = true;
  emit();
}
