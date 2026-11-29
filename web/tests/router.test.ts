import { describe, expect, it } from "vitest";
import { formatHash, parseHash, type Route } from "../src/router";

describe("web addresses (row 31, G1)", () => {
  const cases: [Route, string][] = [
    [{ name: "library", tab: "podcasts" }, "#/podcasts"],
    [{ name: "library", tab: "queue" }, "#/queue"],
    [{ name: "library", tab: "new" }, "#/new"],
    [{ name: "podcast", feedUrl: "https://feeds.simplecast.com/54nAGcIl" }, "#/podcast/https%3A%2F%2Ffeeds.simplecast.com%2F54nAGcIl"],
    [{ name: "add" }, "#/add"],
    [{ name: "transcript", episodeId: "ep/1 2" }, "#/transcript/ep%2F1%202"],
    [{ name: "transcript", episodeId: "abc", focusMs: 754_000 }, "#/transcript/abc?t=754"],
    [{ name: "transcript", episodeId: "abc", focusMs: 754_320 }, "#/transcript/abc?t=754.32"],
    [{ name: "bookmarks" }, "#/bookmarks"],
    [{ name: "search" }, "#/search"],
    [{ name: "playlist", id: "p-1" }, "#/playlist/p-1"],
    [{ name: "stats" }, "#/stats"],
    [{ name: "statsReview", kind: "month", from: 1764547200000 }, "#/stats/review/month/1764547200000"],
    [{ name: "browse" }, "#/browse"],
    [{ name: "browseList", title: "True Crime", category: "True Crime" }, "#/browse/list?title=True+Crime&category=True+Crime"],
    [{ name: "browseList", title: "Because you like Hard Fork" }, "#/browse/list?title=Because+you+like+Hard+Fork"],
    [{ name: "browseCategories" }, "#/browse/categories"],
    [{ name: "browseSettings" }, "#/browse/settings"],
    [{ name: "owner" }, "#/owner"],
    [{ name: "history" }, "#/history"],
    [{ name: "forYou" }, "#/friends"],
    [{ name: "forYou", shareId: "a1b2" }, "#/friends?share=a1b2"],
    [{ name: "account" }, "#/account"],
    [{ name: "privacy" }, "#/privacy"],
    [{ name: "find" }, "#/find"],
  ];

  it("still reads the privacy page's first address (#privacy, row 30)", () => {
    expect(parseHash("#privacy")).toEqual({ name: "privacy" });
  });

  it("formats every screen and reads it back", () => {
    for (const [route, hash] of cases) {
      expect(formatHash(route)).toBe(hash);
      expect(parseHash(hash)).toEqual(route);
    }
  });

  it("opens the library on Podcasts for an empty or unknown address", () => {
    const home = { name: "library", tab: "podcasts" };
    expect(parseHash("")).toEqual(home);
    expect(parseHash("#")).toEqual(home);
    expect(parseHash("#/")).toEqual(home);
    expect(parseHash("#/nope")).toEqual(home);
    expect(parseHash("#/playlist")).toEqual(home);
    expect(parseHash("#/transcript/%E0%A4%A")).toEqual(home); // broken escape
    expect(parseHash("#/add/extra")).toEqual(home);
  });

  it("formats the library without a tab as Podcasts", () => {
    expect(formatHash({ name: "library" })).toBe("#/podcasts");
  });

  it("accepts a feed URL pasted without encoding", () => {
    expect(parseHash("#/podcast/https://feeds.megaphone.fm/hardfork")).toEqual({ name: "podcast", feedUrl: "https://feeds.megaphone.fm/hardfork" });
  });

  it("ignores a bad moment time and falls back from bad stats reviews", () => {
    expect(parseHash("#/transcript/abc?t=soon")).toEqual({ name: "transcript", episodeId: "abc" });
    expect(parseHash("#/transcript/abc?t=-5")).toEqual({ name: "transcript", episodeId: "abc" });
    expect(parseHash("#/stats/review/decade/5")).toEqual({ name: "stats" });
    expect(parseHash("#/browse/list")).toEqual({ name: "browse" });
  });

  it("keeps ready-made browse lists out of the address", () => {
    const hash = formatHash({ name: "browseList", title: "Picks", items: [{ feedUrl: "x" } as never] });
    expect(hash).toBe("#/browse/list?title=Picks");
  });
});
