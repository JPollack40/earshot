import { describe, expect, it } from "vitest";
import { createSingleTab, type ChannelLike, type TabMessage } from "../src/singleTab";
import { tabTitle } from "../src/tabTitle";

/** An in-memory BroadcastChannel: a message reaches every other member, as in the browser. */
function bus() {
  const members: ChannelLike[] = [];
  return () => {
    const ch: ChannelLike = {
      onmessage: null,
      postMessage(msg: TabMessage) {
        for (const m of members) if (m !== ch) m.onmessage?.({ data: structuredClone(msg) });
      },
      close() {
        members.splice(members.indexOf(ch), 1);
      },
    };
    members.push(ch);
    return ch;
  };
}

function fakeTab(id: string, join: () => ChannelLike) {
  const t = { playing: false, pauses: 0 };
  const tabs = createSingleTab({
    tabId: id,
    channel: join(),
    isPlaying: () => t.playing,
    pause: () => {
      t.playing = false;
      t.pauses++;
    },
  });
  const play = () => {
    t.playing = true;
    tabs.announcePlaying("ep1");
  };
  const pause = () => {
    t.playing = false;
    tabs.announceStopped();
  };
  return { t, tabs, play, pause };
}

describe("only one tab plays (row 31, G2)", () => {
  it("pauses the playing tab when another starts, and shows the message there", () => {
    const join = bus();
    const a = fakeTab("a", join);
    const b = fakeTab("b", join);
    a.play();
    expect(b.t.pauses).toBe(0);
    expect(b.tabs.elsewhere()).toBe(false);
    b.play();
    expect(a.t.playing).toBe(false);
    expect(a.t.pauses).toBe(1);
    expect(a.tabs.elsewhere()).toBe(true);
    expect(b.tabs.elsewhere()).toBe(false);
  });

  it("'Play here instead' takes playback back", () => {
    const join = bus();
    const a = fakeTab("a", join);
    const b = fakeTab("b", join);
    a.play();
    b.play();
    a.play(); // Play here instead
    expect(a.tabs.elsewhere()).toBe(false);
    expect(b.t.playing).toBe(false);
    expect(b.tabs.elsewhere()).toBe(true);
  });

  it("leaves a paused tab alone and clears the message when the other tab stops", () => {
    const join = bus();
    const a = fakeTab("a", join);
    const b = fakeTab("b", join);
    const c = fakeTab("c", join);
    a.play();
    b.play(); // a pauses
    expect(c.t.pauses).toBe(0);
    expect(c.tabs.elsewhere()).toBe(false);
    c.play(); // b pauses; a was already paused, keeps its message
    expect(a.t.pauses).toBe(1);
    expect(a.tabs.elsewhere()).toBe(true);
    b.pause(); // not the tab playing now: a keeps its message
    expect(a.tabs.elsewhere()).toBe(true);
    c.pause();
    expect(a.tabs.elsewhere()).toBe(false);
  });

  it("ignores its own and malformed messages", () => {
    const join = bus();
    const a = fakeTab("a", join);
    const other = join();
    a.t.playing = true;
    other.postMessage({ type: "playing", tab: "a", episodeId: null });
    other.postMessage({ nonsense: true } as unknown as TabMessage);
    expect(a.t.pauses).toBe(0);
  });

  it("notifies subscribers when the message appears and goes", () => {
    const join = bus();
    const a = fakeTab("a", join);
    const b = fakeTab("b", join);
    let calls = 0;
    a.tabs.subscribe(() => calls++);
    a.play();
    b.play();
    b.pause();
    expect(calls).toBe(2);
  });
});

describe("tab title (row 31, G3)", () => {
  it("shows the episode and show while playing, Earshot otherwise", () => {
    expect(tabTitle(true, "The Gift of the Magi", "99% Invisible")).toBe("▶ The Gift of the Magi · 99% Invisible");
    expect(tabTitle(true, "  Episode\n 1 ", null)).toBe("▶ Episode 1 · Earshot");
    expect(tabTitle(false, "The Gift of the Magi", "99% Invisible")).toBe("Earshot");
    expect(tabTitle(true, null, "Radiolab")).toBe("Earshot");
  });
});
