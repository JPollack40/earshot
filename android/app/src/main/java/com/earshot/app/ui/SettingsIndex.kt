package com.earshot.app.ui

import com.earshot.app.data.GlobalSearch

/** Where a setting found by the one search field (row 32) takes her. */
sealed interface SettingTarget {
    /** A group of the Settings page (one of [SettingsSearch.GROUPS]); the page opens showing only it. */
    data class Group(val name: String) : SettingTarget
    data class Page(val screen: Screen) : SettingTarget
    data class LibraryTab(val tab: Int) : SettingTarget
}

/** One entry of the Settings section: the setting's name as it reads on screen, other words for it, and where it is. */
data class SettingEntry(val label: String, val keywords: String, val where: String, val target: SettingTarget)

/**
 * Row 32 (D3): the static list of settings the one search field can find. Each opens the screen it
 * lives on (a Settings group opens with only that group showing). Matched with [GlobalSearch.rank].
 */
object SettingsIndex {
    private fun g(label: String, group: String, keywords: String = "") =
        SettingEntry(label, keywords, "Settings › $group", SettingTarget.Group(group))

    val ENTRIES: List<SettingEntry> = listOf(
        g("Sign in and sync", "Sync", "account sign out password email sync now web player"),
        g("Export subscriptions", "Sync", "opml export backup other app"),
        g("Export listening history", "Sync", "csv spreadsheet export history"),
        g("Change password", "Sync", "password account"),
        g("Delete my account", "Sync", "delete account remove data"),
        g("Theme", "Appearance", "glow classic look colours colors"),
        g("True black", "Appearance", "dark amoled oled"),
        g("Two panes when unfolded", "Appearance", "fold tablet side by side wide"),
        g("Wallpaper colours", "Appearance", "colors dynamic material you"),
        g("Text size", "Appearance", "font bigger comfortable"),
        g("New Episodes swipes", "Appearance", "swipe right left archive queue"),
        g("New Episodes: move on after Queue or Archive", "Appearance", "next episode auto-advance"),
        g("New Episodes: why it's here", "Appearance", "why reason history"),
        g("Speed", "Playback", "playback rate faster slower"),
        g("Smart Speed", "Playback", "silence shorten"),
        g("Voice Boost", "Playback", "loudness volume quiet voices"),
        g("Skip back", "Playback", "rewind seconds"),
        g("Skip forward", "Playback", "seconds"),
        g("Remember settings per output", "Playback", "earbuds headphones speaker car bluetooth"),
        g("Continue between phone and web", "Playback", "handoff"),
        g("Rewind a little after a pause", "Playback", "resume rewind"),
        g("Per-speaker controls (lab)", "Playback", "speaker levels guest host"),
        g("When the queue ends", "Playback", "playlist carry on continue"),
        g("Automatic sleep timer", "Playback", "sleep bedtime night"),
        g("Counts as finished", "Playback", "finished credits outro played"),
        g("Pause when the volume is at zero", "Playback", "muted mute volume zero"),
        g("Time saved", "Time saved", "smart speed saved"),
        g("Archive and keep per podcast", "Automation", "tidy new episodes keep latest days"),
        SettingEntry("Activity", "log undo what happened automatic", "Settings › Automation › Activity", SettingTarget.Page(Screen.Activity)),
        g("Download over", "Downloads", "wi-fi wifi mobile data"),
        g("Download queued episodes", "Downloads", "automatic"),
        g("Delete downloads when finished", "Downloads", "storage space played"),
        g("Delete unfinished downloads after", "Downloads", "expire days storage"),
        g("Storage limit for downloads", "Downloads", "space gb cap"),
        g("Delete all downloads", "Downloads", "storage space"),
        g("Keep Earshot running", "Background", "battery optimisation optimization sleeping apps"),
        g("New-episode notifications", "Notifications", "push pinned alerts"),
        g("Found ads", "AI from transcripts", "skip ad button ads"),
        g("Skip intro button", "AI from transcripts", "usual intro opening theme"),
        g("Muted topics", "AI from transcripts", "mute a topic spoilers election skip topic"),
        g("Article voice", "Articles", "read aloud web page text to speech natural voice deepgram"),
        g("Notes folder", "Notes folder", "bookmarks markdown obsidian logseq export"),
        g("Backup and restore", "Car, backup and updates", "back up restore export library"),
        g("Weekly backup", "Car, backup and updates", "automatic scheduled backup folder"),
        g("Check for updates", "Car, backup and updates", "update beta version"),
        g("What's new", "About", "release notes version"),
        g("Report a problem", "About", "bug log crash"),
        g("What Earshot stores about you", "About", "privacy data"),
        SettingEntry("Android Auto setup", "car head unit", "Car setup", SettingTarget.Page(Screen.CarSetup)),
        SettingEntry("Browse settings", "hidden shows not interested categories", "Browse › Settings", SettingTarget.Page(Screen.BrowseSettings)),
        SettingEntry("Add podcast or import OPML", "subscribe feed url opml link add by link", "Add podcast", SettingTarget.Page(Screen.Add)),
        SettingEntry("Search transcripts", "transcript", "Search transcripts", SettingTarget.Page(Screen.TranscriptSearch)),
        SettingEntry("Bookmarks", "export markdown", "Bookmarks", SettingTarget.Page(Screen.Bookmarks)),
        SettingEntry("Friends and alerts", "send friend share topic alerts follow person", "Friends and alerts", SettingTarget.Page(Screen.ForYou)),
        SettingEntry("Recently played", "history where was i", "Recently played", SettingTarget.Page(Screen.RecentlyPlayed)),
        SettingEntry("Listening stats", "stats year review history", "Stats", SettingTarget.Page(Screen.Stats)),
        SettingEntry("Smart playlists", "playlist filters", "Playlists tab", SettingTarget.LibraryTab(Tabs.PLAYLISTS)),
    )

    /** The entries matching [query], best first. */
    fun search(query: String): List<SettingEntry> =
        GlobalSearch.ranked(ENTRIES, query, { it.label }, { it.keywords + " " + it.where })
}
