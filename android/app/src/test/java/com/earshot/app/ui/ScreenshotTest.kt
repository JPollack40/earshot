package com.earshot.app.ui

import android.Manifest
import android.content.ComponentName
import android.os.SystemClock
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.printToString
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import com.earshot.app.EarshotApp
import com.earshot.app.data.Settings
import com.earshot.app.data.db.Episode
import com.earshot.app.data.db.Podcast
import com.earshot.app.playback.NowPlaying
import com.earshot.app.playback.PlaybackService
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.lang.reflect.Modifier
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.time.Instant
import java.util.TimeZone
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Pictures of the main screens, compared with the ones in app/src/test/screenshots, so a change that moves,
 * hides or recolours something by accident shows up in the pull request. It opens the real app (MainActivity,
 * with its database and settings) with a made-up library, no internet and a fixed clock.
 *
 * Runs only with -Pearshot.screenshots=verify or record (see app/build.gradle.kts). When a screen changed on
 * purpose, make new pictures: GitHub > Actions > Checks > Run workflow, on that branch, with
 * "Make new screenshots" ticked.
 *
 * What plays is filled in by the test, as there is no audio here; the emulator tests cover the player.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// instrumentedPackages: the screens read the time with System.currentTimeMillis(), which then follows the test's clock.
@Config(application = ScreenshotApp::class, qualifiers = PHONE, instrumentedPackages = ["com.earshot.app.ui"])
class ScreenshotTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app: EarshotApp = ApplicationProvider.getApplicationContext()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        SystemClock.setCurrentTimeMillis(NOW)
        forgetLastTestsApp()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // The screens open the player service, which has no sound to play here: let that fail as a refused connection.
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        // Settings are remembered in memory between tests, so each one starts from the defaults.
        Settings.setAppTheme(app, Settings.THEME_GLOW)
        Settings.setTextSize(app, Settings.TEXT_COMPACT)
        Settings.setTrueBlack(app, false)
        Settings.setTwoPanes(app, true)
        Settings.setWallpaperColors(app, false)
    }

    @After
    fun tearDown() {
        scenario?.close()
    }

    @Test fun podcastsGlow() = podcasts("glow")

    @Test fun podcastsClassic() = podcasts("classic")

    @Test fun newEpisodesGlow() = newEpisodes("glow")

    @Test fun newEpisodesClassic() = newEpisodes("classic")

    @Test fun queueGlow() = queue("glow")

    @Test fun queueClassic() = queue("classic")

    @Test fun podcastPageGlow() = podcastPage("glow")

    @Test fun podcastPageClassic() = podcastPage("classic")

    @Test fun playerGlow() = player("glow")

    @Test fun playerClassic() = player("classic")

    @Test fun settingsGlow() = settings("glow")

    @Test fun settingsClassic() = settings("classic")

    @Test
    fun podcastsWithComfortableText() {
        Settings.setTextSize(app, Settings.TEXT_COMFORTABLE)
        podcasts("glow", picture = "podcasts-comfortable-text")
    }

    @Test
    fun firstRunWithAnEmptyLibrary() {
        open("glow")
        shoot("first-run", waitFor = "Welcome to Earshot")
    }

    @Test
    @Config(qualifiers = UNFOLDED)
    fun unfoldedWithThePlayerBesideTheLibrary() {
        makeLibrary()
        val vm = open("glow", playing = true)
        show { vm.libraryTab = Tabs.QUEUE }
        shoot("unfolded", waitFor = "The Lighthouse Keeper's Radio")
    }

    /** The header holds the app's name and seven icons, which only just fit. */
    @Test
    @Config(qualifiers = NARROW)
    fun podcastsOnANarrowPhone() = podcasts("classic", picture = "podcasts-narrow-phone")

    private fun podcasts(theme: String, picture: String = "podcasts-$theme") {
        makeLibrary()
        open(theme, playing = true)
        shoot(picture, waitFor = "Quiet Machines")
    }

    private fun newEpisodes(theme: String) {
        makeLibrary()
        val vm = open(theme, playing = true)
        show { vm.libraryTab = Tabs.NEW }
        shoot("new-episodes-$theme", waitFor = "Why Bridges Hum")
    }

    private fun queue(theme: String) {
        makeLibrary()
        val vm = open(theme, playing = true)
        show { vm.libraryTab = Tabs.QUEUE }
        shoot("queue-$theme", waitFor = "The Lighthouse Keeper's Radio")
    }

    private fun podcastPage(theme: String) {
        val harbour = makeLibrary()
        val vm = open(theme, playing = true)
        show { vm.navigate(Screen.PodcastDetail(harbour)) }
        shoot("podcast-page-$theme", waitFor = "Fog, Bells and Brass")
    }

    private fun player(theme: String) {
        makeLibrary()
        val vm = open(theme, playing = true)
        show { vm.showPlayer = true }
        shoot("player-$theme", waitFor = "-31:45")
    }

    private fun settings(theme: String) {
        val vm = open(theme)
        show { vm.navigate(Screen.Settings) }
        shoot("settings-$theme", waitFor = "Appearance")
    }

    // ---- The app ----

    /**
     * AndroidX keeps the first Application it sees for making view models. Every test here starts a new one, so
     * without this the screens would keep showing the first test's library.
     */
    private fun forgetLastTestsApp() {
        val factory = ViewModelProvider.AndroidViewModelFactory::class.java
        val kept = factory.declaredFields.filter { Modifier.isStatic(it.modifiers) && it.type == factory }
        check(kept.isNotEmpty()) { "AndroidX keeps the application somewhere else now; see forgetLastTestsApp" }
        kept.forEach { it.apply { isAccessible = true }.set(null, null) }
    }

    private fun open(theme: String, playing: Boolean = false): AppViewModel {
        Settings.setAppTheme(app, theme)
        lateinit var vm: AppViewModel
        scenario = ActivityScenario.launch(MainActivity::class.java).also { s ->
            s.onActivity { vm = ViewModelProvider(it)[AppViewModel::class.java] }
        }
        compose.waitForIdle()
        check(vm.getApplication<EarshotApp>() === app) { "The screens belong to another test's app" }
        if (playing) show { nowPlaying().value = PLAYING }
        return vm
    }

    private fun show(change: () -> Unit) {
        compose.runOnUiThread(change)
        compose.waitForIdle()
    }

    /** What the screens show as playing. Normally filled from the media session, which doesn't exist here. */
    @Suppress("UNCHECKED_CAST")
    private fun nowPlaying(): MutableStateFlow<NowPlaying> =
        app.player.javaClass.getDeclaredField("_state").apply { isAccessible = true }.get(app.player) as MutableStateFlow<NowPlaying>

    private fun shoot(name: String, waitFor: String) {
        try {
            compose.waitUntil(20_000) { compose.onAllNodesWithText(waitFor, substring = true).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("\"$waitFor\" never showed. On screen:\n" + compose.onAllNodes(isRoot()).printToString(maxDepth = 50), e)
        }
        compose.waitForIdle()
        captureScreenRoboImage("src/test/screenshots/$name.png", RoborazziOptions())
    }

    // ---- Made-up library ----

    /** Returns the id of the show whose page is pictured. */
    private fun makeLibrary(): Long = runBlocking {
        val db = app.db
        suspend fun show(title: String, author: String, pinned: Boolean = false, order: Int = 0) = db.podcasts().insert(
            Podcast(
                feedUrl = "https://feeds.example.invalid/${title.lowercase().replace(' ', '-')}.xml",
                title = title,
                author = author,
                description = "Stories from the edge of the water: the people, boats and buildings that keep a harbour going.",
                pinned = pinned,
                sortOrder = order,
            ),
        )
        val harbour = show("Harbour Stories", "Saltmarsh Audio", pinned = true, order = 1)
        val machines = show("Quiet Machines", "Workshop FM", pinned = true, order = 2)
        val bread = show("The Bread Hour", "Crumb & Co.")
        val long = show("A Podcast With a Very Long Name That Has to Be Cut Off Somewhere", "An Equally Long-Winded Network of Producers")

        fun episode(id: String, show: Long, title: String, minutes: Int, daysAgo: Int) = Episode(
            id = id,
            podcastId = show,
            guid = id,
            title = title,
            description = "<p>Made-up show notes for a made-up episode.</p>",
            pubDate = NOW - daysAgo * 24 * 3_600_000L,
            audioUrl = "https://audio.example.invalid/$id.mp3",
            mimeType = "audio/mpeg",
            durationMs = minutes * 60_000L,
        )
        db.episodes().insertAll(
            listOf(
                episode("playing", harbour, "The Lighthouse Keeper's Radio", 45, 2)
                    .copy(queuePosition = 1_000, positionMs = 795_000, lastPlayedAt = NOW - 60_000, timeSavedMs = 192_000),
                episode("starter", bread, "A Starter Older Than the Bakery", 38, 5).copy(queuePosition = 2_000),
                episode("gears", machines, "What the Clock Tower Taught Us About Gears, Grease and Patience", 62, 6)
                    .copy(queuePosition = 3_000, starred = true),
                episode("bridges", machines, "Why Bridges Hum", 27, 1).copy(inInbox = true),
                episode("rye", bread, "Rye, Revisited", 41, 1).copy(inInbox = true),
                episode("bonus", long, "Bonus: Listener Questions", 12, 3).copy(inInbox = true, episodeType = "bonus"),
                episode("fog", harbour, "Fog, Bells and Brass", 52, 9).copy(played = true, positionMs = 0, lastPlayedAt = NOW - 86_400_000),
                episode("ropes", harbour, "Ropewalk", 33, 16),
            ),
        )
        harbour
    }

    private class NoInternet : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> = listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 1)))
        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
    }

    companion object {
        /** Thursday 12 June 2025, 15:30:10 UTC. In an earlier year than any test run, so dates always show their year. */
        private val NOW = Instant.parse("2025-06-12T15:30:10Z").toEpochMilli()

        private val PLAYING = NowPlaying(
            episodeId = "playing",
            title = "The Lighthouse Keeper's Radio",
            podcastTitle = "Harbour Stories",
            isPlaying = true,
            positionMs = 795_000,
            durationMs = 2_700_000,
        )

        private var internet: ProxySelector? = null
        private var timeZone: TimeZone? = null

        // Runs before the app starts: its update check and Browse must never reach the internet from here.
        @BeforeClass
        @JvmStatic
        fun onlyWhenAskedFor() {
            assumeTrue(
                "Screenshots run with -Pearshot.screenshots",
                listOf("record", "verify").any { System.getProperty("roborazzi.test.$it") == "true" },
            )
            internet = ProxySelector.getDefault()
            timeZone = TimeZone.getDefault()
            ProxySelector.setDefault(NoInternet())
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        }

        @AfterClass
        @JvmStatic
        fun restore() {
            internet?.let(ProxySelector::setDefault)
            timeZone?.let(TimeZone::setDefault)
        }
    }
}

/**
 * The real app, with a WorkManager that accepts work and never runs it. (Android starts WorkManager before the
 * app; Robolectric leaves that out.)
 */
class ScreenshotApp : EarshotApp() {
    override fun onCreate() {
        WorkManagerTestInitHelper.initializeTestWorkManager(this, Configuration.Builder().setExecutor { neverRun += it }.build())
        super.onCreate()
    }

    private companion object {
        /**
         * The work that was asked for, kept until the tests end. If it were dropped, Java's clean-up of it would
         * report it as failed to a finished test's closed database, and whichever test ran at that moment would fail.
         */
        val neverRun: MutableCollection<Runnable> = ConcurrentLinkedQueue()
    }
}

/** A normal phone, a narrow one (such as a folded Fold), and about the size of an unfolded Fold. */
private const val PHONE = "en-rUS-w411dp-h891dp-port-night-xhdpi"
private const val NARROW = "en-rUS-w360dp-h800dp-port-night-xhdpi"
private const val UNFOLDED = "en-rUS-w800dp-h850dp-port-night-xhdpi"
