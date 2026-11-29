// Row 33b: Friends and alerts on the web. Sent to you, Sent, Topic alerts, People you follow and the Send to a
// friend settings, each collapsed under its header until opened. Plus the Send dialog and the ?share= link card.
import { useEffect, useState, type ReactNode } from "react";
import * as player from "../player";
import * as store from "../store";
import * as social from "../social";
import type { EpisodeRow } from "../types";
import { formatClock } from "../util";
import { Art, type Nav } from "./common";
import { Glyph } from "./Icons";

type Take = "play" | "next" | "last";

const errText = (e: unknown) => (e instanceof Error ? e.message : String(e));

/** Plays or queues an episode that may be from a show you don't follow (it's kept as a hidden podcast). */
function take(row: EpisodeRow, podcastTitle: string, image: string | null, startMs: number, how: Take) {
  const feed = social.feedStub(podcastTitle, image);
  const known = store.episode(row.id);
  if (how === "next") store.queueNext(row, feed);
  else if (how === "last") store.queueLast(row, feed);
  else {
    store.queueFirst(row, feed);
    player.playAt(store.episode(row.id) ?? row, startMs);
    return;
  }
  // Queued: start at the moment, unless you've already started it yourself.
  if (startMs > 0 && (!known || (known.position_ms === 0 && !known.played))) store.savePosition(row.id, startMs);
}

function moment(s: { start_ms: number; end_ms: number | null }): string {
  if (s.end_ms != null) return `${formatClock(s.start_ms)} to ${formatClock(s.end_ms)}`;
  return s.start_ms > 0 ? `from ${formatClock(s.start_ms)}` : "whole episode";
}

function Section({ title, summary, children }: { title: string; summary: string; children: ReactNode }) {
  return (
    <details className="fy-section">
      <summary>
        <span className="grow">{title}</span>
        <span className="muted small">{summary}</span>
      </summary>
      <div className="fy-body">{children}</div>
    </details>
  );
}

function ShareItem({ sh, incoming, onError }: { sh: social.ShareRow; incoming: boolean; onError: (m: string) => void }) {
  const soc = social.useSocial();
  const row = social.episodeRowOf(sh, sh.episode_title);
  const who = incoming ? `From ${sh.sender_name || "a friend"}` : sh.recipient_id ? `To ${soc.friends.find((f) => f.user_id === sh.recipient_id)?.display_name ?? "a friend"}` : "Link";
  const go = (how: Take) => {
    take(row, sh.podcast_title, sh.image_url, sh.start_ms, how);
    if (incoming && !sh.opened_at) void social.markShare(sh.id, true, null).catch((e) => onError(errText(e)));
  };
  return (
    <div className="fy-item">
      <Art url={sh.image_url} size={40} />
      <div className="grow">
        <div className={incoming && !sh.opened_at ? "strong" : ""}>{sh.episode_title}</div>
        <div className="muted small">
          {!incoming && sh.finished_at && <span title="They finished it">✓ Listened · </span>}
          {who} · {sh.podcast_title} · {moment(sh)}
        </div>
        {sh.note && <div className="small">“{sh.note}”</div>}
        <div className="actions">
          <button onClick={() => go("play")}>{sh.start_ms > 0 ? `Play at ${formatClock(sh.start_ms)}` : "Play"}</button>
          <button onClick={() => go("next")}>Play next</button>
          <button onClick={() => go("last")}>Play last</button>
          {!incoming && !sh.recipient_id && <button onClick={() => void navigator.clipboard.writeText(social.shareLink(sh.id))}>Copy link</button>}
          <button onClick={() => void social.markShare(sh.id, null, true).catch((e) => onError(errText(e)))}>Hide</button>
        </div>
      </div>
    </div>
  );
}

