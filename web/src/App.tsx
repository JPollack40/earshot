import { lazy, Suspense, useEffect, useState } from "react";
import type { Session } from "@supabase/supabase-js";
import { countsAsFinished, effectiveThreshold } from "./finish";
import { supabase } from "./supabase";
import * as store from "./store";
import * as player from "./player";
import { useAppearance } from "./appearance";
import { Library } from "./screens/Library";
import { NowPanel } from "./screens/NowPanel";
import { BottomTabs, Sidebar } from "./screens/Sidebar";
import { PodcastPage } from "./screens/PodcastPage";
import { AddPage } from "./screens/AddPage";
import { PlayerBar } from "./screens/PlayerBar";
import { SignIn } from "./screens/SignIn";
import { resolvePlayback } from "./util";
import { BookmarksPage, TranscriptPage, TranscriptSearchPage } from "./screens/Notes";
import { RecentlyPlayedPage } from "./screens/History";
import { navHolder, type Nav } from "./screens/common";
import { PlaylistPage } from "./screens/Playlists";
import { startListenLog } from "./listens";
import { BrowseCategoriesPage, BrowseListPage, BrowsePage, BrowseSettingsPage } from "./screens/Browse";
import { WhatsNew } from "./screens/WhatsNew";
import { ConfigBanner } from "./screens/ConfigBanner";
import { HandoffBanner } from "./screens/HandoffBanner";
import { OwnerPage } from "./screens/Owner";
import { AccountPage } from "./screens/Account";
import { PrivacyPage } from "./screens/Privacy";
import { startHandoff } from "./handoff";
import { actionFor, stepSpeed } from "./shortcuts";
import { ShortcutsSheet } from "./screens/ShortcutsSheet";
import { audioChanger } from "./screens/PlayerBar";
import { ForYouPage } from "./screens/ForYou";
import { shareIdIn } from "./social";
import { GlobalSearchPage } from "./screens/GlobalSearch";
import { OPEN_SHORTCUTS } from "./globalSearch";
import { formatHash, goBack, goHome, navigate, useLocation } from "./router";
import { useTabChrome } from "./tabChrome";
import { ElsewhereBanner } from "./screens/HandoffBanner";
import { ScreenErrorBoundary } from "./screens/ErrorBoundary";

// Phase 15: the Stats pages load only when opened (their charts and maths aren't needed at start).
const StatsPage = lazy(() => import("./screens/Stats").then((m) => ({ default: m.StatsPage })));
const StatsReviewPage = lazy(() => import("./screens/Stats").then((m) => ({ default: m.StatsReviewPage })));

// Row 31 (G1): screens have addresses; see router.ts.
export type { Route } from "./router";

