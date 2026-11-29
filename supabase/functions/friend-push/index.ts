// Earshot: tell a friend's phone at once that you sent them something (Supabase Edge Function "friend-push"),
// row 33b (Send to a friend).
//
// The phone and the web player call this right after send_episode() (023_friends_sends.sql) with the new send's
// id. Only the sender can ask; each send is pushed once (pushed_at), so calling again does nothing. It sends each
// of the recipient's registered phones a Firebase data message { type: "friend_send", ... }; the phone shows
// "Serena sent you ..." with Play. If this call fails, the new-episodes function sends the push within 15 minutes.
//
// Secrets: FCM_SERVICE_ACCOUNT (already there for new-episodes). Without it this does nothing.
// Provided by Supabase: SUPABASE_URL, SUPABASE_SECRET_KEYS (or SUPABASE_SERVICE_ROLE_KEY).
// Verify JWT: OFF. The function checks the sign-in itself (auth/v1/user) before doing anything.
// Body { id }. Returns { sent }. Errors: 401 not signed in, 400 no id, 404 not your send.

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "apikey, authorization, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { ...CORS, "Content-Type": "application/json; charset=utf-8" } });
}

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

async function db(path: string, init: RequestInit = {}): Promise<unknown> {
  const key = serviceKey();
  const headers: Record<string, string> = { apikey: key, "Content-Type": "application/json", ...(init.headers as Record<string, string> ?? {}) };
  if (key.startsWith("eyJ")) headers.Authorization = `Bearer ${key}`;
  const res = await fetch(`${Deno.env.get("SUPABASE_URL")}/rest/v1/${path}`, { ...init, headers });
  const text = await res.text();
  if (!res.ok) throw new Error(`Database ${path.split("?")[0]}: HTTP ${res.status} ${text.slice(0, 300)}`);
  return text ? JSON.parse(text) : null;
}

type ServiceAccount = { project_id: string; client_email: string; private_key: string; token_uri?: string };

function b64url(data: Uint8Array | string): string {
  const bytes = typeof data === "string" ? new TextEncoder().encode(data) : data;
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function fcmAccessToken(sa: ServiceAccount): Promise<string> {
  const now = Math.floor(Date.now() / 1000);
  const aud = sa.token_uri ?? "https://oauth2.googleapis.com/token";
  const unsigned = b64url(JSON.stringify({ alg: "RS256", typ: "JWT" })) + "." + b64url(JSON.stringify({
    iss: sa.client_email,
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud,
    iat: now,
    exp: now + 3600,
  }));
  const pem = sa.private_key.replace(/-----[^-]+-----/g, "").replace(/\s+/g, "");
  const der = Uint8Array.from(atob(pem), (c) => c.charCodeAt(0));
  const key = await crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const sig = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned)));
  const res = await fetch(aud, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: unsigned + "." + b64url(sig) }),
  });
  if (!res.ok) throw new Error(`Google token: HTTP ${res.status} ${(await res.text()).slice(0, 200)}`);
  return (await res.json()).access_token;
}

type SendRow = {
  id: string;
  sender_id: string;
  recipient_id: string | null;
  sender_name: string;
  episode_id: string;
  episode_title: string;
  podcast_title: string;
  image_url: string | null;
  start_ms: number;
  note: string;
  pushed_at: string | null;
};

/** The data message for one send (the phone builds the notification itself). Shared with new-episodes. */
function sendMessage(s: SendRow): Record<string, string> {
  return {
    type: "friend_send",
    send_id: s.id,
    from: s.sender_name ?? "",
    episode_id: s.episode_id ?? "",
    title: s.episode_title ?? "",
    podcast: s.podcast_title ?? "",
    image: s.image_url ?? "",
    start_ms: String(s.start_ms ?? 0),
    note: (s.note ?? "").slice(0, 300),
  };
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response(null, { headers: CORS });
  if (req.method !== "POST") return json({ error: "POST only" }, 405);

  const base = Deno.env.get("SUPABASE_URL");
  const auth = req.headers.get("authorization") ?? "";
  const apikey = req.headers.get("apikey") ?? "";
  if (!base || !auth.toLowerCase().startsWith("bearer ") || !apikey) return json({ error: "Sign in first" }, 401);
  const who = await fetch(`${base}/auth/v1/user`, { headers: { Authorization: auth, apikey } });
  if (!who.ok) return json({ error: "Sign in first" }, 401);
  const userId = String((await who.json())?.id ?? "");
  if (!/^[0-9a-f-]{36}$/i.test(userId)) return json({ error: "Sign in first" }, 401);

  let id = "";
  try {
    id = String((await req.json())?.id ?? "");
  } catch (_) {
    // no body
  }
  if (!/^[0-9a-f-]{36}$/i.test(id)) return json({ error: "Which send?" }, 400);

  try {
    const rows = await db(`sends?select=id,sender_id,recipient_id&id=eq.${id}`) as SendRow[];
    if (!rows.length || rows[0].sender_id !== userId) return json({ error: "Not your send" }, 404);
    if (!rows[0].recipient_id) return json({ sent: 0 }); // a link: nobody to tell
    const raw = Deno.env.get("FCM_SERVICE_ACCOUNT");
    if (!raw) return json({ sent: 0 });
    // Claim it, so it's pushed once even if new-episodes runs at the same moment.
    const claimed = await db(`sends?id=eq.${id}&pushed_at=is.null&select=*`, {
      method: "PATCH",
      headers: { Prefer: "return=representation" },
      body: JSON.stringify({ pushed_at: new Date().toISOString() }),
    }) as SendRow[];
    if (!claimed.length) return json({ sent: 0 });
    const s = claimed[0];
    const devices = await db(`push_devices?select=token&user_id=eq.${s.recipient_id}`) as { token: string }[];
    if (!devices.length) return json({ sent: 0 });
    const sa = JSON.parse(raw) as ServiceAccount;
    const token = await fcmAccessToken(sa);
    let sent = 0;
    for (const d of devices) {
      const res = await fetch(`https://fcm.googleapis.com/v1/projects/${sa.project_id}/messages:send`, {
        method: "POST",
        headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
        body: JSON.stringify({ message: { token: d.token, data: sendMessage(s), android: { priority: "high", ttl: "86400s" } } }),
      });
      if (res.ok) sent++;
      else {
        const text = await res.text();
        if (res.status === 404 || text.includes("UNREGISTERED")) {
          await db(`push_devices?token=eq.${encodeURIComponent(d.token)}`, { method: "DELETE" });
        }
      }
    }
    return json({ sent });
  } catch (e) {
    return json({ error: String((e as Error)?.message ?? e).slice(0, 300) }, 502);
  }
});
