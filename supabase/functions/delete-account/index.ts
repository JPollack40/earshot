// Earshot: "Delete my account and data" (Supabase Edge Function "delete-account"), row 30 (I2).
//
// One function for both ways in, so the deleting code lives in one place:
//   - self-service, from the phone (Settings > Sync) and the web player (Account):
//       POST { confirm: "DELETE" }                       deletes the caller's own account
//       POST { preview: true }                           what would be deleted (row counts), nothing changes
//   - the owner console (web, Owner > People):
//       POST { user_id, confirm: "DELETE" }              an owner deletes a friend's account
//       POST { user_id, preview: true }
// Owner accounts (public.app_owners) are never deleted here, by themselves or by another owner: remove
// the app_owners row in the SQL Editor first if that is really wanted. This keeps Serena's own library
// one typo away from nothing.
//
// What a delete does, in order:
//   1. counts the person's rows (public.account_data_counts, 020) for the answer;
//   2. removes their files in Supabase Storage, if any (public.account_storage_objects, 020): Supabase
//      refuses to delete a user who owns Storage objects. Earshot stores none today;
//   3. deletes the sign-in (Auth admin API). Every table with their rows (subscriptions, episodes and
//      positions, settings, transcripts, bookmarks, playlists, listening history, push registrations,
//      AI results, Browse choices, problem reports, now playing, devices) cascades from it (001-017),
//      and their sessions end;
//   4. counts again and reports anything left (expected: nothing).
// Signing out locally is the app's job (the answer says ok). Weekly encrypted backups keep a copy for up
// to 90 days (see the privacy page).
//
// Secrets: none new. Provided by Supabase: SUPABASE_URL, SUPABASE_SECRET_KEYS (or the legacy
// SUPABASE_SERVICE_ROLE_KEY). Verify JWT: OFF (the function checks the sign-in itself, as the others).

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "apikey, authorization, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { ...CORS, "Content-Type": "application/json; charset=utf-8" } });
}

const base = () => Deno.env.get("SUPABASE_URL") ?? "";

/** The new secret key first; the legacy service_role key only while no secret key exists. */
function serviceKey(): string {
  try {
    const keys = Object.values(JSON.parse(Deno.env.get("SUPABASE_SECRET_KEYS") ?? "{}") as Record<string, string>);
    if (keys.length) return keys[0];
  } catch (_) {
    // not set
  }
  const legacy = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (legacy) return legacy;
  throw new Error("No service role / secret key in the function's environment");
}

function serviceHeaders(): Record<string, string> {
  const key = serviceKey();
  const h: Record<string, string> = { apikey: key, "Content-Type": "application/json" };
  if (key.startsWith("eyJ")) h.Authorization = `Bearer ${key}`;
  return h;
}

async function call(path: string, init: RequestInit = {}): Promise<{ status: number; body: unknown }> {
  const res = await fetch(`${base()}${path}`, { ...init, headers: { ...serviceHeaders(), ...(init.headers as Record<string, string> ?? {}) } });
  const text = await res.text();
  let body: unknown = text;
  try {
    body = text ? JSON.parse(text) : null;
  } catch (_) {
    // keep the text
  }
  return { status: res.status, body };
}