export function App() {
  const [session, setSession] = useState<Session | null | undefined>(undefined);
  // Phase 7: the app opens on Podcasts (as on the phone), unless the address names another screen.
  const { route, tab } = useLocation();
  const look = useAppearance();
  // Row 33b: an Earshot link (?share=<id>) opens Friends and alerts once signed in. Read once, then
  // taken out of the address so a reload doesn't open it again.
  const [linkId] = useState<string | null>(() => {
    const id = shareIdIn(window.location.search);
    if (id) window.history.replaceState(window.history.state, "", window.location.pathname + window.location.hash);
    return id;
  });
  const s = store.useStore();
  const p = player.usePlayer();
  useTabChrome(); // row 31 (G3)

  useEffect(() => {
    void supabase.auth.getSession().then(({ data }) => setSession(data.session));
    const { data } = supabase.auth.onAuthStateChange((_event, sess) => setSession(sess));
    return () => data.subscription.unsubscribe();
  }, []);

  const userId = session?.user.id;
  useEffect(() => {
    if (userId && linkId) navigate({ name: "forYou", shareId: linkId });
  }, [userId, linkId]);
  useEffect(() => {
    if (!userId) return;
    store.startPolling();
    const stopLog = startListenLog();
    const stopHandoff = startHandoff(userId); // phase 20 (C5)
    return () => {
      store.stopPolling();
      stopLog();
      stopHandoff();
    };
  }, [userId]);

  // Wire the player to the store: positions, durations, and what happens when an episode ends.
  useEffect(() => {
    player.hooks.onPosition = (id, ms, soon) => store.savePosition(id, ms, soon);
    player.hooks.onNext = () => {
      const next = store.queue().find((e) => e.id !== player.current()?.id);
      if (next) player.load(next, true);
    };
    player.hooks.describe = (e) => {
      const pod = store.getState().podcasts.get(e.feed_url);
      return { show: pod?.title ?? "", artwork: pod?.image_url ?? null };
    };
    player.hooks.onDuration = (id, ms) => store.setDuration(id, ms);
    player.hooks.onEnded = (e, stop) => {
      store.setPlayed(e, true); // also takes it out of the queue
      const next = store.queue()[0];
      if (next) player.load(next, !stop);
    };
    // Row 35 (B4): leaving an episode with less than the "Counts as finished" time left marks it played.
    player.hooks.onLeave = (e, positionMs, durationMs) => {
      const st = store.getState();
      const cur = st.episodes.get(e.id) ?? e;
      if (cur.played) return;
      if (countsAsFinished(positionMs, durationMs, effectiveThreshold(st.defaults.finishThresholdMs ?? 0, null))) store.setPlayed(cur, true);
    };
  }, []);

  // Apply the playback settings for the loaded episode's podcast whenever they change.
  const loadedPodcast = p.episode ? s.podcasts.get(p.episode.feed_url) : undefined;
  const prefs = resolvePlayback(s.defaults, loadedPodcast);
  useEffect(() => {
    player.setPrefs(prefs);
  }, [prefs.speed, prefs.smartSpeed, prefs.voiceBoost, prefs.skipBackMs, prefs.skipForwardMs]);

  useEffect(() => {
    player.setResumeRewind(s.defaults.resumeRewind !== false);
  }, [s.defaults.resumeRewind]);

  // When the library first loads, put the top of the queue in the player, paused (like the phone).
  useEffect(() => {
    if (s.loaded && !p.episode) {
      const head = store.queue(s)[0];
      if (head) player.load(head, false);
    }
  }, [s.loaded]);

  // Phase 22: keyboard shortcuts (Space plays and pauses as before); "?" lists them.
  const [shortcutsOpen, setShortcutsOpen] = useState(false);
  useEffect(() => {
    const onKey = (ev: KeyboardEvent) => {
      const action = actionFor(ev);
      if (!action) return;
      const st = store.getState();
      const cur = player.current();
      const pod = cur ? st.podcasts.get(cur.feed_url) : undefined;
      const prefsNow = resolvePlayback(st.defaults, pod);
      switch (action) {
        case "toggle":
          player.toggle();
          break;
        case "back":
          player.skipBy(-prefsNow.skipBackMs);
          break;
        case "forward":
          player.skipBy(prefsNow.skipForwardMs);
          break;
        case "slower":
        case "faster":
          audioChanger(prefsNow, pod).changeAudio({ speed: stepSpeed(prefsNow.speed, action === "faster") });
          break;
        case "next": {
          const next = store.queue().find((e) => e.id !== cur?.id);
          if (next) player.load(next, true);
          break;
        }
        case "search":
          navigate({ name: "search" });
          break;
        case "help":
          setShortcutsOpen(true);
          break;
        case "close":
          setShortcutsOpen(false);
          return; // let other Escape handlers run too
      }
      ev.preventDefault();
    };
    window.addEventListener("keydown", onKey);
    const openShortcuts = () => setShortcutsOpen(true); // row 32: the "Keyboard shortcuts" search result
    window.addEventListener(OPEN_SHORTCUTS, openShortcuts);
    return () => {
      window.removeEventListener("keydown", onKey);
      window.removeEventListener(OPEN_SHORTCUTS, openShortcuts);
    };
  }, []);

  // Row 30 (I1): the privacy page opens at #privacy (now also #/privacy), signed in or not (linked from
  // the phone and the sign-in page). Signed in, it shows inside the app below.
  if (route.name === "privacy" && !session) return <PrivacyPage onBack={() => goHome()} />;
  if (session === undefined) return <div className="center muted">Loading…</div>;
  if (!session)
    return (
      <>
        {linkId && <div className="notice">Sign in to open the Earshot link you were sent. Earshot links open only for Earshot accounts.</div>}
        <SignIn />
      </>
    );

  const nav: Nav = {
    open: (r) => navigate(r),
    back: goBack,
    home: () => goHome(),
    showTab: (t) => goHome(t),
  };
  navHolder.current = nav;

  const page = (
    <ScreenErrorBoundary resetKey={formatHash(route)} onHome={() => goHome()}>
      <ConfigBanner />
      <HandoffBanner />
      <ElsewhereBanner />
      {route.name === "library" && <Library nav={nav} tab={tab} />}
      {route.name === "podcast" && <PodcastPage key={route.feedUrl} feedUrl={route.feedUrl} nav={nav} />}
      {route.name === "add" && <AddPage nav={nav} />}
      {route.name === "transcript" && <TranscriptPage key={`${route.episodeId}-${route.focusMs ?? ""}`} episodeId={route.episodeId} focusMs={route.focusMs} nav={nav} />}
      {route.name === "bookmarks" && <BookmarksPage nav={nav} />}
      {route.name === "history" && <RecentlyPlayedPage nav={nav} />}
      {route.name === "search" && <TranscriptSearchPage nav={nav} />}
      {route.name === "playlist" && <PlaylistPage key={route.id} id={route.id} nav={nav} />}
      <Suspense fallback={null}>
        {route.name === "stats" && <StatsPage nav={nav} />}
        {route.name === "statsReview" && <StatsReviewPage key={`${route.kind}-${route.from}`} nav={nav} kind={route.kind} from={route.from} />}
      </Suspense>
      {route.name === "browse" && <BrowsePage nav={nav} />}
      {route.name === "browseList" && <BrowseListPage key={`${route.title}-${route.category ?? ""}`} nav={nav} title={route.title} category={route.category} items={route.items} />}
      {route.name === "browseCategories" && <BrowseCategoriesPage nav={nav} />}
      {route.name === "browseSettings" && <BrowseSettingsPage nav={nav} />}
      {route.name === "owner" && <OwnerPage nav={nav} />}
      {route.name === "forYou" && <ForYouPage key={route.shareId ?? ""} nav={nav} shareId={route.shareId} />}
      {route.name === "account" && <AccountPage nav={nav} />}
      {route.name === "privacy" && <PrivacyPage onBack={nav.back} />}
      {route.name === "find" && <GlobalSearchPage nav={nav} />}
      <WhatsNew />
      {shortcutsOpen && <ShortcutsSheet onClose={() => setShortcutsOpen(false)} />}
    </ScreenErrorBoundary>
  );

  if (look.theme === "glow") {
    const activeTab = route.name === "library" ? tab : null;
    return (
      <div className={`app glow-app ${look.nowPanel && p.episode ? "with-panel" : ""}`}>
        <Sidebar tab={activeTab} nav={nav} activeFeed={route.name === "podcast" ? route.feedUrl : null} page={route.name} />
        <main className="content">{page}</main>
        {look.nowPanel && p.episode && <NowPanel podcast={loadedPodcast} prefs={prefs} nav={nav} />}
        <PlayerBar prefs={prefs} podcast={loadedPodcast} nav={nav} />
        <BottomTabs tab={activeTab} nav={nav} />
      </div>
    );
  }

  return (
    <div className="app">
      <main className="content">{page}</main>
      <PlayerBar prefs={prefs} podcast={loadedPodcast} nav={nav} />
    </div>
  );
}
