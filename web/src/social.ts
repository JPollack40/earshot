import { useSyncExternalStore } from "react";
import { callFunction, supabase } from "./supabase";
import type { ParsedFeed } from "./feed";
import type { EpisodeRow } from "./types";
import { getState } from "./store";

// Row 33b: Send to a friend, shareable moments (023_friends_sends.sql), topic alerts and Follow a person
// (024_alerts_people.sql). All online; the server keeps everything behind sign-in and row-level security.
// A link (?share=<id>) opens only for a signed-in Earshot account; there is no public page.

export interface FriendProfile {
  display_name: string;
  sends_on: boolean;
  /** Row 39 (I7): senders see a tick once you finish what they sent (027; missing before it runs). */
  tell_finished?: boolean;
}
export interface Friend {
  user_id: string;
  display_name: string;
}
export interface ShareRow {
  id: string;
  sender_id: string;
  recipient_id: string | null;
  sender_name: string;
  episode_id: string;
  feed_url: string;
  guid: string;
  episode_title: string;
  podcast_title: string;
  image_url: string | null;
  audio_url: string;
  mime_type: string | null;
  duration_ms: number;
  pub_date: number;
  start_ms: number;
  end_ms: number | null;
  note: string;
  created_at: string;
  opened_at: string | null;
  /** Row 39 (I7): the recipient finished it and opted in to say so (027). */
  finished_at?: string | null;
}
export interface TopicAlert {
  id: string;
  query: string;
  push: boolean;
}
export interface TopicHit {
  id: string;
  alert_id: string;
  query: string;
  episode_id: string;
  start_ms: number;
  snippet: string;
  created_at: string;
  seen: boolean;
}
export interface FollowedPerson {
  name_key: string;
  name: string;
  push: boolean;
}
export interface PersonEpisode {
  episode_id: string;
  name_key: string;
  person: string;
  feed_url: string;
  guid: string;
  title: string;
  podcast_title: string;
  description: string;
  image_url: string | null;
  audio_url: string;
  mime_type: string | null;
  duration_ms: number;
  pub_date: number;
}

export interface SocialState {
  profile: FriendProfile | null;
  friends: Friend[];
  received: ShareRow[];
  sent: ShareRow[];
  alerts: TopicAlert[];
  hits: TopicHit[];
  people: FollowedPerson[];
  personEpisodes: PersonEpisode[];
  loaded: boolean;
  error: string | null;
  version: number;
}

let state: SocialState = { profile: null, friends: [], received: [], sent: [], alerts: [], hits: [], people: [], personEpisodes: [], loaded: false, error: null, version: 0 };
const listeners = new Set<() => void>();
let loadedAt = 0;

function set(patch: Partial<SocialState>) {
  state = { ...state, ...patch, version: state.version + 1 };
  for (const l of listeners) l();
}

export function useSocial(): SocialState {
  return useSyncExternalStore(
    (l) => {
      listeners.add(l);
      return () => listeners.delete(l);
    },
    () => state,
  );
}

/** New things: unopened sends, unseen topic matches, followed people's episodes. */
export function newCount(s: SocialState = state): number {
  return s.received.filter((r) => !r.opened_at).length + s.hits.filter((h) => !h.seen).length + s.personEpisodes.length;
}

/** The web player's address plus ?share=<id>. */
export function shareLink(id: string): string {
  return `${location.origin}${location.pathname}?share=${id}`;
}

