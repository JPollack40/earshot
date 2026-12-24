// Row 27 (A12): the "ai" function's quote check against the shared cases in shared/test-vectors/quoteMatch.json.
// Node runs the function's TypeScript directly (type stripping); Deno.serve is stubbed so nothing starts.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

globalThis.Deno = { serve() {}, env: { get: () => undefined } };
const { quoteFound, quoteWords } = await import("../functions/ai/index.ts");
const v = JSON.parse(readFileSync(new URL("../../shared/test-vectors/quoteMatch.json", import.meta.url), "utf8"));

for (const c of v.cases) {
  test(`quote check: ${c.name}`, () => {
    assert.equal(quoteFound(v.segments, c.at, c.text), c.found);
  });
}

test("quote words: case, accents, apostrophes, punctuation and fillers", () => {
  assert.deepEqual(quoteWords("Um, DON’T go—Café!"), ["dont", "go", "cafe"]);
});