function TopicAlerts({ onError }: { onError: (m: string) => void }) {
  const soc = social.useSocial();
  const s = store.useStore();
  const [q, setQ] = useState("");
  const unseen = soc.hits.filter((h) => !h.seen).map((h) => h.id);
  return (
    <>
      <p className="muted small">Saved transcript searches. When one of your new transcripts mentions one, your phone gets a notification that plays from that moment. Words and "quoted phrases", as in Search transcripts.</p>
      <form
        className="fy-add"
        onSubmit={(ev) => {
          ev.preventDefault();
          if (q.trim().length < 2) return;
          void social.addAlert(q).then(() => setQ(""), (e) => onError(errText(e)));
        }}
      >
        <input value={q} maxLength={80} placeholder="Topic, e.g. octopus or &quot;Sam Altman&quot;" onChange={(ev) => setQ(ev.target.value)} />
        <button type="submit" disabled={q.trim().length < 2}>
          Save
        </button>
      </form>
      {soc.alerts.map((a) => (
        <div key={a.id} className="fy-row">
          <span className="grow">{a.query}</span>
          <label className="small">
            <input type="checkbox" checked={a.push} onChange={(ev) => void social.setAlertPush(a, ev.target.checked).catch((e) => onError(errText(e)))} /> Push
          </label>
          <button className="icon" title={`Delete ${a.query}`} onClick={() => void social.deleteAlert(a).catch((e) => onError(errText(e)))}>
            <Glyph name="close" text="✕" />
          </button>
        </div>
      ))}
      {soc.hits.length > 0 && (
        <>
          <div className="fy-row">
            <strong className="grow">Matches</strong>
            {unseen.length > 0 && (
              <button className="text" onClick={() => void social.markHitsSeen(unseen).catch((e) => onError(errText(e)))}>
                Mark all seen
              </button>
            )}
          </div>
          {soc.hits.map((h) => {
            const e = s.episodes.get(h.episode_id);
            return (
              <div key={h.id} className="fy-row">
                <button
                  className="text grow fy-hit"
                  title={`Play from ${formatClock(h.start_ms)}`}
                  onClick={() => {
                    if (!e) return onError("That episode isn't in your library on the web player yet");
                    player.playAt(e, h.start_ms);
                    if (!h.seen) void social.markHitsSeen([h.id]).catch(() => {});
                  }}
                >
                  <span className={h.seen ? "" : "strong"}>
                    {h.query} · {formatClock(h.start_ms)}
                  </span>
                  <span className="small">{e ? `${e.title} · ${s.podcasts.get(e.feed_url)?.title ?? ""}` : "Episode not in your library"}</span>
                  <span className="small muted">{h.snippet}</span>
                </button>
                <button className="icon" title="Remove" onClick={() => void social.deleteHit(h).catch((err) => onError(errText(err)))}>
                  <Glyph name="close" text="✕" />
                </button>
              </div>
            );
          })}
        </>
      )}
    </>
  );
}

function People({ onError }: { onError: (m: string) => void }) {
  const soc = social.useSocial();
  const [name, setName] = useState("");
  return (
    <>
      <p className="muted small">Hosts and guests. Their new episodes on shows you don't follow show up here (checked every few hours, last 14 days).</p>
      <form
        className="fy-add"
        onSubmit={(ev) => {
          ev.preventDefault();
          if (name.trim().length < 3) return;
          void social.follow(name).then(() => setName(""), (e) => onError(errText(e)));
        }}
      >
        <input value={name} maxLength={60} placeholder="Name, e.g. Ezra Klein" onChange={(ev) => setName(ev.target.value)} />
        <button type="submit" disabled={name.trim().length < 3}>
          Follow
        </button>
      </form>
      {soc.people.map((p) => (
        <div key={p.name_key} className="fy-row">
          <span className="grow">{p.name}</span>
          <label className="small">
            <input type="checkbox" checked={p.push} onChange={(ev) => void social.follow(p.name, ev.target.checked).catch((e) => onError(errText(e)))} /> Push
          </label>
          <button className="icon" title={`Unfollow ${p.name}`} onClick={() => void social.unfollow(p).catch((e) => onError(errText(e)))}>
            <Glyph name="close" text="✕" />
          </button>
        </div>
      ))}
      {soc.personEpisodes.map((pe) => {
        const row = social.episodeRowOf(pe, pe.title);
        const go = (how: Take) => {
          take(row, pe.podcast_title, pe.image_url, 0, how);
          void social.dismissPersonEpisode(pe).catch(() => {});
        };
        return (
          <div key={pe.episode_id} className="fy-item">
            <Art url={pe.image_url} size={40} />
            <div className="grow">
              <div>{pe.title}</div>
              <div className="muted small">
                {pe.person} · {pe.podcast_title}
              </div>
              <div className="actions">
                <button onClick={() => go("play")}>Play</button>
                <button onClick={() => go("next")}>Play next</button>
                <button onClick={() => go("last")}>Play last</button>
                <button onClick={() => void social.dismissPersonEpisode(pe).catch((e) => onError(errText(e)))}>Dismiss</button>
              </div>
            </div>
          </div>
        );
      })}
    </>
  );
}