/** The share id in a link or pasted text, or null. */
export function shareIdIn(text: string | null | undefined): string | null {
  const m = /[?&#]share=([0-9a-fA-F-]{36})/.exec(text ?? "");
  return m ? m[1].toLowerCase() : null;
}

function check<T>(r: { data: T | null; error: { message: string } | null }): T {
  if (r.error) throw new Error(/does not exist|could not find|schema cache/i.test(r.error.message) ? "Not set up on the server yet: run 023_friends_sends.sql and 024_alerts_people.sql" : r.error.message);
  return r.data as T;
}

async function me(): Promise<string> {
  const { data } = await supabase.auth.getSession();
  const id = data.session?.user.id;
  if (!id) throw new Error("Sign in first");
  return id;
}

/** Loads everything (at most every 30 s unless [force]). */
export async function loadSocial(force = false) {
  if (!force && Date.now() - loadedAt < 30_000) return;
  loadedAt = Date.now();
  try {
    const uid = await me();
    const [profile, received, sent, alerts, hits, people, personEpisodes] = await Promise.all([
      supabase.from("friend_profiles").select("*").limit(1).then(check<FriendProfile[]>),
      supabase.from("sends").select("*").eq("recipient_id", uid).eq("recipient_hidden", false).order("created_at", { ascending: false }).limit(100).then(check<ShareRow[]>),
      supabase.from("sends").select("*").eq("sender_id", uid).eq("sender_hidden", false).order("created_at", { ascending: false }).limit(100).then(check<ShareRow[]>),
      supabase.from("topic_alerts").select("id, query, push").order("created_at").then(check<TopicAlert[]>),
      supabase.from("topic_hits").select("id, alert_id, query, episode_id, start_ms, snippet, created_at, seen").order("created_at", { ascending: false }).limit(100).then(check<TopicHit[]>),
      supabase.from("followed_people").select("name_key, name, push").order("name").then(check<FollowedPerson[]>),
      supabase.from("person_episodes").select("*").eq("dismissed", false).order("pub_date", { ascending: false }).limit(100).then(check<PersonEpisode[]>),
    ]);
    const friends = await supabase.rpc("friend_list").then((r) => (r.error ? [] : (r.data as Friend[])));
    set({ profile: profile[0] ?? { display_name: "", sends_on: false }, friends, received, sent, alerts, hits, people, personEpisodes, loaded: true, error: null });
    // Row 39 (I7): tick the sends to me I've finished (only when I opted in; quiet on any error).
    if (profile[0]?.tell_finished) {
      const ids = sendsToTick(received, uid, getState().episodes.values());
      if (ids.length) {
        const r = await supabase.rpc("share_finished", { p_ids: ids });
        if (!r.error && Number(r.data) > 0) set({ received: received.map((x) => (ids.includes(x.id) ? { ...x, finished_at: new Date().toISOString() } : x)) });
      }
    }
  } catch (e) {
    set({ loaded: true, error: e instanceof Error ? e.message : String(e) });
  }
}

async function sure<T>(p: PromiseLike<{ data: T | null; error: { message: string } | null }>): Promise<T> {
  return check(await p);
}

export async function saveProfile(name: string, on: boolean) {
  await sure(supabase.from("friend_profiles").upsert({ display_name: name.trim().slice(0, 40), sends_on: on, updated_at: new Date().toISOString() }, { onConflict: "user_id" }));
  await loadSocial(true);
}

/** Row 39 (I7): let senders see a tick when I finish what they sent. Off takes back the ticks already given. */
export async function saveTellFinished(on: boolean) {
  const r = await supabase.from("friend_profiles").upsert({ tell_finished: on, updated_at: new Date().toISOString() }, { onConflict: "user_id" });
  if (r.error) throw new Error(/does not exist|could not find|schema cache/i.test(r.error.message) ? "Not set up on the server yet: run 027_listened_tick.sql" : r.error.message);
  await loadSocial(true);
}

/**
 * Row 39 (I7): the sends to [me] not ticked yet whose episode is played in [episodes] (this library), matched on
 * the episode id, else the show's feed plus the guid or the audio address. Pure.
 */
export function sendsToTick(received: ShareRow[], me: string, episodes: Iterable<EpisodeRow>): string[] {
  const list = [...episodes];
  const byId = new Map(list.map((e) => [e.id, e]));
  return received
    .filter((r) => r.recipient_id === me && !r.finished_at)
    .filter((r) => {
      const e =
        byId.get(r.episode_id) ??
        list.find((x) => x.feed_url === r.feed_url && ((r.guid !== "" && x.guid === r.guid) || (r.audio_url !== "" && x.audio_url === r.audio_url)));
      return e?.played === true;
    })
    .map((r) => r.id);
}

/** Sends [e] from [startMs] (to [endMs]) to [to], or makes a link when [to] is null. Returns the new row. */
export async function sendEpisode(e: EpisodeRow, podcastTitle: string, imageUrl: string | null, to: string | null, startMs: number, endMs: number | null, note: string): Promise<ShareRow> {
  const row = await sure<ShareRow>(
    supabase.rpc("send_episode", {
      p_recipient: to,
      p_episode: {
        episode_id: e.id,
        feed_url: e.feed_url,
        guid: e.guid,
        title: e.title,
        podcast_title: podcastTitle,
        image_url: e.image_url ?? imageUrl ?? "",
        audio_url: e.audio_url,
        mime_type: e.mime_type ?? "",
        duration_ms: e.duration_ms,
        pub_date: e.pub_date,
      },
      p_start_ms: Math.max(0, Math.round(startMs)),
      p_end_ms: endMs == null ? null : Math.round(endMs),
      p_note: note.trim().slice(0, 500),
    }),
  );
  // The push right away; if it fails, the new-episodes function sends it within 15 minutes.
  if (to) await callFunction("friend-push", { id: row.id }).catch(() => {});
  await loadSocial(true);
  return row;
}

export async function openShare(id: string): Promise<ShareRow | null> {
  const rows = await sure<ShareRow[]>(supabase.rpc("open_share", { p_id: id }));
  return rows[0] ?? null;
}

export async function markShare(id: string, opened: boolean | null, hidden: boolean | null) {
  await sure(supabase.rpc("share_mark", { p_id: id, p_opened: opened, p_hidden: hidden }));
  await loadSocial(true);
}

/** An episode row for a send or a followed person's episode, so it can be played and queued like any other. */
export function episodeRowOf(x: { episode_id: string; feed_url: string; guid: string; audio_url: string; mime_type: string | null; duration_ms: number; pub_date: number; image_url: string | null }, title: string): EpisodeRow {
  return {
    id: x.episode_id,
    feed_url: x.feed_url,
    guid: x.guid,
    title,
    description: "",
    pub_date: x.pub_date,
    audio_url: x.audio_url,
    mime_type: x.mime_type,
    duration_ms: x.duration_ms,
    image_url: x.image_url,
    chapters_url: null,
    transcript_url: null,
    transcript_type: null,
    position_ms: 0,
    played: false,
    last_played_at: 0,
    in_inbox: false,
    queue_position: null,
    changed_at: 0,
  };
}

/** Enough of a feed for the hidden podcast row made when an unfollowed show's episode is queued. */
export function feedStub(title: string, imageUrl: string | null): ParsedFeed {
  return { title, author: "", description: "", imageUrl, episodes: [] };
}

export async function addAlert(query: string) {
  await sure(supabase.from("topic_alerts").insert({ query: query.trim().slice(0, 80) }));
  await loadSocial(true);
}
export async function setAlertPush(a: TopicAlert, push: boolean) {
  await sure(supabase.from("topic_alerts").update({ push }).eq("id", a.id));
  await loadSocial(true);
}
export async function deleteAlert(a: TopicAlert) {
  await sure(supabase.from("topic_alerts").delete().eq("id", a.id));
  await loadSocial(true);
}
export async function markHitsSeen(ids: string[]) {
  if (!ids.length) return;
  await sure(supabase.rpc("topic_hits_seen", { p_ids: ids }));
  await loadSocial(true);
}
export async function deleteHit(h: TopicHit) {
  await sure(supabase.from("topic_hits").delete().eq("id", h.id));
  await loadSocial(true);
}

/** Same as person_key() in 024. */
export function personKey(name: string): string {
  return name.trim().replace(/\s+/g, " ").toLowerCase();
}
export async function follow(name: string, push = false) {
  await sure(supabase.from("followed_people").upsert({ name: name.trim().slice(0, 60), name_key: personKey(name), push }, { onConflict: "user_id,name_key" }));
  await loadSocial(true);
}
export async function unfollow(p: FollowedPerson) {
  await sure(supabase.from("followed_people").delete().eq("name_key", p.name_key));
  await loadSocial(true);
}
export async function dismissPersonEpisode(pe: PersonEpisode) {
  await sure(supabase.rpc("person_episode_dismiss", { p_episode: pe.episode_id }));
  await loadSocial(true);
}

export function resetSocial() {
  loadedAt = 0;
  set({ profile: null, friends: [], received: [], sent: [], alerts: [], hits: [], people: [], personEpisodes: [], loaded: false, error: null });
}
