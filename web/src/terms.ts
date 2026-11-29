import { useSyncExternalStore } from "react";
import { supabase } from "./supabase";
import * as spelling from "./spelling";
import type { Fix } from "./spelling";
import type { PodcastRow } from "./types";
import { afterPull, newCursor, pullFrom } from "./syncCursor";

// Row 33 (E1, E2): each show's "Names and terms" list (sent to Deepgram as key terms) and its word
// fixes (shown in transcripts), synced with the phone through public.podcast_terms
// (supabase/migrations/021_podcast_terms.sql). Rules in spelling.ts.

export interface TermsRow {
  feed_url: string;
  /** null: never edited, so the list suggested from the show's details is used. */
  terms: string[] | null;
  fixes: Fix[];
  changed_at: number;
  rev?: number;
}

export interface TermsState {
  rows: Map<string, TermsRow>; // by feed_url
  /** False until 021_podcast_terms.sql has been run. */
  available: boolean;
  version: number;
}

let state: TermsState = { rows: new Map(), available: true, version: 0 };
const listeners = new Set<() => void>();
// Row 27 (A11): where each pull starts; asks again for the last few minutes (see syncCursor.ts).
let cursor = newCursor();
const pending = new Map<string, TermsRow>();
let flushTimer: number | undefined;
/** Hosts and guests from feeds read in this tab (podcast:person), by feed address, for the suggestion. */
const people = new Map<string, string[]>();

function emit() {
  state = { ...state, version: state.version + 1 };
  for (const l of listeners) l();
}

export function useTerms(): TermsState {
  return useSyncExternalStore(
    (l) => {
      listeners.add(l);
      return () => listeners.delete(l);
    },
    () => state,
  );
}

function missingTable(message: string) {
  return /does not exist|could not find the table|schema cache/i.test(message);
}

/** Pulls changed lists. Called by store.pull; quiet until 021 has been run. */
export async function pullTerms() {
  try {
    await flushTerms();
    const startedAt = Date.now();
    let last = pullFrom(cursor);
    let seen = 0;
    for (;;) {
      const { data, error } = await supabase.from("podcast_terms").select("*").gt("rev", last).order("rev").limit(1000);
      if (error) throw new Error(error.message);
      for (const r of data as TermsRow[]) {
        const local = state.rows.get(r.feed_url);
        if (!local || r.changed_at >= local.changed_at) {
          state.rows.set(r.feed_url, { ...r, terms: Array.isArray(r.terms) ? r.terms : null, fixes: Array.isArray(r.fixes) ? r.fixes : [] });
        }
        last = Math.max(last, r.rev ?? 0);
        seen = last;
      }
      if (data.length < 1000) break;
    }
    cursor = afterPull(cursor, startedAt, seen, true);
    state.available = true;
  } catch (e) {
    if (missingTable(e instanceof Error ? e.message : String(e))) state.available = false;
    else throw e;
  } finally {
    emit();
  }
}

export async function flushTerms() {
  window.clearTimeout(flushTimer);
  if (!pending.size || !state.available) return;
  const rows = [...pending.values()];
  pending.clear();
  const { error } = await supabase
    .from("podcast_terms")
    .upsert(rows.map(({ rev: _rev, ...r }) => r), { onConflict: "user_id,feed_url" });
  if (error) {
    for (const r of rows) if (!pending.has(r.feed_url)) pending.set(r.feed_url, r);
    if (missingTable(error.message)) {
      state.available = false;
      emit();
      return;
    }
    flushTimer = window.setTimeout(() => void flushTerms().catch(() => undefined), 15_000);
    throw new Error(error.message);
  }
}

export function resetTerms() {
  state = { rows: new Map(), available: true, version: state.version + 1 };
  cursor = newCursor();
  pending.clear();
  emit();
}

export const hasPendingTerms = () => pending.size > 0;

function put(feedUrl: string, terms: string[] | null, fixes: Fix[]) {
  const old = state.rows.get(feedUrl);
  const row: TermsRow = { feed_url: feedUrl, terms, fixes, changed_at: Math.max(Date.now(), (old?.changed_at ?? 0) + 1) };
  state.rows.set(feedUrl, row);
  pending.set(feedUrl, row);
  emit();
  window.clearTimeout(flushTimer);
  flushTimer = window.setTimeout(() => void flushTerms().catch(() => undefined), 800);
}

/** Remembers a feed's hosts and guests (from the podcast page), for the suggested list. */
export function rememberPeople(feedUrl: string, names: string[]) {
  people.set(feedUrl, names);
}

export interface ShowTerms {
  terms: string[];
  fixes: Fix[];
  edited: boolean;
  suggested: string[];
}

/** One show's list as shown and sent: the saved list, or the suggestion when never edited. */
export function showTerms(feedUrl: string, podcast: Pick<PodcastRow, "title" | "author"> | undefined, s: TermsState = state): ShowTerms {
  const row = s.rows.get(feedUrl);
  const suggested = spelling.suggest(podcast?.title ?? "", podcast?.author ?? "", people.get(feedUrl) ?? []);
  return { terms: row?.terms ?? suggested, fixes: row?.fixes ?? [], edited: !!row && row.terms != null, suggested };
}

const NO_FIXES: Fix[] = [];

export function fixesFor(feedUrl: string, s: TermsState = state): Fix[] {
  return s.rows.get(feedUrl)?.fixes ?? NO_FIXES;
}

export function setTerms(feedUrl: string, lines: string[]) {
  put(feedUrl, spelling.mergeTerms([], lines), fixesFor(feedUrl));
}

/** Back to the suggested list (the fixes stay). */
export function resetToSuggested(feedUrl: string) {
  put(feedUrl, null, fixesFor(feedUrl));
}

/** "Correct to…": the fix is kept for the show and its right spelling joins the list. */
export function addFix(feedUrl: string, podcast: Pick<PodcastRow, "title" | "author"> | undefined, from: string, to: string) {
  const cur = showTerms(feedUrl, podcast);
  put(feedUrl, spelling.mergeTerms(cur.terms, [to]), spelling.addFix(cur.fixes, from, to));
}

export function removeFix(feedUrl: string, from: string) {
  const row = state.rows.get(feedUrl);
  put(feedUrl, row?.terms ?? null, spelling.removeFix(row?.fixes ?? [], from));
}

/** The key terms to send to Deepgram for an episode of this show. */
export function keytermsFor(feedUrl: string, podcast: Pick<PodcastRow, "title" | "author"> | undefined, episodePeople: string[] = []): string[] {
  const show = showTerms(feedUrl, podcast);
  return spelling.keyterms(show.terms, show.fixes, episodePeople);
}