function message(body: unknown): string {
  if (body && typeof body === "object") {
    const o = body as Record<string, unknown>;
    return String(o.msg ?? o.message ?? o.error_description ?? o.error ?? JSON.stringify(o)).slice(0, 300);
  }
  return String(body ?? "").slice(0, 300);
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

interface Counts {
  tables: Record<string, number>;
  not_cascading: string[];
}

/** Row counts per table for one person, or null before 020_account_delete.sql has been run. */
async function counts(userId: string): Promise<Counts | null> {
  const r = await call("/rest/v1/rpc/account_data_counts", { method: "POST", body: JSON.stringify({ target: userId }) });
  if (r.status === 404) return null;
  if (r.status >= 300) throw new Error(`Counting rows: HTTP ${r.status} ${message(r.body)}`);
  const c = r.body as Counts;
  const tables: Record<string, number> = {};
  for (const [k, v] of Object.entries(c.tables ?? {})) tables[k] = Number(v) || 0;
  return { tables, not_cascading: c.not_cascading ?? [] };
}

async function isOwner(userId: string): Promise<boolean> {
  const r = await call(`/rest/v1/app_owners?user_id=eq.${userId}&select=user_id`);
  if (r.status === 404) return false; // 014 not run: nobody is an owner
  if (r.status >= 300) throw new Error(`Checking owners: HTTP ${r.status} ${message(r.body)}`);
  return Array.isArray(r.body) && r.body.length > 0;
}

/** Removes the person's Storage files. Returns how many, or null when 020 hasn't been run. */
async function removeFiles(userId: string): Promise<number | null> {
  const r = await call("/rest/v1/rpc/account_storage_objects", { method: "POST", body: JSON.stringify({ target: userId }) });
  if (r.status === 404) return null;
  if (r.status >= 300) throw new Error(`Listing files: HTTP ${r.status} ${message(r.body)}`);
  const rows = (r.body as { bucket_id: string; name: string }[]) ?? [];
  const byBucket = new Map<string, string[]>();
  for (const o of rows) byBucket.set(o.bucket_id, [...(byBucket.get(o.bucket_id) ?? []), o.name]);
  for (const [bucket, names] of byBucket) {
    for (let i = 0; i < names.length; i += 500) {
      const d = await call(`/storage/v1/object/${encodeURIComponent(bucket)}`, { method: "DELETE", body: JSON.stringify({ prefixes: names.slice(i, i + 500) }) });
      if (d.status >= 300) throw new Error(`Deleting files in ${bucket}: HTTP ${d.status} ${message(d.body)}`);
    }
  }
  return rows.length;
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: CORS });
  if (req.method !== "POST") return json({ error: "Use POST" }, 405);

  const auth = req.headers.get("authorization") ?? "";
  const apikey = req.headers.get("apikey") ?? "";
  if (!base() || !auth.toLowerCase().startsWith("bearer ") || !apikey) return json({ error: "Sign in first" }, 401);

  // Who is asking (their own sign-in, checked by Supabase Auth).
  const me = await fetch(`${base()}/auth/v1/user`, { headers: { Authorization: auth, apikey } });
  if (!me.ok) return json({ error: "Sign in first" }, 401);
  const caller = (await me.json()) as { id?: string; email?: string };
  if (!caller.id) return json({ error: "Sign in first" }, 401);

  let body: { confirm?: string; preview?: boolean; user_id?: string };
  try {
    body = await req.json();
  } catch (_) {
    body = {};
  }

  try {
    const target = (body.user_id ?? "").trim() || caller.id;
    if (!UUID.test(target)) return json({ error: "That account id doesn't look right" }, 400);
    const self = target === caller.id;
    if (!self && !(await isOwner(caller.id))) return json({ error: "Owners only" }, 403);
    if (await isOwner(target)) {
      return json({ error: self ? "Owner accounts can't be deleted from the app." : "That is an owner account; it can't be deleted from the console." }, 403);
    }

    // The person's email, for the answer (and to check the account exists).
    const u = await call(`/auth/v1/admin/users/${target}`);
    if (u.status === 404) return json({ error: "No such account (already deleted?)" }, 404);
    if (u.status >= 300) throw new Error(`Reading the account: HTTP ${u.status} ${message(u.body)}`);
    const email = (u.body as { email?: string }).email ?? "";

    const before = await counts(target);
    if (body.preview) return json({ ok: true, preview: true, email, counts: before?.tables ?? null });

    if (body.confirm !== "DELETE") return json({ error: "Type DELETE to confirm" }, 400);

    const files = await removeFiles(target);
    const del = await call(`/auth/v1/admin/users/${target}`, { method: "DELETE" });
    if (del.status >= 300 && del.status !== 404) throw new Error(`Deleting the account: HTTP ${del.status} ${message(del.body)}`);

    const after = await counts(target);
    const left = after ? Object.entries(after.tables).filter(([, n]) => n > 0).map(([t, n]) => `${t}: ${n}`) : [];
    console.log(`delete-account: ${self ? "self" : "by owner"}, ${Object.values(before?.tables ?? {}).reduce((a, b) => a + b, 0)} rows, ${files ?? 0} files`);
    return json({ ok: true, email, deleted: before?.tables ?? null, files: files ?? 0, left });
  } catch (e) {
    console.error(e);
    return json({ error: String((e as Error).message ?? e) }, 500);
  }
});
