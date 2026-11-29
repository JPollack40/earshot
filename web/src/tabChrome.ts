import { useEffect } from "react";
import * as player from "./player";
import * as store from "./store";
import { startSingleTab } from "./singleTab";
import { APP_TITLE, tabTitle } from "./tabTitle";

// Row 31: the browser tab itself. G2: only one tab plays. G3: the title and icon show what is playing.

// ---- G2: one tab plays (started when this module loads, so the banner's hook sees it at once) ----
const tabs = startSingleTab(player.wantsToPlay, player.pause);
player.controlListeners.add((playing) => {
  if (!tabs) return;
  if (playing) tabs.announcePlaying(player.current()?.id ?? null);
  else tabs.announceStopped();
});
if (tabs && typeof window !== "undefined") {
  window.addEventListener("pagehide", () => {
    if (player.wantsToPlay()) tabs.announceStopped();
  });
}

// ---- G3: favicon ----
const BASE = import.meta.env.BASE_URL;
const ICON_IDLE = `${BASE}favicon.svg`;
const ICON_PLAYING = `${BASE}favicon-playing.svg`;
/** Artwork URL -> a favicon drawn from it (data: URL), or null when the host doesn't allow reading it. */
const artIcons = new Map<string, string | null>();

function iconLink(): HTMLLinkElement {
  let link = document.querySelector<HTMLLinkElement>('link[rel="icon"]');
  if (!link) {
    link = document.createElement("link");
    link.rel = "icon";
    document.head.appendChild(link);
  }
  return link;
}

function setIcon(href: string) {
  const link = iconLink();
  if (link.getAttribute("href") === href) return;
  link.type = href.startsWith("data:image/png") ? "image/png" : "image/svg+xml";
  link.href = href;
}

/** Draws the artwork with a small play mark in the corner; null when CORS doesn't allow reading it. */
function artIcon(url: string): Promise<string | null> {
  if (artIcons.has(url)) return Promise.resolve(artIcons.get(url) ?? null);
  return new Promise((resolve) => {
    const img = new Image();
    img.crossOrigin = "anonymous";
    const done = (v: string | null) => {
      artIcons.set(url, v);
      resolve(v);
    };
    img.onload = () => {
      try {
        const size = 64;
        const c = document.createElement("canvas");
        c.width = c.height = size;
        const g = c.getContext("2d")!;
        const r = 12;
        g.beginPath();
        g.roundRect(0, 0, size, size, r);
        g.clip();
        g.drawImage(img, 0, 0, size, size);
        // Play badge, bottom right.
        g.fillStyle = "#101114";
        g.beginPath();
        g.arc(46, 46, 17, 0, Math.PI * 2);
        g.fill();
        g.fillStyle = "#FFB74D";
        g.beginPath();
        g.moveTo(40, 36);
        g.lineTo(40, 56);
        g.lineTo(56, 46);
        g.closePath();
        g.fill();
        done(c.toDataURL("image/png")); // throws on a tainted canvas
      } catch {
        done(null);
      }
    };
    img.onerror = () => done(null);
    img.src = url;
  });
}

/** Keeps the tab title and icon in step with the player. Render once, inside the signed-in app. */
export function useTabChrome() {
  const p = player.usePlayer();
  const s = store.useStore();
  const e = p.episode;
  const podcast = e ? store.findPodcast(e.feed_url, s) : undefined;
  const playing = p.playing || (p.buffering && player.wantsToPlay());
  const title = tabTitle(playing, e?.title, podcast?.title);
  const art = e ? (e.image_url ?? podcast?.image_url ?? null) : null;

  useEffect(() => {
    document.title = title;
  }, [title]);

  useEffect(() => {
    if (!playing) {
      setIcon(ICON_IDLE);
      return;
    }
    setIcon(artIcons.get(art ?? "") ?? ICON_PLAYING);
    if (!art) return;
    let cancelled = false;
    void artIcon(art).then((icon) => {
      if (!cancelled && icon) setIcon(icon);
    });
    return () => {
      cancelled = true;
    };
  }, [playing, art]);

  useEffect(
    () => () => {
      document.title = APP_TITLE;
      setIcon(ICON_IDLE);
    },
    [],
  );
}