function ProfileForm({ onError }: { onError: (m: string) => void }) {
  const soc = social.useSocial();
  const [name, setName] = useState(soc.profile?.display_name ?? "");
  const [on, setOn] = useState(soc.profile?.sends_on ?? false);
  useEffect(() => {
    setName(soc.profile?.display_name ?? "");
    setOn(soc.profile?.sends_on ?? false);
  }, [soc.profile?.display_name, soc.profile?.sends_on]);
  return (
    <>
      <p className="muted small">Off until you turn it on. When on, friends who also turned it on can send you episodes and moments, and you can send to them. They see the name below. Nothing else about your library is shared.</p>
      <div className="fy-add">
        <input value={name} maxLength={40} placeholder="Your name for friends" onChange={(ev) => setName(ev.target.value)} />
        <label className="small">
          <input type="checkbox" checked={on} onChange={(ev) => setOn(ev.target.checked)} /> Let friends send to me
        </label>
        <button disabled={on && !name.trim()} onClick={() => void social.saveProfile(name, on).catch((e) => onError(errText(e)))}>
          Save
        </button>
      </div>
      {/* Row 39 (I7) */}
      <label className="small">
        <input
          type="checkbox"
          checked={soc.profile?.tell_finished === true}
          onChange={(ev) => void social.saveTellFinished(ev.target.checked).catch((e) => onError(errText(e)))}
        />{" "}
        Let senders see when I finish: a quiet tick in their Sent list once you finish an episode they sent. No message, no time. Off takes the ticks back.
      </label>
    </>
  );
}

/** An opened ?share= link. */
function LinkCard({ sh, onClose }: { sh: social.ShareRow; onClose: () => void }) {
  const row = social.episodeRowOf(sh, sh.episode_title);
  return (
    <div className="notice fy-link">
      <Art url={sh.image_url} size={48} />
      <div className="grow">
        <div className="small muted">Earshot link{sh.sender_name ? ` from ${sh.sender_name}` : ""}</div>
        <div className="strong">{sh.episode_title}</div>
        <div className="small">
          {sh.podcast_title} · {moment(sh)}
        </div>
        {sh.note && <div className="small">“{sh.note}”</div>}
        <div className="actions">
          <button className="primary" onClick={() => { take(row, sh.podcast_title, sh.image_url, sh.start_ms, "play"); onClose(); }}>
            Play
          </button>
          <button onClick={() => { take(row, sh.podcast_title, sh.image_url, sh.start_ms, "next"); onClose(); }}>Play next</button>
          <button onClick={onClose}>Close</button>
        </div>
      </div>
    </div>
  );
}

