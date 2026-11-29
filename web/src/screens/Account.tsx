// Row 30: the web player's Account page. Change my password (I3), export subscriptions and listening
// history (H13), what Earshot stores about you (I1), and delete my account (I2).
import { useEffect, useState } from "react";
import { supabase } from "../supabase";
import type { Nav } from "./common";
import { changePassword, deleteAccount, describeCounts, exportListens, exportOpml, passwordProblem, previewDelete, signOutAfterDelete } from "../account";

export function AccountPage({ nav }: { nav: Nav }) {
  const [email, setEmail] = useState("");
  useEffect(() => {
    void supabase.auth.getUser().then(({ data }) => setEmail(data.user?.email ?? ""));
  }, []);
  return (
    <div className="page owner account">
      <header className="bar">
        <button className="icon" title="Back" onClick={nav.back}>
          ←
        </button>
        <div className="grow">
          <h1>Account</h1>
          {email && <div className="meta">Signed in as {email}</div>}
        </div>
      </header>
      <ChangePassword />
      <Exports />
      <section className="owner-card">
        <h2>Privacy</h2>
        <p className="muted">What your account holds, which outside services see what, and who can read it.</p>
        <button className="text" onClick={() => nav.open({ name: "privacy" })}>
          What Earshot stores about you
        </button>
      </section>
      <DeleteAccount />
    </div>
  );
}

function ChangePassword() {
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const [again, setAgain] = useState("");
  const [show, setShow] = useState(false);
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const problem = passwordProblem(current, next, again);
  const type = show ? "text" : "password";
  return (
    <section className="owner-card">
      <h2>Change password</h2>
      <form
        className="owner-field"
        onSubmit={(ev) => {
          ev.preventDefault();
          if (problem) return setMsg({ ok: false, text: problem });
          setBusy(true);
          setMsg(null);
          changePassword(current, next)
            .then(() => {
              setMsg({ ok: true, text: "Password changed. Use the new one next time you sign in, here and on the phone." });
              setCurrent("");
              setNext("");
              setAgain("");
            })
            .catch((e: Error) => setMsg({ ok: false, text: e.message }))
            .finally(() => setBusy(false));
        }}
      >
        <input type={type} placeholder="Current password" autoComplete="current-password" value={current} onChange={(e) => setCurrent(e.target.value)} />
        <input type={type} placeholder="New password (8 or more characters)" autoComplete="new-password" value={next} onChange={(e) => setNext(e.target.value)} />
        <input type={type} placeholder="New password again" autoComplete="new-password" value={again} onChange={(e) => setAgain(e.target.value)} />
        <div className="owner-row">
          <button className="text" type="submit" disabled={busy || !current || !next || !again}>
            {busy ? "Changing…" : "Change password"}
          </button>
          <button className="text" type="button" onClick={() => setShow(!show)}>
            {show ? "Hide" : "Show"}
          </button>
        </div>
      </form>
      <p className="muted small">Forgot it? Ask Serena: she can set a temporary one for you.</p>
      {msg && <p className={msg.ok ? "" : "error"}>{msg.text}</p>}
    </section>
  );
}

function Exports() {
  const [msg, setMsg] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  return (
    <section className="owner-card">
      <h2>Export</h2>
      <p className="muted">Plain files you can take to any other app.</p>
      <div className="owner-row">
        <button className="text" onClick={() => setMsg(`Saved ${exportOpml()} subscriptions (OPML).`)}>
          Subscriptions (OPML)
        </button>
        <button
          className="text"
          disabled={busy}
          onClick={() => {
            setBusy(true);
            exportListens()
              .then((n) => setMsg(`Saved ${n} listening stretches (CSV).`))
              .catch((e: Error) => setMsg(`Couldn't export: ${e.message}`))
              .finally(() => setBusy(false));
          }}
        >
          {busy ? "Exporting…" : "Listening history (CSV)"}
        </button>
      </div>
      {msg && <p className="small">{msg}</p>}
    </section>
  );
}

function DeleteAccount() {
  const [open, setOpen] = useState(false);
  const [summary, setSummary] = useState<string | null>(null);
  const [typed, setTyped] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  return (
    <section className="owner-card">
      <h2>Delete my account</h2>
      {!open ? (
        <>
          <p className="muted">Removes your account and everything in it from the Earshot server. It can't be undone.</p>
          <button
            className="text"
            onClick={() => {
              setOpen(true);
              setError(null);
              previewDelete()
                .then((p) => setSummary(describeCounts(p.counts)))
                .catch((e: Error) => setError(e.message));
            }}
          >
            Delete my account…
          </button>
        </>
      ) : (
        <>
          <p className="error">
            This deletes your account and everything in it{summary ? ` (${summary})` : ""}: subscriptions, positions, listening history, bookmarks,
            playlists, transcripts and settings. Weekly backups keep a copy for up to 90 days. Your phone keeps its own copy until you clear it there.
          </p>
          <p className="muted small">Export first if you want to keep your subscriptions or history.</p>
          <div className="owner-row">
            <input placeholder="Type DELETE" value={typed} autoComplete="off" onChange={(e) => setTyped(e.target.value)} />
            <button
              className="text danger"
              disabled={busy || typed !== "DELETE"}
              onClick={() => {
                setBusy(true);
                setError(null);
                deleteAccount(typed)
                  .then(() => signOutAfterDelete())
                  .catch((e: Error) => {
                    setError(e.message);
                    setBusy(false);
                  });
              }}
            >
              {busy ? "Deleting…" : "Delete everything"}
            </button>
            <button
              className="text"
              onClick={() => {
                setOpen(false);
                setTyped("");
              }}
            >
              Cancel
            </button>
          </div>
        </>
      )}
      {error && <p className="error">{error}</p>}
    </section>
  );
}
