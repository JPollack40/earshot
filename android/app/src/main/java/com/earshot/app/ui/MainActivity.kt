package com.earshot.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.collectLatest
import com.earshot.app.ui.screens.AddScreen
import com.earshot.app.ui.screens.BookmarksScreen
import com.earshot.app.ui.screens.TranscriptScreen
import com.earshot.app.ui.screens.TranscriptSearchScreen
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import com.earshot.app.ui.screens.ImportBanner
import com.earshot.app.ui.screens.SettingsScreen
import com.earshot.app.ui.screens.LibraryScreen
import com.earshot.app.ui.screens.MiniPlayer
import com.earshot.app.ui.screens.PlayerSheet
import com.earshot.app.ui.screens.PodcastScreen
import com.earshot.app.ui.screens.PlaylistScreen
import com.earshot.app.ui.screens.StatsReviewScreen
import com.earshot.app.ui.screens.StatsScreen
import com.earshot.app.ui.screens.RecentlyPlayedScreen
import com.earshot.app.data.Settings
import com.earshot.app.ui.screens.GlowMiniPlayer
import com.earshot.app.ui.screens.GlowNavBar
import com.earshot.app.ui.screens.JumpBackChip
import com.earshot.app.ui.theme.EarshotTheme
import com.earshot.app.ui.theme.LocalGlow

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val theme by vm.appTheme.collectAsStateWithLifecycle()
            val black by vm.trueBlack.collectAsStateWithLifecycle()
            val textSize by vm.textSize.collectAsStateWithLifecycle()
            val wallpaper by vm.wallpaperColors.collectAsStateWithLifecycle()
            EarshotTheme(
                glow = theme == Settings.THEME_GLOW,
                trueBlack = black,
                wallpaper = wallpaper,
                textScale = if (textSize == Settings.TEXT_COMFORTABLE) Settings.COMFORTABLE_SCALE else 1f,
            ) {
                EarshotRoot(vm)
            }
        }
        handlePlayIntent(intent)
        addResumeShortcut()
    }

    /** Phase 20 (C6): a "Resume" shortcut on the app icon's long-press menu (and for Samsung Modes and Routines). */
    private fun addResumeShortcut() {
        runCatching {
            val shortcut = androidx.core.content.pm.ShortcutInfoCompat.Builder(this, "resume")
                .setShortLabel("Resume")
                .setLongLabel("Resume listening")
                .setIcon(androidx.core.graphics.drawable.IconCompat.createWithResource(this, com.earshot.app.R.drawable.ic_tab_queue))
                .setIntent(Intent(this, MainActivity::class.java).setAction(ACTION_RESUME))
                .build()
            androidx.core.content.pm.ShortcutManagerCompat.pushDynamicShortcut(this, shortcut)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handlePlayIntent(intent)
    }

    /** The Play button on a "New episode" notification (phase 10), or a voice request (phase 15). */
    private fun handlePlayIntent(intent: Intent?) {
        // Row 33b: an Earshot link (opened, or shared to Earshot from a chat) opens on Friends and alerts.
        val linkId = when (intent?.action) {
            Intent.ACTION_VIEW -> com.earshot.app.data.social.Friends.shareIdIn(intent?.dataString)
            Intent.ACTION_SEND -> com.earshot.app.data.social.Friends.shareIdIn(intent?.getStringExtra(Intent.EXTRA_TEXT))
            else -> null
        }
        if (linkId != null) {
            intent?.action = null // not again on rotation
            vm.openShareLink(linkId)
            return
        }
        if (intent?.action == com.earshot.app.push.Push.ACTION_FOR_YOU) {
            intent.action = null
            vm.navigate(Screen.ForYou)
            return
        }
        if (intent?.action == com.earshot.app.push.Push.ACTION_PLAY_AT) {
            val id = intent.getStringExtra(com.earshot.app.push.Push.EXTRA_EPISODE)
            val at = intent.getLongExtra(com.earshot.app.push.Push.EXTRA_START_MS, 0L)
            intent.action = null
            intent.getIntExtra(com.earshot.app.push.Push.EXTRA_NOTIFICATION, 0).takeIf { it != 0 }?.let {
                androidx.core.app.NotificationManagerCompat.from(this).cancel(it)
            }
            if (id != null) vm.playTopicHit(id, at)
            return
        }
        // The web player's own address without a share (row 33b's link filter catches every page of it):
        // just open the app, rather than trying it as a podcast link below.
        if (intent?.action == Intent.ACTION_VIEW && intent.data?.host.equals("jpollack40.github.io", ignoreCase = true)) {
            intent.action = null
            return
        }
        // Row 38: earshot:// links, subscribe links (pcast:, itpc:, feed:), OPML files and shared podcast links.
        if (intent != null && intent.action != null && vm.links.handleIntent(intent)) {
            intent.action = null // not again on rotation
            intent.data = null
            return
        }
        // Phase 23: a web article shared to Earshot is read aloud into the queue.
        if (intent?.action == Intent.ACTION_SEND) {
            val url = com.earshot.app.data.articles.Articles.firstUrl(intent.getStringExtra(Intent.EXTRA_TEXT))
            intent.action = null // not again on rotation
            if (url == null) {
                android.widget.Toast.makeText(this, "Share a web page link to read it aloud", android.widget.Toast.LENGTH_LONG).show()
            } else {
                com.earshot.app.work.ArticleWorker.enqueue(this, url)
                android.widget.Toast.makeText(this, "Reading the article. It joins your queue when it's ready.", android.widget.Toast.LENGTH_LONG).show()
            }
            return
        }
        if (intent?.action == android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            val query = intent.getStringExtra(android.app.SearchManager.QUERY)
            // Bundle.get is deprecated, but the extras' types aren't known here and this only logs them.
            @Suppress("DEPRECATION")
            val extras = intent.extras?.let { b -> b.keySet().joinToString { k -> "$k=${b.get(k)}" } }
            android.util.Log.i("Earshot", "Voice (phone): MEDIA_PLAY_FROM_SEARCH query=\"$query\" extras={$extras}")
            intent.action = null // not again on rotation
            (application as com.earshot.app.EarshotApp).player.playFromSearch(query)
            return
        }
        // Phase 20 (C6): the "Resume" app shortcut (long-press the icon), also usable from Samsung Modes and Routines.
        if (intent?.action == ACTION_RESUME) {
            intent.action = null // not again on rotation
            val player = (application as com.earshot.app.EarshotApp).player
            if (!player.state.value.isPlaying) player.togglePlay()
            return
        }
        if (intent?.action != com.earshot.app.push.Push.ACTION_PLAY) return
        val id = intent.getStringExtra(com.earshot.app.push.Push.EXTRA_EPISODE) ?: return
        intent.action = null // not again on rotation
        androidx.core.app.NotificationManagerCompat.from(this).cancel(id.hashCode())
        vm.playFromNotification(id)
    }

    override fun onResume() {
        super.onResume()
        // Pick up changes made in the web player while the app was in the background.
        (application as com.earshot.app.EarshotApp).sync.request("app resumed")
        // Phase 16: Serena's switches (at most hourly) and any waiting crash reports.
        (application as com.earshot.app.EarshotApp).refreshRemoteConfig()
        // Phase 20 (C5): offer "Continue here" if the web player or another phone is playing.
        vm.checkHandoff()
    }
    companion object {
        /** Phase 20 (C6): opens Earshot and carries on playing. */
        const val ACTION_RESUME = "com.earshot.app.RESUME"
    }
}