export function ForYouPage({ nav, shareId }: { nav: Nav; shareId?: string }) {
  const soc = social.useSocial();
  const [message, setMessage] = useState<string | null>(null);
  const [link, setLink] = useState<social.ShareRow | null>(null);
  useEffect(() => {
    void social.loadSocial(true);
  }, []);
  useEffect(() => {
    if (!shareId) return;
    void social.openShare(shareId).then(
      (r) => (r ? setLink(r) : setMessage("That link isn't there, or isn't for you.")),
      (e) => setMessage(errText(e)),
    );
  }, [shareId]);
  const unopened = soc.received.filter((r) => !r.opened_at).length;
  const unseen = soc.hits.filter((h) => !h.seen).length;
  return (
    <>
      <header className="bar">
        <button className="icon" title="Back" onClick={nav.back}>
          <Glyph name="arrowLeft" text="←" />
        </button>
        <h1 className="grow ellipsis">Friends and alerts</h1>
        <button className="text" onClick={() => void social.loadSocial(true)}>
          Refresh
        </button>
      </header>
      {(message || soc.error) && (
        <div className="subbar small">
          <span className="error">{message ?? soc.error}</span>
          <span className="spacer" />
          <button className="text" onClick={() => setMessage(null)}>
            OK
          </button>
        </div>
      )}
      {link && <LinkCard sh={link} onClose={() => setLink(null)} />}
      <section className="fy">
        <Section title="Sent to you" summary={unopened ? `${unopened} new` : `${soc.received.length}`}>
          {!soc.received.length && <p className="muted small">When a friend sends you an episode or a moment, it shows up here (and on your phone as a notification).</p>}
          {soc.received.map((sh) => (
            <ShareItem key={sh.id} sh={sh} incoming onError={setMessage} />
          ))}
        </Section>
        <Section title="Sent" summary={`${soc.sent.length}`}>
          {!soc.sent.length && <p className="muted small">Send an episode from its sheet (Send to a friend), or a moment from the player.</p>}
          {soc.sent.map((sh) => (
            <ShareItem key={sh.id} sh={sh} incoming={false} onError={setMessage} />
          ))}
        </Section>
        <Section title="Topic alerts" summary={unseen ? `${unseen} new` : `${soc.alerts.length} saved`}>
          <TopicAlerts onError={setMessage} />
        </Section>
        <Section title="People you follow" summary={soc.personEpisodes.length ? `${soc.personEpisodes.length} new` : `${soc.people.length}`}>
          <People onError={setMessage} />
        </Section>
        <Section title="Send to a friend settings" summary={soc.profile?.sends_on ? "on" : "off"}>
          <ProfileForm onError={setMessage} />
        </Section>
      </section>
    </>
  );
}

/**
 * Send an episode (or a moment, from [startMs] to [endMs]) to a friend, or make a link that opens only for
 * signed-in Earshot accounts.
 */
