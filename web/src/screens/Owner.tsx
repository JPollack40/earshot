// Phase 21 (D1, D2): the owner console. Only accounts in public.app_owners can open it (the database
// refuses everyone else; see supabase/migrations/014_owner_console.sql). Friends' accounts and app
// versions, the device count against the 20 allowed, crash reports, the phase 16 switches, the
// Deepgram credit, and Create friend account (through the "owner" function). Row 30: per person, Reset
// password ("owner" function) and Delete account ("delete-account" function).
import { useEffect, useState } from "react";
import { callFunction, supabase } from "../supabase";
import type { Nav } from "./common";
import { deleteAccount, describeCounts, previewDelete } from "../account";

// Asked once per signed-in account: cleared on every sign-in or sign-out, so switching accounts in the
// same tab never keeps the last account's answer.
let ownerCache: boolean | null = null;
let ownerFor: string | null = null; // the user id ownerCache belongs to
const ownerListeners = new Set<(v: boolean) => void>();

function publish(v: boolean) {
  for (const l of ownerListeners) l(v);
}

function checkOwner(userId: string | null) {
  ownerFor = userId;
  ownerCache = false;
  publish(false);
  if (!userId) return;
  void supabase.rpc("is_owner").then(({ data, error }) => {
    if (ownerFor !== userId) return; // signed in as someone else meanwhile
    ownerCache = !error && data === true;
    publish(ownerCache);
  });
}

supabase.auth.onAuthStateChange((_event, session) => {
  const id = session?.user?.id ?? null;
  if (id !== ownerFor) checkOwner(id);
});

/** Whether the signed-in person is an owner (false until known, when signed out, or if 014 isn't run). */
export function useIsOwner(): boolean {
  const [v, setV] = useState<boolean>(ownerCache ?? false);
  useEffect(() => {
    ownerListeners.add(setV);
    if (ownerCache === null) {
      void supabase.auth.getSession().then(({ data }) => {
        const id = data.session?.user?.id ?? null;
        if (ownerCache === null || id !== ownerFor) checkOwner(id);
      });
    } else {
      setV(ownerCache);
    }
    return () => {
      ownerListeners.delete(setV);
    };
  }, []);
  return v;
}

interface Device {
  device_id: string;
  app_version: string;
  version_code: number;
  build_type: string;
  device: string;
  android: string;
  last_sync_at: string | null;
  last_seen_at: string;
}
interface Person {
  user_id: string;
  email: string;
  created_at: string;
  last_sign_in_at: string | null;
  owner: boolean;
  podcasts: number;
  crashes_30_days: number;
  devices: Device[];
}
interface Overview {
  people: Person[];
  devices_90_days: number;
  device_cap: number;
}
interface Crash {
  id: number;
  user_id: string;
  created_at: string;
  kind: string;
  app_version: string;
  device: string;
  android: string;
  summary: string;
  details: string;
  note: string;
}
interface Config {
  min_supported_version: string | null;
  hold_version: string | null;
  ai_on: boolean;
  ad_finding_on: boolean;
  transcribe_on: boolean;
  browse_ai_on: boolean;
  paused_message: string;
  banner: string | null;
  gemini_model: string | null;
  gemini_fallback_model: string | null;
  // Phase 21 (D4), after 015
  auto_prepare_on?: boolean;
  auto_prepare_hours?: number;
  auto_prepare_owners_only?: boolean;
}
interface Usage {
  deepgram_balance_usd: number | null;
  deepgram_checked_at: string | null;
  deepgram_error: string | null;
  warn_below_usd: number;
  warned_at: string | null;
  prepared_month?: string | null;
  prepared_ms?: number;
  prepared_count?: number;
}