@Composable
fun EarshotRoot(vm: AppViewModel) {
    // Phase 16: Serena's minimum version: a warning that can't be dismissed (the app keeps working).
    val config by com.earshot.app.data.RemoteConfig.config.collectAsStateWithLifecycle()
    val minVersion = config.minSupportedVersion
    val updateRequired = config.updateRequired && minVersion != null
    LaunchedEffect(updateRequired) { if (updateRequired) vm.checkForUpdate(manual = false) }
    val snackbar = remember { SnackbarHostState() }
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val current by vm.currentEpisode.collectAsStateWithLifecycle()
    val openPlayingPodcast: () -> Unit = { current?.episode?.podcastId?.let(vm::openPodcastPage) }

    LaunchedEffect(Unit) {
        // Phase 16: collectLatest, so a new message replaces the one showing (quick triage doesn't queue Undos).
        vm.messages.collectLatest { m ->
            // Undo stays up a little longer.
            val r = snackbar.showSnackbar(
                m.text,
                actionLabel = m.actionLabel,
                duration = if (m.actionLabel != null) androidx.compose.material3.SnackbarDuration.Long else androidx.compose.material3.SnackbarDuration.Short,
            )
            if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) m.onAction?.invoke()
        }
    }
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        vm.shares.collect { shareMarkdown(context, it) }
    }
    RequestNotificationPermission()

    BackHandler(enabled = vm.backStack.size > 1) { vm.back() }

    // Fold layouts: two panes when unfolded, with the player on the right while no page is open there.
    val twoPanes by vm.twoPanes.collectAsStateWithLifecycle()
    val wide = isWideWindow() && twoPanes
    val foldAt = tabletopFold()
    val docked = wide && vm.backStack.size == 1 && now.episodeId != null
    SideEffect { vm.twoPanesShowing = wide }
    LaunchedEffect(docked, vm.showPlayer) { if (docked) vm.showPlayer = false }
    val playerShowing = vm.showPlayer || docked

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        // Screens draw their own top bars; only the bottom (nav bar / mini player) is handled here.
        contentWindowInsets = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom),
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (LocalGlow.current) {
                // Glow: floating mini player above a bottom bar with the four library sections.
                val prefs by vm.currentPrefs.collectAsStateWithLifecycle()
                val queue by vm.queue.collectAsStateWithLifecycle()
                val inbox by vm.inbox.collectAsStateWithLifecycle()
                Column {
                    if (!playerShowing) JumpBackChip(vm)
                    if (!playerShowing) com.earshot.app.ui.screens.SkipAdChip(vm)
                    if (now.episodeId != null && !docked) {
                        GlowMiniPlayer(
                            now = now,
                            skipBackMs = prefs.skipBackMs,
                            skipForwardMs = prefs.skipForwardMs,
                            onOpen = { vm.showPlayer = true },
                            onTogglePlay = vm.player::togglePlay,
                            onSkipBack = vm::skipBack,
                            onSkipForward = vm::skipForward,
                            onOpenPodcast = openPlayingPodcast,
                        )
                    }
                    GlowNavBar(
                        selected = if (wide || vm.backStack.last() == Screen.Library) vm.libraryTab else -1,
                        queueCount = queue.size,
                        newCount = inbox.size,
                        onSelect = vm::showTab,
                    )
                }
            } else if (now.episodeId != null && !docked) {
                Column {
                    if (!playerShowing) JumpBackChip(vm)
                    if (!playerShowing) com.earshot.app.ui.screens.SkipAdChip(vm)
                    MiniPlayer(
                        now = now,
                        onOpen = { vm.showPlayer = true },
                        onTogglePlay = vm.player::togglePlay,
                        onOpenPodcast = openPlayingPodcast,
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (wide) {
                    // Fold layouts: the library on the left half, the open page or the player on the right.
                    Row(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxHeight().noteTouch { vm.touchedLibraryPane = true }) { LibraryScreen(vm) }
                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Box(Modifier.weight(1f).fillMaxHeight().noteTouch { vm.touchedLibraryPane = false }) {
                            val screen = vm.backStack.last()
                            when {
                                screen != Screen.Library -> key(screen) { ScreenContent(vm, screen) }
                                docked -> PlayerSheet(vm, onDismiss = {}, docked = true, foldAt = foldAt)
                                else -> Text(
                                    "Pick a podcast on the left to open it here. What you play shows here too.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.align(Alignment.Center).padding(32.dp),
                                )
                            }
                        }
                    }
                } else {
                    ScreenContent(vm, vm.backStack.last())
                }
            }
            ImportBanner(vm)
            com.earshot.app.ui.screens.LinkSheet(vm) // row 38: confirm sheet for links coming in
            com.earshot.app.ui.screens.HandoffBanner(vm) // phase 20 (C5)
            com.earshot.app.ui.screens.UpdateBanner(vm)
            // Phase 16: Serena's warning and note sit at the bottom, clear of the status bar (her test).
            minVersion?.takeIf { updateRequired }?.let { com.earshot.app.ui.screens.UpdateNeededBanner(vm, it) }
            com.earshot.app.ui.screens.ConfigBanner()
        }
    }

    if (vm.showPlayer && !docked) {
        PlayerSheet(vm, onDismiss = { vm.showPlayer = false }, foldAt = foldAt)
    }

    // Row 28 (A6): a video episode's size, before it is downloaded.
    vm.videoDownloadAsk?.let { item ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { vm.videoDownloadAsk = null },
            title = { androidx.compose.material3.Text("Download a video?") },
            text = {
                androidx.compose.material3.Text(
                    com.earshot.app.playback.MediaSupport.videoWarning(item.episode.enclosureBytes),
                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = vm::downloadVideoAnyway) { androidx.compose.material3.Text("Download anyway") } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { vm.videoDownloadAsk = null }) { androidx.compose.material3.Text("Cancel") } },
        )
    }

    // Row 25 (A17): an episode that ended while the sleep timer was running isn't marked finished by itself.
    val heldAfterSleep by vm.heldAfterSleep.collectAsStateWithLifecycle()
    heldAfterSleep.firstOrNull { it.id !in vm.heldAskLater }?.takeIf { vm.whatsNew == null }?.let { held ->
        val name = held.title.ifBlank { "An episode" }
        val show = held.podcastTitle.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { vm.heldLater(held.id) },
            title = { androidx.compose.material3.Text("Did you hear the end?") },
            text = {
                androidx.compose.material3.Text(
                    "\"$name\"$show played to the end while the sleep timer was running, so it wasn't marked " +
                        "played or archived yet.",
                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { vm.heldHeard(held.id) }) {
                    androidx.compose.material3.Text("Yes, finished")
                }
            },
            dismissButton = {
                androidx.compose.foundation.layout.Row {
                    androidx.compose.material3.TextButton(onClick = { vm.heldLater(held.id) }) {
                        androidx.compose.material3.Text("Later")
                    }
                    androidx.compose.material3.TextButton(onClick = { vm.heldNotHeard(held) }) {
                        androidx.compose.material3.Text("No, queue it")
                    }
                }
            },
        )
    }

    com.earshot.app.ui.screens.HighlightsDoneDialog(vm) // phase 19 (A7)

    // Row 39 (J2, lab): after an episode finished, one question about a skip that looked like an ad.
    val adQuestion by vm.adQuestion.collectAsStateWithLifecycle()
    val labCtx = androidx.compose.ui.platform.LocalContext.current
    val adLabSwitch by com.earshot.app.data.labs.Labs.switch(labCtx, com.earshot.app.data.labs.Labs.AD_QUESTIONS).collectAsStateWithLifecycle()
    val labsOwner by vm.labsOwner.collectAsStateWithLifecycle()
    adQuestion?.takeIf { adLabSwitch && com.earshot.app.data.labs.Labs.visible(com.earshot.app.BuildConfig.DEBUG, labsOwner) }
        ?.takeIf { vm.whatsNew == null && heldAfterSleep.none { it.id !in vm.heldAskLater } }
        ?.let { q ->
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { vm.answerAdQuestion(q, false) },
                title = { androidx.compose.material3.Text("Was that an ad?") },
                text = {
                    androidx.compose.material3.Text(
                        "In \"${q.episodeTitle.ifBlank { "the episode you just finished" }}\"" +
                            (if (q.podcastTitle.isNotBlank()) " (${q.podcastTitle})" else "") + ": " +
                            com.earshot.app.data.labs.AdQuestions.question(q) +
                            " Yes adds it to the found ads for this episode, so Skip ad and automatic skipping use it." +
                            (q.hint?.let { " $it" } ?: ""),
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                    )
                },
                confirmButton = { androidx.compose.material3.TextButton(onClick = { vm.answerAdQuestion(q, true) }) { androidx.compose.material3.Text("Yes, an ad") } },
                dismissButton = { androidx.compose.material3.TextButton(onClick = { vm.answerAdQuestion(q, false) }) { androidx.compose.material3.Text("No") } },
            )
        }

    // Row 39 (J5, lab): a level memory suggestion, at most once a month. Nothing changes unless she says Yes.
    vm.levelSuggestion?.takeIf { vm.whatsNew == null && adQuestion == null }?.let { (_, text) ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { vm.answerLevel(null) },
            title = { androidx.compose.material3.Text("Level memory") },
            text = { androidx.compose.material3.Text(text, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium) },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { vm.answerLevel(true) }) { androidx.compose.material3.Text("Yes") } },
            dismissButton = {
                androidx.compose.foundation.layout.Row {
                    androidx.compose.material3.TextButton(onClick = { vm.answerLevel(null) }) { androidx.compose.material3.Text("Not now") }
                    androidx.compose.material3.TextButton(onClick = { vm.answerLevel(false) }) { androidx.compose.material3.Text("No") }
                }
            },
        )
    }

    // Row 32: an episode opened from search (its sheet shows over whatever page is open).
    vm.sheetEpisodeId?.let { id ->
        val item by remember(id) { vm.repo.observeEpisode(id) }.collectAsStateWithLifecycle(null)
        com.earshot.app.ui.screens.EpisodeSheetFor(vm, item) { vm.sheetEpisodeId = null }
    }

    // Phase 13: this version's release notes, once after an update (or from Settings > About).
    vm.whatsNew?.let { notes ->
        val uri = androidx.compose.ui.platform.LocalUriHandler.current
        androidx.compose.material3.AlertDialog(
            onDismissRequest = vm::dismissWhatsNew,
            title = { androidx.compose.material3.Text("What's new in Earshot ${notes.version}") },
            text = {
                androidx.compose.material3.Text(
                    com.earshot.app.data.Updates.plainNotes(notes.notes).ifBlank { "No notes for this release." },
                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = vm::dismissWhatsNew) { androidx.compose.material3.Text("Close") } },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { runCatching { uri.openUri(notes.pageUrl) }; vm.dismissWhatsNew() }) {
                    androidx.compose.material3.Text("Open on GitHub")
                }
            },
        )
    }
}

