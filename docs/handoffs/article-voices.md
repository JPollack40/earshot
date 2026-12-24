# Article voices (Deepgram)

**What:** Settings > Articles picks the voice that reads web articles shared to Earshot: the phone's own (default, free) or one
of six Deepgram Aura-2 voices, with a sample button. Serena chose Deepgram over Google Cloud and Gemini on 2026-12-24.

- `supabase/functions/speak`: one paragraph (at most 2,000 characters) in, raw 24 kHz samples out. Stores nothing, opts out of
  training, and stops with the "Transcribe with Deepgram" switch because it spends the same credit. Needs `DEEPGRAM_API_KEY`.
- `data/articles/CloudVoice.kt`: voices, cost, retries, and pieces kept until the article is finished so nothing is paid for twice.
- `work/ArticleWorker.kt`: the phone's voice reads the whole article when Deepgram can't, when signed out, or over 50,000 characters
  (about $1.50). The "Article ready" notification says which voice read it and what it cost.
- Off by default on every phone, so friends don't spend the shared credit without choosing to.
- No Room or SQL change. The small-file step (.m4a) was already in main from PR 55.

**Price:** $0.030 per 1,000 characters (read 2026-12-24, deepgram.com/pricing), about 36 cents for 2,000 words.

**Open:** an article already in the library keeps its old voice (sharing it again only queues it again).
