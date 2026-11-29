// Row 31 (G3): the tab title shows what is playing. Pure, so it can be tested without a browser.

export const APP_TITLE = "Earshot";

/** "▶ Episode · Show" while playing; the plain app title otherwise. Never animated. */
export function tabTitle(playing: boolean, episodeTitle: string | null | undefined, showTitle?: string | null): string {
  const ep = (episodeTitle ?? "").replace(/\s+/g, " ").trim();
  if (!playing || !ep) return APP_TITLE;
  const show = (showTitle ?? "").replace(/\s+/g, " ").trim();
  return `▶ ${ep} · ${show || APP_TITLE}`;
}
