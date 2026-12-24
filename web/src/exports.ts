// Row 30 (H13): plain-file exports a friend can take to any other app. Subscriptions as OPML (every
// podcast app imports it) and listening history as CSV (any spreadsheet). The same rules as the phone
// (android/.../data/export/Exports.kt), checked against shared/test-vectors/exports.json.

export interface OpmlFeed {
  title: string;
  url: string;
}

export interface ListenForCsv {
  id: string;
  episode_id: string;
  feed_url: string;
  podcast_title: string;
  episode_title: string;
  started_at: number;
  ended_at: number;
  listened_ms: number;
  from_ms?: number;
  to_ms: number;
  speed: number;
  device: string;
}

// Characters XML 1.0 doesn't allow, then runs of ordinary white space (spelled out: JS's \s also
// matches Unicode spaces, Java's doesn't).
const BAD_XML = /[\u0000-\u0008\u000B\u000C\u000E-\u001F]/g;
const SPACES = /[ \t\n\r]+/g;

const clean = (s: string) => s.replace(BAD_XML, "").replace(SPACES, " ").trim();

export function xmlEscape(s: string): string {
  return s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&apos;");
}

/** "Sat, 28 Nov 2026 07:15:00 GMT" (RFC 822, as OPML wants). */
export function rfc822(ms: number): string {
  return new Date(ms).toUTCString();
}

/** An OPML 2.0 file of [feeds], in the order given; blank and repeated addresses are left out. */
export function buildOpml(feeds: OpmlFeed[], createdMs: number): string {
  const seen = new Set<string>();
  const lines = [
    `<?xml version="1.0" encoding="UTF-8"?>`,
    `<opml version="2.0">`,
    `  <head>`,
    `    <title>Earshot subscriptions</title>`,
    `    <dateCreated>${rfc822(createdMs)}</dateCreated>`,
    `  </head>`,
    `  <body>`,
  ];
  for (const f of feeds) {
    const url = clean(f.url);
    if (!url || seen.has(url)) continue;
    seen.add(url);
    const title = xmlEscape(clean(f.title) || url);
    lines.push(`    <outline type="rss" text="${title}" title="${title}" xmlUrl="${xmlEscape(url)}"/>`);
  }
  lines.push(`  </body>`, `</opml>`, ``);
  return lines.join("\n");
}

export const CSV_HEADER = ["started_utc", "ended_utc", "podcast", "episode", "listened_minutes", "from", "to", "speed", "device", "feed_url", "episode_id"];

/**
 * One CSV field (RFC 4180). [text] fields from feeds that start like a formula (= + - @, tab, CR) get a
 * leading apostrophe, so a spreadsheet shows them instead of running them.
 */
export function csvField(v: string, text = false): string {
  let s = v;
  if (text && /^[=+\-@\t\r]/.test(s)) s = `'${s}`;
  return /[",\r\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
}

/** "2026-11-28T07:15:00Z" */
export function isoUtc(ms: number): string {
  return `${new Date(ms).toISOString().slice(0, 19)}Z`;
}

/** "1:02:05" (whole seconds, rounded down). */
export function hms(ms: number): string {
  const s = Math.floor(Math.max(0, ms) / 1000);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  return `${h}:${String(m).padStart(2, "0")}:${String(s % 60).padStart(2, "0")}`;
}

/** Minutes with one decimal, rounded half up: 90_000 ms -> "1.5". */
export function minutes(ms: number): string {
  const tenths = Math.round(Math.max(0, ms) / 6000);
  return `${Math.floor(tenths / 10)}.${tenths % 10}`;
}

/** Playback speed to two decimals without trailing zeros: 1 -> "1", 1.5 -> "1.5", 1.25 -> "1.25". */
export function speedText(speed: number): string {
  const h = Math.round((Number.isFinite(speed) ? speed : 1) * 100);
  const whole = Math.floor(h / 100);
  const frac = String(h % 100).padStart(2, "0").replace(/0+$/, "");
  return frac ? `${whole}.${frac}` : String(whole);
}

/** Listening history as CSV, oldest first, one row per stretch of listening. CRLF line ends, header first. */
export function buildListensCsv(listens: ListenForCsv[]): string {
  const rows = [...listens].sort((a, b) => a.started_at - b.started_at || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
  const out = [CSV_HEADER.join(",")];
  for (const l of rows) {
    out.push(
      [
        isoUtc(l.started_at),
        isoUtc(l.ended_at),
        csvField(l.podcast_title, true),
        csvField(l.episode_title, true),
        minutes(l.listened_ms),
        hms(l.from_ms ?? 0),
        hms(l.to_ms),
        speedText(l.speed),
        csvField(l.device, true),
        csvField(l.feed_url, true),
        csvField(l.episode_id, true),
      ].join(","),
    );
  }
  return out.join("\r\n") + "\r\n";
}

/** "2026-11-28", local date, for file names. */
export function fileDate(d = new Date()): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

/** Saves [text] as a download. CSV gets a byte-order mark so Excel reads accents right. */
export function download(name: string, text: string, type: string) {
  const blob = new Blob([type.startsWith("text/csv") ? "﻿" + text : text], { type });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
}