const when = (iso: string | null) => (iso ? new Date(iso).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" }) : "never");

const SWITCHES: { key: keyof Config; label: string }[] = [
  { key: "ai_on", label: "AI (summaries, chapters, Ask, bookmark titles)" },
  { key: "ad_finding_on", label: "Find ads" },
  { key: "transcribe_on", label: "Transcribe with Deepgram" },
  { key: "browse_ai_on", label: "Browse suggestions (Gemini)" },
  { key: "auto_prepare_on", label: "Auto-prepare the shows ticked below (transcript, ads, chapters on arrival; uses Deepgram credit)" },
  { key: "auto_prepare_owners_only", label: "Auto-prepare only your own shows (untick: friends' ticked shows too)" },
];
const TEXTS: { key: keyof Config; label: string; hint: string }[] = [
  { key: "banner", label: "Banner", hint: "A short note at the top of everyone's app and web player. Empty = none." },
  { key: "paused_message", label: "Paused message", hint: "What a switched-off feature says." },
  { key: "min_supported_version", label: "Lowest supported version", hint: "e.g. 1.1.0: older release builds show Update needed (they keep working)." },
  { key: "hold_version", label: "Hold updates at", hint: "e.g. 1.1.0: the update check offers nothing newer." },
  { key: "gemini_model", label: "Gemini model", hint: "Empty = the function's secret or default." },
  { key: "gemini_fallback_model", label: "Gemini fallback model", hint: "Empty = the function's secret or default." },
  { key: "auto_prepare_hours", label: "Auto-prepare budget (audio hours a month)", hint: "Deepgram stops preparing once this much audio is done this month." },
];

export function OwnerPage({ nav }: { nav: Nav }) {
  const owner = useIsOwner();
  const [overview, setOverview] = useState<Overview | null>(null);
  const [crashes, setCrashes] = useState<Crash[]>([]);
  const [config, setConfig] = useState<Config | null>(null);
  const [draft, setDraft] = useState<Partial<Config>>({});
  const [usage, setUsage] = useState<Usage | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [note, setNote] = useState<string | null>(null);
  const [tick, setTick] = useState(0);

  useEffect(() => {
    if (!owner) return;
    setError(null);
    void (async () => {
      const [o, c, cfg, u] = await Promise.all([
        supabase.rpc("owner_overview"),
        supabase.rpc("owner_crashes", { p_limit: 50 }),
        supabase.from("app_config").select("*").eq("id", 1).maybeSingle(),
        supabase.from("usage_watch").select("*").eq("id", 1).maybeSingle(),
      ]);
      const failed = [o, c, cfg, u].find((r) => r.error);
      if (failed?.error) setError(failed.error.message);
      setOverview((o.data as Overview) ?? null);
      setCrashes((c.data as Crash[]) ?? []);
      setConfig((cfg.data as Config) ?? null);
      setDraft({});
      setUsage((u.data as Usage) ?? null);
    })();
  }, [owner, tick]);

  const back = (
    <button className="icon" title="Back" onClick={nav.back}>
      ←
    </button>
  );
  if (!owner) {
    return (
      <div className="page">
        <header className="bar">
          {back}
          <h1>Owner console</h1>
        </header>
        <p className="muted pad">This page is only for the app's owner.</p>
      </div>
    );
  }

  const saveConfig = async (patch: Partial<Config>) => {
    setNote(null);
    const { error: e } = await supabase.from("app_config").update(patch).eq("id", 1);
    if (e) setError(e.message);
    else {
      setNote("Saved. Phones pick it up within the hour (or at their next start).");
      setTick((t) => t + 1);
    }
  };

  const thisMonth = usage?.prepared_month?.slice(0, 7) === new Date().toISOString().slice(0, 7);
  const emailOf = new Map((overview?.people ?? []).map((p) => [p.user_id, p.email]));

  return (
    <div className="page owner">
      <header className="bar">
        {back}
        <div className="grow">
          <h1>Owner console</h1>
          <div className="meta">Only you can see this page.</div>
        </div>
        <button className="text" onClick={() => setTick((t) => t + 1)}>
          Refresh
        </button>
      </header>
      {error && <p className="error pad">{error}</p>}
      {note && <p className="pad">{note}</p>}

      <section className="owner-card">
        <h2>Deepgram credit</h2>
        {usage ? (
          <>
            <p className="owner-big">{usage.deepgram_balance_usd == null ? "Not checked yet" : `$${Number(usage.deepgram_balance_usd).toFixed(2)}`}</p>
            <p className="muted">
              Checked {when(usage.deepgram_checked_at)} (every 6 hours by the new-episodes check).
              {usage.warned_at ? ` Warning sent ${when(usage.warned_at)}.` : ""}
            </p>
            {usage.deepgram_error && <p className="error">{usage.deepgram_error}</p>}
            {usage.prepared_ms != null && (
              <p className="muted">
                Auto-prepare this month: {thisMonth ? (usage.prepared_count ?? 0) : 0} episodes, {Math.round((thisMonth ? (usage.prepared_ms ?? 0) : 0) / 60_000)} minutes of audio
                {config?.auto_prepare_hours != null ? ` of ${config.auto_prepare_hours} hours` : ""}.
              </p>
            )}
            <WarnLevel
              value={Number(usage.warn_below_usd)}
              onSave={async (v) => {
                const { error: e } = await supabase.from("usage_watch").update({ warn_below_usd: v }).eq("id", 1);
                if (e) setError(e.message);
                else setTick((t) => t + 1);
              }}
            />
            <button
              className="text"
              onClick={() =>
                void callFunction<{ usage: Usage }>("owner", { action: "check_credit" })
                  .then((r) => setUsage(r.usage))
                  .catch((e: Error) => setError(e.message))
              }
            >
              Check now
            </button>
          </>
        ) : (
          <p className="muted">Run 014_owner_console.sql to turn this on.</p>
        )}
      </section>

      <section className="owner-card">
        <h2>
          People and devices · {overview?.devices_90_days ?? "–"} of {overview?.device_cap ?? 20} devices
        </h2>
        <p className="muted">Devices seen in the last 90 days, against Google's limit for your developer account.</p>
        <table className="owner-table">
          <thead>
            <tr>
              <th>Account</th>
              <th>Podcasts</th>
              <th>Problems (30 days)</th>
              <th>Devices</th>
              <th>Manage</th>
            </tr>
          </thead>
          <tbody>
            {(overview?.people ?? []).map((p) => (
              <tr key={p.user_id}>
                <td>
                  {p.email}
                  {p.owner ? " (owner)" : ""}
                  <div className="muted">Last sign-in {when(p.last_sign_in_at)}</div>
                </td>
                <td>{p.podcasts}</td>
                <td>{p.crashes_30_days || ""}</td>
                <td>
                  {p.devices.length === 0 && <span className="muted">none reported</span>}
                  {p.devices.map((d) => (
                    <div key={d.device_id}>
                      {d.device} · {d.app_version} {d.build_type === "release" ? "" : `(${d.build_type})`} · Android {d.android}
                      <div className="muted">Last sync {when(d.last_sync_at)}</div>
                    </div>
                  ))}
                </td>
                <td>
                  <PersonActions person={p} onDone={() => setTick((t) => t + 1)} />
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>

      <CreateFriend onDone={() => setTick((t) => t + 1)} />

      <section className="owner-card">
        <h2>Switches</h2>
        {config ? (
          <>
            {SWITCHES.filter((s) => s.key in config).map((s) => (
              <label key={s.key} className="owner-row">
                <input type="checkbox" checked={Boolean(config[s.key])} onChange={(e) => void saveConfig({ [s.key]: e.target.checked })} />
                {s.label}
              </label>
            ))}
            {TEXTS.filter((t) => t.key in config).map((t) => (
              <label key={t.key} className="owner-field">
                <span>{t.label}</span>
                <input
                  value={String(draft[t.key] ?? config[t.key] ?? "")}
                  onChange={(e) => setDraft((d) => ({ ...d, [t.key]: e.target.value }))}
                />
                <small className="muted">{t.hint}</small>
              </label>
            ))}
            <button
              className="text"
              disabled={Object.keys(draft).length === 0}
              onClick={() => {
                const patch: Record<string, string | null> = {};
                for (const [k, v] of Object.entries(draft)) patch[k] = k === "paused_message" ? String(v) : String(v).trim() || null;
                if ("auto_prepare_hours" in patch) (patch as Record<string, unknown>).auto_prepare_hours = Math.max(0, Number(patch.auto_prepare_hours) || 0);
                void saveConfig(patch as Partial<Config>);
              }}
            >
              Save
            </button>
          </>
        ) : (
          <p className="muted">Loading…</p>
        )}
      </section>

      <AutoPrepareShows />

      <section className="owner-card">
        <h2>Problem reports (latest 50)</h2>
        {crashes.length === 0 && <p className="muted">None.</p>}
        {crashes.map((c) => (
          <details key={c.id} className="owner-crash">
            <summary>
              {when(c.created_at)} · {c.kind} · {emailOf.get(c.user_id) ?? "someone"} · {c.app_version} · {c.summary || c.note.slice(0, 80)}
            </summary>
            <p className="muted">
              {c.device} · Android {c.android}
            </p>
            {c.note && <p>{c.note}</p>}
            <pre>{c.details}</pre>
          </details>
        ))}
      </section>
    </div>
  );
}

/**
 * Phase 21: which of your shows are auto-prepared (podcasts.auto_prepare, 016). Off unless ticked here.
 * Own-transcript feature (017): a ticked show can also ignore the feed's transcript (podcasts.own_transcript),
 * so its new episodes get a Deepgram transcript that keeps the ads in (Behind the Bastards' feed one doesn't).
 */
type PrepShow = { feed_url: string; title: string; auto_prepare: boolean; own_transcript?: boolean };

function AutoPrepareShows() {
  const [shows, setShows] = useState<PrepShow[] | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [ownMissing, setOwnMissing] = useState(false);

  useEffect(() => {
    const load = (cols: string) => supabase.from("podcasts").select(cols).eq("subscribed", true).order("title");
    void (async () => {
      let { data, error } = await load("feed_url,title,auto_prepare,own_transcript");
      if (error && error.message.includes("own_transcript")) {
        setOwnMissing(true); // 017 not run yet
        ({ data, error } = await load("feed_url,title,auto_prepare"));
      }
      if (error) setErr(error.message.includes("auto_prepare") ? "Run 016_auto_prepare_shows.sql first." : error.message);
      else setShows((data ?? []) as unknown as PrepShow[]);
    })();
  }, []);

  const set = async (feedUrl: string, patch: Partial<Pick<PrepShow, "auto_prepare" | "own_transcript">>) => {
    setBusy(feedUrl);
    const { error } = await supabase.from("podcasts").update(patch).eq("feed_url", feedUrl);
    setBusy(null);
    if (error) setErr(error.message);
    else setShows((s) => s?.map((x) => (x.feed_url === feedUrl ? { ...x, ...patch } : x)) ?? null);
  };

  const on = shows?.filter((s) => s.auto_prepare).length ?? 0;
  return (
    <section className="owner-card">
      <h2>Auto-prepared shows</h2>
      <p className="muted">
        New episodes of the ticked shows get a transcript, ads and chapters when they arrive, within the monthly budget above. Every
        show is off until you tick it. A show whose own transcript leaves out the ads can use Deepgram instead (about 40 cents an hour).
      </p>
      {ownMissing && <p className="muted">Run 017_own_transcripts.sql to choose shows that ignore the feed's transcript.</p>}
      {err && <p className="error">{err}</p>}
      {!shows && !err && <p className="muted">Loading…</p>}
      {shows && (
        <details>
          <summary>
            {on === 0
              ? "None on"
              : shows
                  .filter((s) => s.auto_prepare)
                  .map((s) => `${s.title || s.feed_url}${s.own_transcript ? " (own transcript)" : ""}`)
                  .join(", ")}{" "}
            ({on} of {shows.length}) · choose
          </summary>
          {shows.map((s) => (
            <div key={s.feed_url}>
              <label className="owner-row">
                <input type="checkbox" checked={s.auto_prepare} disabled={busy === s.feed_url} onChange={(e) => void set(s.feed_url, { auto_prepare: e.target.checked })} />
                {s.title || s.feed_url}
              </label>
              {s.auto_prepare && !ownMissing && (
                <label className="owner-row owner-sub">
                  <input
                    type="checkbox"
                    checked={!!s.own_transcript}
                    disabled={busy === s.feed_url}
                    onChange={(e) => void set(s.feed_url, { own_transcript: e.target.checked })}
                  />
                  Ignore the feed's transcript (make our own with Deepgram)
                </label>
              )}
            </div>
          ))}
        </details>
      )}
    </section>
  );
}

function WarnLevel({ value, onSave }: { value: number; onSave: (v: number) => void }) {
  const [v, setV] = useState(String(value));
  return (
    <label className="owner-row">
      Warn me below $
      <input className="owner-num" value={v} inputMode="decimal" onChange={(e) => setV(e.target.value)} />
      <button className="text" disabled={!Number.isFinite(Number(v)) || Number(v) === value} onClick={() => onSave(Number(v))}>
        Save
      </button>
    </label>
  );
}

function CreateFriend({ onDone }: { onDone: () => void }) {
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<string | null>(null);
  return (
    <section className="owner-card">
      <h2>Create a friend's account</h2>
      <p className="muted">Sign-ups stay closed. The account works at once; you send them the email and password.</p>
      <div className="owner-row">
        <input placeholder="Email" value={email} onChange={(e) => setEmail(e.target.value)} />
        <input placeholder="Password (8 or more characters)" value={password} onChange={(e) => setPassword(e.target.value)} />
        <button
          className="text"
          disabled={busy || !email || password.length < 8}
          onClick={() => {
            setBusy(true);
            setResult(null);
            callFunction<{ email: string }>("owner", { action: "create_friend", email, password })
              .then((r) => {
                setResult(`Created ${r.email}.`);
                setEmail("");
                setPassword("");
                onDone();
              })
              .catch((e: Error) => setResult(e.message))
              .finally(() => setBusy(false));
          }}
        >
          {busy ? "Creating…" : "Create"}
        </button>
      </div>
      {result && <p>{result}</p>}
    </section>
  );
}

/** A temporary password that's easy to read out or type: no 0/O, 1/l/I. */
export function tempPassword(length = 14): string {
  const chars = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const bytes = new Uint32Array(length);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (b) => chars[b % chars.length]).join("");
}

/**
 * Row 30: per person, "Reset password" (a temporary one you type or generate, then send yourself: there
 * are no reset emails) and "Delete account" (typed DELETE, through the delete-account function). Owner
 * accounts can't be deleted here.
 */
function PersonActions({ person, onDone }: { person: Person; onDone: () => void }) {
  const [mode, setMode] = useState<"none" | "reset" | "delete">("none");
  const [password, setPassword] = useState("");
  const [typed, setTyped] = useState("");
  const [summary, setSummary] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<string | null>(null);
  const close = () => {
    setMode("none");
    setPassword("");
    setTyped("");
    setSummary(null);
  };
  if (mode === "reset") {
    return (
      <div className="owner-manage">
        <div className="owner-row">
          <input placeholder="New password (8+)" value={password} autoComplete="off" onChange={(e) => setPassword(e.target.value)} />
          <button className="text" onClick={() => setPassword(tempPassword())}>
            Generate
          </button>
        </div>
        <div className="owner-row">
          <button
            className="text"
            disabled={busy || password.length < 8}
            onClick={() => {
              setBusy(true);
              callFunction<{ email: string }>("owner", { action: "reset_password", user_id: person.user_id, password })
                .then(() => {
                  void navigator.clipboard?.writeText(password).catch(() => undefined);
                  setResult(`Set. Send ${person.email} the new password yourself (copied): ${password}`);
                  close();
                })
                .catch((e: Error) => setResult(e.message))
                .finally(() => setBusy(false));
            }}
          >
            {busy ? "Setting…" : "Set password"}
          </button>
          <button className="text" onClick={close}>
            Cancel
          </button>
        </div>
        {result && <p className="small">{result}</p>}
      </div>
    );
  }
  if (mode === "delete") {
    return (
      <div className="owner-manage">
        <p className="error small">
          Deletes {person.email} and everything in the account{summary ? ` (${summary})` : ""}. This can't be undone.
        </p>
        <div className="owner-row">
          <input placeholder="Type DELETE" value={typed} autoComplete="off" onChange={(e) => setTyped(e.target.value)} />
          <button
            className="text danger"
            disabled={busy || typed !== "DELETE"}
            onClick={() => {
              setBusy(true);
              deleteAccount(typed, person.user_id)
                .then((r) => {
                  setResult(`Deleted ${r.email}.${r.left.length ? ` Left over: ${r.left.join(", ")}` : ""}`);
                  close();
                  onDone();
                })
                .catch((e: Error) => setResult(e.message))
                .finally(() => setBusy(false));
            }}
          >
            {busy ? "Deleting…" : "Delete"}
          </button>
          <button className="text" onClick={close}>
            Cancel
          </button>
        </div>
        {result && <p className="small">{result}</p>}
      </div>
    );
  }
  return (
    <div className="owner-manage">
      <button
        className="text"
        onClick={() => {
          setResult(null);
          setMode("reset");
        }}
      >
        Reset password
      </button>
      {!person.owner && (
        <button
          className="text"
          onClick={() => {
            setResult(null);
            setMode("delete");
            previewDelete(person.user_id)
              .then((p) => setSummary(describeCounts(p.counts)))
              .catch((e: Error) => setSummary(e.message));
          }}
        >
          Delete account
        </button>
      )}
      {result && <p className="small">{result}</p>}
    </div>
  );
}
