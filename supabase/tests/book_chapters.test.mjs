// Audiobook chapters: sound sent to "transcribe" in pieces, and chapter text sent to "ai". Neither is stored.
// Node runs the functions' TypeScript directly (type stripping); Deno.serve, Deepgram and Gemini are stubbed.
import { test } from "node:test";
import assert from "node:assert/strict";

const handlers = [];
const env = { SUPABASE_URL: "https://project.test", DEEPGRAM_API_KEY: "dg", GEMINI_API_KEY: "gm" };
globalThis.Deno = { serve: (h) => handlers.push(h), env: { get: (k) => env[k] } };
const { MAX_PIECE_BYTES } = await import("../functions/transcribe/index.ts");
const { bookSegments } = await import("../functions/ai/index.ts");
const [transcribe, ai] = handlers;

async function call(handler, path, init, answer, signedIn = true) {
  const sent = [];
  globalThis.fetch = async (url, req) => {
    url = String(url);
    if (url.includes("/auth/v1/user")) return new Response("{}", { status: signedIn ? 200 : 401 });
    if (url.includes("app_config")) return Response.json([]);
    sent.push({ url, init: req });
    return answer();
  };
  const headers = { authorization: "Bearer t", apikey: "k", ...init.headers };
  const res = await handler(new Request(`https://project.test/functions/v1/${path}`, { method: "POST", ...init, headers }));
  return { status: res.status, body: await res.json(), sent };
}

const heard = () =>
  Response.json({
    metadata: { duration: 12.5 },
    results: { channels: [{ alternatives: [{ transcript: "Peach velvet.", words: [
      { punctuated_word: "Peach", start: 1, end: 1.4 },
      { punctuated_word: "velvet.", start: 1.5, end: 2 },
    ] }] }] },
  });
const piece = (bytes, type) => ({ body: bytes, headers: { "content-type": type } });

test("a piece goes to Deepgram as it came, without speaker labels and opted out of training", async () => {
  const r = await call(transcribe, "transcribe?piece=1&keyterm=Citra&keyterm=High%20Blade", piece(new Uint8Array([255, 241, 7]), "audio/aac"), heard);
  assert.equal(r.status, 200);
  assert.deepEqual(r.body, { endMs: 12500, segments: [{ s: 1000, e: 2000, t: "Peach velvet.", sp: null }] });
  assert.equal(r.sent.length, 1);
  const { url, init } = r.sent[0];
  assert.ok(url.startsWith("https://api.deepgram.com/") && url.includes("mip_opt_out=true") && !url.includes("diarize"));
  assert.ok(url.endsWith("&keyterm=Citra&keyterm=High%20Blade"));
  assert.equal(init.headers["Content-Type"], "audio/aac");
  assert.deepEqual([...new Uint8Array(init.body)], [255, 241, 7]);
});

test("silence is an empty list, and bad pieces never reach Deepgram", async () => {
  const quiet = await call(transcribe, "transcribe?piece=1", piece("x", "audio/mpeg"), () => Response.json({ metadata: { duration: 3 }, results: { channels: [] } }));
  assert.deepEqual(quiet.body, { endMs: 3000, segments: [] });
  for (const [init, status] of [
    [piece("x", "text/plain"), 415],
    [piece("", "audio/aac"), 400],
    [piece(new Uint8Array(MAX_PIECE_BYTES + 1), "audio/aac"), 413],
  ]) {
    const r = await call(transcribe, "transcribe?piece=1", init, heard);
    assert.equal(r.status, status);
    assert.equal(r.sent.length, 0);
  }
  assert.equal((await call(transcribe, "transcribe?piece=1", piece("x", "audio/aac"), heard, false)).status, 401);
});

test("used-up Deepgram credit is passed on", async () => {
  const r = await call(transcribe, "transcribe?piece=1", piece("x", "audio/aac"), () => Response.json({ err_msg: "no credit" }, { status: 402 }));
  assert.equal(r.status, 402);
  assert.match(r.body.error, /credit used up/);
});

test("only readable lines are taken, in order", () => {
  assert.deepEqual(bookSegments([{ s: 9, e: 5, t: "b" }, { s: 1, e: 2, t: "a" }, { s: "x", t: "c" }, { s: 3, t: " " }, null]), [
    { s: 1, e: 2, t: "a" },
    { s: 9, e: 9, t: "b" },
  ]);
  assert.deepEqual(bookSegments("no"), []);
});

const segments = [{ s: 0, e: 9000, t: "Citra met Scythe Faraday at the door." }, { s: 60_000, e: 69_000, t: "Rowan ran." }];
const gemini = (o) => () => Response.json({ candidates: [{ content: { parts: [{ text: JSON.stringify(o) }] } }] });
const askAi = (body, answer, signedIn) =>
  call(ai, "ai", { body: JSON.stringify({ episodeId: "book-1", title: "Chapter 1", podcast: "Scythe", segments, ...body }) }, answer, signedIn);
const promptOf = (r) => JSON.parse(r.sent[0].init.body).contents[0].parts[0].text;

test("a chapter's summary comes from the text sent, and nothing is read or saved on the server", async () => {
  const r = await askAi({ kind: "summary" }, gemini({ summary: "They met.", points: [{ at: "0:00", text: "The door" }] }));
  assert.equal(r.status, 200);
  assert.deepEqual(r.body.data, { summary: "They met.", points: [{ at: 0, text: "The door" }] });
  assert.equal(r.body.saved, false);
  assert.equal(r.sent.length, 1, "only Gemini was called");
  assert.ok(r.sent[0].url.includes("generativelanguage"));
  const p = promptOf(r);
  assert.match(p, /You may know this book/);
  assert.match(p, /Book: Scythe\nChapter: Chapter 1/);
  assert.match(p, /\[0:00\] Citra met/);
  assert.doesNotMatch(p, /podcast/i);
});

test("who's who keeps only names said in the chapter", async () => {
  const r = await askAi({ kind: "mentions" }, gemini({ mentions: [
    { at: "0:00", name: "Scythe Faraday", type: "person", note: "at the door" },
    { at: "0:00", name: "Scythe Goddard", type: "person", note: "from later in the book" },
  ] }));
  assert.deepEqual(r.body.data.mentions.map((m) => m.name), ["Scythe Faraday"]);
});

test("questions and recaps work on the text sent; a recap stops at the listener's place", async () => {
  const a = await askAi({ kind: "ask", question: "Who ran?" }, gemini({ answer: "Rowan.", quotes: [{ at: "1:00", text: "Rowan ran." }] }));
  assert.deepEqual(a.body.data.quotes, [{ at: 60_000, text: "Rowan ran.", found: true }]);
  assert.doesNotMatch(promptOf(a), /podcast/i);
  const r = await askAi({ kind: "recap", upToMs: 40_000 }, gemini({ summary: "So far.", points: [{ at: "1:00", text: "later" }] }));
  assert.doesNotMatch(promptOf(r), /Rowan ran/);
  assert.deepEqual(r.body.data.points, []);
});

test("other kinds, empty chapters and signed-out callers are refused before Gemini", async () => {
  for (const [body, status, signedIn] of [
    [{ kind: "ads" }, 400, true],
    [{ kind: "highlights" }, 400, true],
    [{ kind: "summary", segments: [] }, 400, true],
    [{ kind: "summary" }, 401, false],
  ]) {
    const r = await askAi(body, gemini({}), signedIn);
    assert.equal(r.status, status);
    assert.equal(r.sent.length, 0);
  }
});
