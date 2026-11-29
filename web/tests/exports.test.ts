// Row 30 (H13): the OPML and CSV exports, against shared/test-vectors/exports.json (the phone's
// SharedVectorsTest checks the same cases) plus a few web-only details.
import { readFileSync } from "node:fs";
import { describe, expect, test } from "vitest";
import { buildListensCsv, buildOpml, csvField, hms, isoUtc, minutes, speedText, xmlEscape } from "../src/exports";

const v = JSON.parse(readFileSync(new URL("../../shared/test-vectors/exports.json", import.meta.url), "utf8"));

describe("exports (shared vectors)", () => {
  for (const c of v.opml) {
    test(`OPML: ${c.name}`, () => {
      expect(buildOpml(c.feeds, c.createdMs)).toBe(c.expected);
    });
  }
  for (const c of v.csv) {
    test(`CSV: ${c.name}`, () => {
      expect(buildListensCsv(c.listens)).toBe(c.expected);
    });
  }
});

describe("export pieces", () => {
  test("xml escaping covers all five", () => {
    expect(xmlEscape(`a&b<c>d"e'f`)).toBe("a&amp;b&lt;c&gt;d&quot;e&apos;f");
  });
  test("csv fields", () => {
    expect(csvField("plain")).toBe("plain");
    expect(csvField("a,b")).toBe('"a,b"');
    expect(csvField('say "hi"')).toBe('"say ""hi"""');
    expect(csvField("=SUM(A1)", true)).toBe("'=SUM(A1)");
    expect(csvField("=SUM(A1)")).toBe("=SUM(A1)");
    expect(csvField("@me, you", true)).toBe(`"'@me, you"`);
  });
  test("times and numbers", () => {
    expect(isoUtc(0)).toBe("1970-01-01T00:00:00Z");
    expect(hms(3_725_999)).toBe("1:02:05");
    expect(hms(-5)).toBe("0:00:00");
    expect(minutes(90_000)).toBe("1.5");
    expect(minutes(3_000)).toBe("0.1"); // 0.05 min rounds up
    expect(minutes(36_000_000)).toBe("600.0");
    expect(speedText(1)).toBe("1");
    expect(speedText(1.25)).toBe("1.25");
    expect(speedText(2.5)).toBe("2.5");
    expect(speedText(0.8)).toBe("0.8");
  });
  test("the OPML imports back (round trip through DOMParser-free parse)", () => {
    const xml = buildOpml([{ title: "99% Invisible", url: "https://feeds.example.com/99?x=1&y=2" }], 0);
    const m = xml.match(/xmlUrl="([^"]*)"/);
    expect(m?.[1].replace(/&amp;/g, "&")).toBe("https://feeds.example.com/99?x=1&y=2");
  });
});
