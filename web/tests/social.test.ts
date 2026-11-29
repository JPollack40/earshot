import { describe, expect, it, vi } from "vitest";

// Row 33b: only the pure parts of social.ts and speakers.ts.
vi.mock("../src/supabase", () => ({ supabase: {}, callFunction: async () => ({}) }));

import { episodeRowOf, newCount, personKey, shareIdIn, type SocialState } from "../src/social";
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
