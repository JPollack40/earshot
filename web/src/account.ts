// Row 30: the account actions on the web player's Account page. I3 change my password, I2 delete my
// account (through the delete-account edge function, which holds the service role), H13 exports.

import { callFunction, supabase } from "./supabase";
import * as store from "./store";
import { buildListensCsv, buildOpml, download, fileDate } from "./exports";

/** Supabase's own minimum is 6; Earshot asks for 8, as the owner console does for new accounts. */
export const MIN_PASSWORD = 8;

/** What's wrong with a new password, or null when it can be saved. */
export function passwordProblem(current: string, next: string, again: string): string | null {
  if (!current) return "Type your current password.";
  if (next.length < MIN_PASSWORD) return `The new password needs at least ${MIN_PASSWORD} characters.`;
  if (next !== again) return "The two new passwords don't match.";
  if (next === current) return "The new password is the same as the current one.";
  return null;
}

/**
 * Checks the current password by signing in with it again (so a borrowed, already-open browser can't
 * change it), then saves the new one. Other signed-in devices stay signed in.
 */
export async function changePassword(current: string, next: string): Promise<void> {
  const { data } = await supabase.auth.getUser();
  const email = data.user?.email;
  if (!email) throw new Error("Sign in first.");
  const check = await supabase.auth.signInWithPassword({ email, password: current });
  if (check.error) throw new Error(check.error.message === "Invalid login credentials" ? "Your current password isn't right." : check.error.message);
  const { error } = await supabase.auth.updateUser({ password: next });
  if (error) throw new Error(error.message);
}

export type RowCounts = Record<string, number> | null;

export interface DeletePreview {
  email: string;
  counts: RowCounts;
}

/** What deleting would remove (no change). [userId] only from the owner console. */
export function previewDelete(userId?: string): Promise<DeletePreview> {
  return callFunction<DeletePreview>("delete-account", userId ? { user_id: userId, preview: true } : { preview: true });
}

/** Deletes the account and everything in it on the server. [userId] only from the owner console. */
export function deleteAccount(confirm: string, userId?: string): Promise<{ email: string; left: string[] }> {
  return callFunction("delete-account", userId ? { user_id: userId, confirm } : { confirm });
}

/** After deleting your own account: sign out here and forget the library this browser was showing. */
export async function signOutAfterDelete(): Promise<void> {
  // The server account is gone, so there's nothing to flush; a local sign-out is enough.
  await supabase.auth.signOut({ scope: "local" });
  store.resetStore();
}

/** "12 podcasts, 340 episodes, 51 listening stretches" from the delete-account counts. */
export function describeCounts(c: RowCounts): string {
  if (!c) return "";
  const names: [string, string][] = [
    ["podcasts", "podcasts"],
    ["episodes", "episodes"],
    ["listens", "listening stretches"],
    ["bookmarks", "bookmarks"],
    ["playlists", "playlists"],
    ["transcripts", "transcripts"],
    ["episode_ai", "AI results"],
    ["crash_reports", "problem reports"],
    ["push_devices", "notification registrations"],
  ];
  const parts = names.filter(([k]) => (c[k] ?? 0) > 0).map(([k, label]) => `${c[k]} ${label}`);
  return parts.length ? parts.join(", ") : "no saved rows";
}

export function exportOpml() {
  const s = store.getState();
  const feeds = store.library(s).map((p) => ({ title: p.title, url: p.feed_url }));
  download(`earshot-subscriptions-${fileDate()}.opml`, buildOpml(feeds, Date.now()), "text/x-opml;charset=utf-8");
  return feeds.length;
}

export async function exportListens(): Promise<number> {
  const { loadListens } = await import("./stats"); // stats.ts loads only when needed, as the Stats page does
  const rows = await loadListens();
  download(`earshot-listening-history-${fileDate()}.csv`, buildListensCsv(rows), "text/csv;charset=utf-8");
  return rows.length;
}