export function SendDialog({ e, podcastTitle, imageUrl, startMs, endMs, onClose }: { e: EpisodeRow; podcastTitle: string; imageUrl: string | null; startMs: number; endMs: number | null; onClose: () => void }) {
  const soc = social.useSocial();
  const [to, setTo] = useState<string | "link" | null>(null);
  const [atMoment, setAtMoment] = useState(startMs > 0);
  const [note, setNote] = useState("");
  const [myName, setMyName] = useState("");
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState<string | null>(null);
  const [made, setMade] = useState<string | null>(null);
  useEffect(() => {
    void social.loadSocial();
  }, []);
  const on = soc.profile?.sends_on === true;
  const send = async () => {
    setBusy(true);
    setMsg(null);
    try {
      const row = await social.sendEpisode(e, podcastTitle, imageUrl, to === "link" ? null : to, atMoment ? startMs : 0, atMoment ? endMs : null, note);
      if (to === "link") {
        const url = social.shareLink(row.id);
        setMade(url);
        await navigator.clipboard.writeText(url).catch(() => {});
      } else onClose();
    } catch (err) {
      setMsg(errText(err));
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className="scrim" onClick={onClose}>
      <div className="sheet" role="dialog" aria-label="Send to a friend" onClick={(ev) => ev.stopPropagation()}>
        <div className="sheet-title">Send to a friend</div>
        <div className="meta">
          {e.title}
          {podcastTitle ? ` · ${podcastTitle}` : ""}
        </div>
        <div className="fy-body">
          {made ? (
            <>
              <p className="small">Link copied. It opens only for signed-in Earshot accounts:</p>
              <input readOnly value={made} onFocus={(ev) => ev.target.select()} />
            </>
          ) : (
            <>
              {!on && (
                <div className="fy-add">
                  <span className="small muted">To send to friends, turn on Send to a friend with the name they'll see:</span>
                  <input value={myName} maxLength={40} placeholder="Your name" onChange={(ev) => setMyName(ev.target.value)} />
                  <button disabled={!myName.trim()} onClick={() => void social.saveProfile(myName, true).catch((err) => setMsg(errText(err)))}>
                    Turn on
                  </button>
                </div>
              )}
              {on && !soc.friends.length && <p className="small muted">No friends have turned on Send to a friend yet. You can still make a link.</p>}
              {on &&
                soc.friends.map((f) => (
                  <label key={f.user_id} className="fy-row">
                    <input type="radio" name="to" checked={to === f.user_id} onChange={() => setTo(f.user_id)} /> {f.display_name}
                  </label>
                ))}
              <label className="fy-row">
                <input type="radio" name="to" checked={to === "link"} onChange={() => setTo("link")} /> A link instead (opens only for Earshot accounts)
              </label>
              {startMs > 0 && (
                <label className="fy-row">
                  <input type="checkbox" checked={atMoment} onChange={(ev) => setAtMoment(ev.target.checked)} />{" "}
                  {endMs != null ? `This moment (${formatClock(startMs)} to ${formatClock(endMs)})` : `Start at ${formatClock(startMs)}`}
                </label>
              )}
              <textarea value={note} maxLength={500} rows={2} placeholder="Note (optional)" onChange={(ev) => setNote(ev.target.value)} />
            </>
          )}
          {msg && <p className="error small">{msg}</p>}
        </div>
        <div className="actions">
          {!made && (
            <button className="primary" disabled={busy || !to} onClick={() => void send()}>
              {to === "link" ? "Make link" : "Send"}
            </button>
          )}
          <button onClick={onClose}>{made ? "Done" : "Cancel"}</button>
        </div>
      </div>
    </div>
  );
}

/** "Send moment" in the player: the playing episode from 15 s before now. */
export function SendMomentButton({ className }: { className?: string }) {
  const p = player.usePlayer();
  const s = store.useStore();
  const [at, setAt] = useState<number | null>(null);
  const e = p.episode;
  if (!e) return null;
  const pod = s.podcasts.get(e.feed_url);
  return (
    <>
      <button className={className ?? "chip"} title="Send this moment to a friend, or make a link" onClick={() => setAt(Math.max(0, player.snapshot().positionMs - 15_000))}>
        <Glyph name="send" text="➦" />
        <span>Send moment</span>
      </button>
      {at != null && <SendDialog e={e} podcastTitle={pod?.title ?? ""} imageUrl={pod?.image_url ?? null} startMs={at} endMs={null} onClose={() => setAt(null)} />}
    </>
  );
}

/** One compact row at the top of New Episodes: new sends, topic matches and followed people's episodes. */
export function ForYouRow({ nav }: { nav: Nav }) {
  const soc = social.useSocial();
  useEffect(() => {
    void social.loadSocial();
  }, []);
  const n = social.newCount(soc);
  return (
    <button className="fy-entry" onClick={() => nav.open({ name: "forYou" })}>
      <Glyph name="friends" text="👥" />
      <span className="grow">Friends and alerts</span>
      <span className={n ? "accent small" : "muted small"}>{n ? `${n} new` : "Sent to you, topics, people"}</span>
    </button>
  );
}
