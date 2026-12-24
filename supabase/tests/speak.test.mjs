// The "speak" function: articles read aloud by Deepgram Aura-2. Deno.serve and the network are stubbed.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

let serve;
const env = { SUPABASE_URL: "https://project.test", DEEPGRAM_API_KEY: "dg" };
globalThis.Deno = { serve: (h) => (serve = h), env: { get: (k) => env[k] } };
const { readBody, MAX_CHARS, VOICES } = await import("../functions/speak/index.ts");

async function call(body, { deepgram, signedIn = true, config = [] } = {}) {
  const sent = [];
  globalThis.fetch = async (url, init) => {
    url = String(url);
    if (url.includes("/auth/v1/user")) return new Response("{}", { status: signedIn ? 200 : 401 });
    if (url.includes("app_config")) return Response.json(config);
    sent.push({ url: new URL(url), init });
    return deepgram ? deepgram() : new Response(new Uint8Array([1, 2, 3, 4]));
  };
  const res = await serve(new Request("https://project.test/functions/v1/speak", {
    method: "POST",
    headers: { authorization: "Bearer t", apikey: "k" },
    body: JSON.stringify(body),
  }));
  return { res, sent };
}

test("the text goes to the chosen voice, opted out of training, and the samples come back untouched", async () => {
  const { res, sent } = await call({ text: " Hello there. ", voice: "draco" });
  assert.equal(res.status, 200);
  assert.deepEqual([...new Uint8Array(await res.arrayBuffer())], [1, 2, 3, 4]);
  const q = sent[0].url.searchParams;
  assert.equal(q.get("model"), "aura-2-draco-en");
  assert.equal(q.get("encoding"), "linear16");
  assert.equal(q.get("container"), "none");
  assert.equal(q.get("sample_rate"), "24000");
  assert.equal(q.get("mip_opt_out"), "true");
  assert.deepEqual(JSON.parse(sent[0].init.body), { text: "Hello there." });
});

test("nothing is spent on a bad request, a signed-out caller or while paused", async () => {
  for (const body of [{}, { text: " ", voice: "athena" }, { text: "Hi", voice: "../x" }, { text: "a".repeat(MAX_CHARS + 1), voice: "athena" }]) {
    const { res, sent } = await call(body);
    assert.equal(res.status, 400);
    assert.equal(sent.length, 0);
  }
  const out = await call({ text: "Hi", voice: "athena" }, { signedIn: false });
  assert.equal(out.res.status, 401);
  assert.equal(out.sent.length, 0);
  const off = await call({ text: "Hi", voice: "athena" }, { config: [{ transcribe_on: false, paused_message: "Back soon" }] });
  assert.equal(off.res.status, 503);
  assert.deepEqual(await off.res.json(), { error: "Back soon", paused: true });
  assert.equal(off.sent.length, 0);
});

test("Deepgram's refusals keep a useful status", async () => {
  for (const [from, to] of [[401, 500], [402, 402], [413, 422], [429, 429], [503, 502]]) {
    const { res } = await call({ text: "Hi", voice: "athena" }, { deepgram: () => Response.json({ err_msg: "no" }, { status: from }) });
    assert.equal(res.status, to);
    assert.match((await res.json()).error, /^Deepgram: no/);
  }
});

test("an article can't contain Deepgram's voice commands", () => {
  assert.equal(readBody({ text: "a \\{pause:5s\\} b", voice: "athena" }).text, "a {pause:5s} b");
});

test("the phone offers the same voices", () => {
  const kt = readFileSync(new URL("../../android/app/src/main/java/com/earshot/app/data/articles/CloudVoice.kt", import.meta.url), "utf8");
  assert.deepEqual([...kt.matchAll(/^\s+Voice\("(\w+)"/gm)].map((m) => m[1]), VOICES);
});