/**
 * Hands a Markdown export to the share sheet, as a .md file (for Files, Drive, Obsidian and so on)
 * and as text (for apps that take text, like notes and email), so any target can use it.
 */
private fun shareMarkdown(context: Context, share: ShareRequest) {
    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 24 * 60 * 60 * 1000L) it.delete() }
    val file = File(dir, share.fileName)
    file.writeText(share.markdown)
    val uri = FileProvider.getUriForFile(context, context.packageName + ".exports", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/markdown"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, share.fileName.removeSuffix(".md"))
        // Very long text can be too big to pass between apps; the file always carries it all.
        if (share.markdown.length < 100_000) putExtra(Intent.EXTRA_TEXT, share.markdown)
        clipData = android.content.ClipData.newUri(context.contentResolver, share.fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "Export ${share.fileName}"))
}

/** Android 13+ needs this for the playback and download notifications to show. */
@Composable
private fun RequestNotificationPermission() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

/** One page of the app (the top of the back stack, or the library). */
@Composable
private fun ScreenContent(vm: AppViewModel, screen: Screen) {
    when (screen) {
        Screen.Library -> LibraryScreen(vm)
        is Screen.PodcastDetail -> PodcastScreen(vm, screen.podcastId)
        Screen.Add -> AddScreen(vm)
        Screen.Settings -> SettingsScreen(vm)
        is Screen.TranscriptView -> TranscriptScreen(vm, screen.episodeId, screen.focusMs)
        Screen.Bookmarks -> BookmarksScreen(vm)
        Screen.TranscriptSearch -> TranscriptSearchScreen(vm)
        is Screen.PlaylistDetail -> PlaylistScreen(vm, screen.playlistId)
        Screen.CarSetup -> com.earshot.app.ui.screens.CarSetupScreen(vm)
        Screen.Stats -> StatsScreen(vm)
        Screen.RecentlyPlayed -> RecentlyPlayedScreen(vm)
        is Screen.StatsReview -> StatsReviewScreen(vm, screen.kind, screen.from)
        Screen.BrowseList -> com.earshot.app.ui.screens.BrowseListScreen(vm)
        Screen.BrowseCategories -> com.earshot.app.ui.screens.BrowseCategoriesScreen(vm)
        Screen.BrowseSettings -> com.earshot.app.ui.screens.BrowseSettingsScreen(vm)
        Screen.Activity -> com.earshot.app.ui.screens.ActivityScreen(vm)
        Screen.ForYou -> com.earshot.app.ui.screens.ForYouScreen(vm) // row 33b
        Screen.GlobalSearch -> com.earshot.app.ui.screens.GlobalSearchScreen(vm)
        Screen.FreeBooks -> com.earshot.app.ui.screens.FreeBooksScreen(vm)
        is Screen.BookChapters -> com.earshot.app.ui.screens.BookChaptersScreen(vm, screen.podcastId)
        is Screen.BookDetail -> com.earshot.app.ui.screens.BookScreen(vm, screen.podcastId) // audiobooks phase 1
    }
}

/** Tells which pane was touched last, without taking the touch away from it. */
private fun Modifier.noteTouch(onTouch: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        onTouch()
    }
}
