// Audiobook bookmarks: the "transcribe" function's clip input (a WAV sent by the phone) and its answer.
// Node runs the function's TypeScript directly (type stripping); Deno.serve and Deepgram are stubbed.
import { test } from "node:test";
import assert from "node:assert/strict";

let serve;
const env = { SUPABASE_URL: "https://project.test", DEEPGRAM_API_KEY: "dg" };
globalThis.Deno = { serve: (h) => (serve = h), env: { get: (k) => env[k] } };
const { decodeClip, CLIP_LISTEN, MAX_CLIP_BASE64 } = await import("../functions/transcribe/index.ts");

const wav = Buffer.concat([Buffer.from("RIFF\x04\x00\x00\x00WAVE"), Buffer.from([1, 2, 255])]);

test("a WAV clip is decoded byte for byte", () => {
  assert.deepEqual([...decodeClip(wav.toString("base64")).bytes], [...wav]);
});

test("anything else is refused", () => {
  assert.equal(decodeClip("").status, 400);
  assert.equal(decodeClip(42).status, 400);
  assert.equal(decodeClip("%%%").status, 400);
  assert.equal(decodeClip(Buffer.from("not a wav file").toString("base64")).status, 400);
  assert.equal(decodeClip("A".repeat(MAX_CLIP_BASE64 + 4)).status, 413);
});

function call(body, deepgram, signedIn = true) {
  const sent = [];
  globalThis.fetch = async (url, init) => {
    url = String(url);
    if (url.includes("/auth/v1/user")) return new Response("{}", { status: signedIn ? 200 : 401 });
    if (url.includes("app_config")) return Response.json([]);
    sent.push({ url, init });
    return deepgram();
  };
  const req = new Request("https://project.test/functions/v1/transcribe", {
    method: "POST",
    headers: { authorization: "Bearer t", apikey: "k" },
    body: JSON.stringify(body),
  });
  return serve(req).then(async (res) => ({ status: res.status, body: await res.json(), sent }));
}

test("the clip goes to Deepgram as audio, opted out of training, and the words come back", async () => {
  const r = await call({ clipBase64: wav.toString("base64") }, () =>
    Response.json({ results: { channels: [{ alternatives: [{ transcript: "Everyone is\nguilty of  something.", words: [] }] }] } }));
  assert.equal(r.status, 200);
  assert.deepEqual(r.body, { text: "Everyone is guilty of something." });
  assert.equal(r.sent.length, 1);
  assert.equal(r.sent[0].url, CLIP_LISTEN);
  assert.match(CLIP_LISTEN, /mip_opt_out=true/);
  assert.doesNotMatch(CLIP_LISTEN, /diarize/);
  assert.equal(r.sent[0].init.headers["Content-Type"], "audio/wav");
});

test("no speech is an empty text, and Deepgram being busy is passed on", async () => {
  const quiet = await call({ clipBase64: wav.toString("base64") }, () => Response.json({ results: { channels: [{ alternatives: [{ transcript: "" }] }] } }));
  assert.deepEqual(quiet.body, { text: "" });
  const busy = await call({ clipBase64: wav.toString("base64") }, () => Response.json({ err_msg: "slow down" }, { status: 429 }));
  assert.equal(busy.status, 429);
});

test("signed out: nothing is sent to Deepgram", async () => {
  const r = await call({ clipBase64: wav.toString("base64") }, () => Response.json({}), false);
  assert.equal(r.status, 401);
  assert.equal(r.sent.length, 0);
});
