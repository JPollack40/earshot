import { describe, expect, it, vi } from "vitest";

// Row 33b: only the pure parts of social.ts and speakers.ts.
vi.mock("../src/supabase", () => ({ supabase: {}, callFunction: async () => ({}) }));

import { episodeRowOf, newCount, personKey, sendsToTick, shareIdIn, type ShareRow, type SocialState } from "../src/social";
import { applyRow } from "../src/speakers";

describe("Earshot links", () => {
  it("finds the share id in a link or pasted text", () => {
    const id = "3f2b6c1e-8a4d-4c1b-9b9e-2f6a1c0d7e55";
    expect(shareIdIn(`https://jpollack40.github.io/earshot/?share=${id}`)).toBe(id);
    expect(shareIdIn(`Listen: Hard Fork\nhttps://jpollack40.github.io/earshot/?x=1&share=${id.toUpperCase()}`)).toBe(id);
    expect(shareIdIn("https://jpollack40.github.io/earshot/")).toBeNull();
    expect(shareIdIn(null)).toBeNull();
  });
});

describe("Friends and alerts", () => {
  it("counts unopened sends, unseen matches and people's episodes", () => {
    const s = {
      received: [{ opened_at: null }, { opened_at: "2026-11-29T08:00:00Z" }],
      hits: [{ seen: false }, { seen: true }, { seen: false }],
      personEpisodes: [{}],
    } as unknown as SocialState;
    expect(newCount(s)).toBe(4);
  });

  it("makes the same person key as the server", () => {
    expect(personKey("  Ezra   Klein ")).toBe("ezra klein");
  });

  it("turns a send into a playable episode row", () => {
    const row = episodeRowOf({ episode_id: "e1", feed_url: "f", guid: "g", audio_url: "a.mp3", mime_type: null, duration_ms: 10, pub_date: 5, image_url: null }, "Title");
    expect(row).toMatchObject({ id: "e1", feed_url: "f", title: "Title", queue_position: null, played: false });
  });
});

describe("speaker names", () => {
  it("keeps the last change", () => {
    const local = { episode_id: "e", names: { spk_1: "Ezra" }, changed_at: 200 };
    expect(applyRow(undefined, local)).toBe(true);
    expect(applyRow(local, { ...local, changed_at: 100 })).toBe(false);
    expect(applyRow(local, { ...local, changed_at: 300 })).toBe(true);
  });
});

describe("Listened tick (row 39, I7)", () => {
  const me = "me";
  const send = (id: string, over: Partial<ShareRow> = {}): ShareRow => ({
    id, sender_id: "serena", recipient_id: me, sender_name: "Serena", episode_id: `ep-${id}`, feed_url: "https://example.com/hardfork",
    guid: `g-${id}`, episode_title: "Episode", podcast_title: "Hard Fork", image_url: null, audio_url: `https://example.com/${id}.mp3`,
    mime_type: null, duration_ms: 0, pub_date: 0, start_ms: 0, end_ms: null, note: "", created_at: "", opened_at: null, finished_at: null, ...over,
  });
  const ep = (id: string, played: boolean, over = {}) => ({ ...episodeRowOf({ episode_id: id, feed_url: "https://example.com/hardfork", guid: "", audio_url: "", mime_type: null, duration_ms: 0, pub_date: 0, image_url: null }, "x"), played, ...over });

  it("ticks played episodes sent to me, matched by id, guid or audio address", () => {
    const received = [send("1"), send("2"), send("3"), send("4"), send("5", { finished_at: "2026-11-28T10:00:00Z" }), send("6", { recipient_id: "someone" })];
    const episodes = [
      ep("ep-1", true),
      ep("other-2", true, { guid: "g-2" }),
      ep("other-3", true, { audio_url: "https://example.com/3.mp3" }),
      ep("ep-4", false),
      ep("ep-5", true),
      ep("ep-6", true),
    ];
    expect(sendsToTick(received, me, episodes)).toEqual(["1", "2", "3"]);
  });

  it("needs the same show for a guid match", () => {
    expect(sendsToTick([send("1")], me, [ep("x", true, { guid: "g-1", feed_url: "https://other.example/feed" })])).toEqual([]);
  });
});
