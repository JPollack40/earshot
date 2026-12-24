package com.earshot.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "podcasts",
    indices = [Index(value = ["feedUrl"], unique = true)],
)
data class Podcast(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val feedUrl: String,
    val title: String,
    val author: String = "",
    val description: String = "",
    val imageUrl: String? = null,
    val lastRefreshedAt: Long = 0,
    /**
     * Row 36 (D16), synced as podcasts.pin_order: place among the pinned shows, set by dragging them
     * (lower first; pinned shows with the same value sort by title). Unused before row 36, so 0 everywhere.
     */
    val sortOrder: Int = 0,
    /**
     * False after unsubscribing while some of its episodes were still queued: the podcast is hidden
     * and no longer refreshed, but those episodes stay until played or removed (v3).
     */
    @ColumnInfo(defaultValue = "1") val subscribed: Boolean = true,
    // Per-podcast playback settings (v4). Null means "use the app-wide default".
    val speed: Float? = null,
    val smartSpeed: Boolean? = null,
    val voiceBoost: Boolean? = null,
    val skipBackMs: Long? = null,
    val skipForwardMs: Long? = null,
    /** Pinned podcasts sort first in the Podcasts list (v5). */
    @ColumnInfo(defaultValue = "0") val pinned: Boolean = false,
    // Sync (v5): a user change sets dirty and changedAt (ms); a sync uploads dirty rows and clears dirty.
    @ColumnInfo(defaultValue = "0") val dirty: Boolean = true,
    @ColumnInfo(defaultValue = "0") val changedAt: Long = System.currentTimeMillis(),
    // Automation rules (v7), see data/Automation.kt. Null means "not set" (New Episodes, no filter, app default).
    /** "inbox", "queue_next", "queue_last" or "skip". */
    val newEpisodeAction: String? = null,
    /** Comma-separated: a new episode is only added if its title contains one of these. */
    val includeWords: String? = null,
    /** Comma-separated: a new episode is skipped if its title contains one of these. */
    val excludeWords: String? = null,
    val minMinutes: Int? = null,
    val maxMinutes: Int? = null,
    /** Archive New Episodes released more than this many days ago (0 = never, null = app default). */
    val inboxDays: Int? = null,
    /** Keep only this many of the podcast's episodes in New Episodes (0 = no limit, null = app default). */
    val inboxKeep: Int? = null,
    // Phase 10 (v8). From the feed: podcast:funding, podcast:person (JSON, see data/feed/Persons),
    // and podcast:updateFrequency complete="true" / itunes:complete (a finished show: no automatic refreshes).
    val fundingUrl: String? = null,
    val fundingText: String? = null,
    val personsJson: String? = null,
    @ColumnInfo(defaultValue = "0") val complete: Boolean = false,
    /**
     * Phase 10 (v8), synced: trim ads stitched onto the episode ("start" or "end"; null = off).
     * The extra length is the real file's length minus the length the feed states.
     */
    val adTrim: String? = null,
    /** Phase 20 (v12), from the feed: itunes:type "serial" (heard in order; the page lists oldest first). */
    @ColumnInfo(defaultValue = "0") val serial: Boolean = false,
    /** Phase 20 (v12), this phone only: when one of its episodes finishes, the next one in order joins the queue. */
    @ColumnInfo(defaultValue = "0") val drip: Boolean = false,
    /** Row 28 (v13, B11), this phone only: Smart Speed strength ("gentle", "normal", "strong"); null = app default. */
    val smartSpeedStrength: String? = null,
    /** Row 28 (v13, K2): the feed's ETag and Last-Modified from the last full fetch, sent back to ask "anything new?". */
    val feedEtag: String? = null,
    val feedLastModified: String? = null,
    /**
     * Row 35 (v16, B4), this phone only: with this little left (ms), the episode counts as finished when
     * she leaves it. 0 = only at the very end; null = the app-wide setting.
     */
    val finishThresholdMs: Long? = null,
    /**
     * Audiobooks phase 1 (v18), this phone only: a book (feedUrl "earshot:book:...", see data/books/Books.kt)
     * in the queue plays to its end before the next item (true), or one chapter at a time (false, the default).
     */
    @ColumnInfo(defaultValue = "0") val bookWhole: Boolean = false,
    /** v20, synced as podcasts.skip_types: which new trailers and bonus episodes are skipped ([com.earshot.app.data.Automation.SkipTypes] key); null = app default. */
    val skipTypes: String? = null,
    /**
     * v20, this phone only: where the feed is read now that the show has moved it ([com.earshot.app.data.feed.FeedMove]).
     * [feedUrl] never changes: episode ids and sync are built on it. Null = still at [feedUrl].
     */
    val fetchUrl: String? = null,
    /** v20, this phone only: where [feedUrl] last redirected to for good; read only when the other addresses fail. */
    val redirectUrl: String? = null,
) {
    /** The address to read the feed from. */
    val readUrl: String get() = fetchUrl ?: feedUrl
}

@Entity(
    tableName = "episodes",
    foreignKeys = [
        ForeignKey(
            entity = Podcast::class,
            parentColumns = ["id"],
            childColumns = ["podcastId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    // Phase 15 (v11): queuePosition, inInbox, lastPlayedAt and dirty, for the queue, New Episodes,
    // Continue listening and sync, which re-query after every play-position save.
    indices = [Index("podcastId"), Index("pubDate"), Index("queuePosition"), Index("inInbox"), Index("lastPlayedAt"), Index("dirty")],
)
data class Episode(
    /** Stable hash of feed URL + guid, so the same episode has the same id on every device (needed for sync). */
    @PrimaryKey val id: String,
    val podcastId: Long,
    val guid: String,
    val title: String,
    val description: String = "",
    val pubDate: Long = 0,
    val audioUrl: String,
    val mimeType: String? = null,
    val durationMs: Long = 0,
    val imageUrl: String? = null,
    // Podcasting 2.0 extras. Stored now, used in later phases.
    val chaptersUrl: String? = null,
    val transcriptUrl: String? = null,
    val transcriptType: String? = null,
    // Listening state
    val positionMs: Long = 0,
    val played: Boolean = false,
    val lastPlayedAt: Long = 0,
    // Downloads
    val downloadState: Int = DownloadState.NONE,
    val downloadProgress: Int = 0,
    val localPath: String? = null,
    /** When the download finished (ms). 0 = not downloaded, or downloaded before this was tracked. */
    @ColumnInfo(defaultValue = "0") val downloadedAt: Long = 0,
    // Triage (v3)
    /** New episode waiting in the Inbox to be queued or archived. */
    @ColumnInfo(defaultValue = "0") val inInbox: Boolean = false,
    /** Place in the queue (lower plays first); null when not queued. */
    val queuePosition: Long? = null,
    /** Listening time saved on this episode by speed and Smart Speed, in ms (v4). */
    @ColumnInfo(defaultValue = "0") val timeSavedMs: Long = 0,
    // Sync (v5), as on Podcast.
    @ColumnInfo(defaultValue = "0") val dirty: Boolean = false,
    @ColumnInfo(defaultValue = "0") val changedAt: Long = 0,
    // Phase 10 (v8). Season and episode number (itunes: or podcast: tags), guests (podcast:person JSON).
    val season: Int? = null,
    val episodeNo: Double? = null,
    val personsJson: String? = null,
    /** The length the feed states (durationMs becomes the real length once played). 0 = unknown. */
    @ColumnInfo(defaultValue = "0") val feedDurationMs: Long = 0,
    /** Chapters unticked to be skipped: JSON array of their start times in ms (synced). Null = none. */
    val skippedChapters: String? = null,
    /** Row 28 (v13, A19/A6): the enclosure's stated size in bytes (0 = not given). */
    @ColumnInfo(defaultValue = "0") val enclosureBytes: Long = 0,
    /** Row 28 (v13, A19): when the show replaced this downloaded episode's audio and it was fetched again (ms; 0 = never). */
    @ColumnInfo(defaultValue = "0") val audioUpdatedAt: Long = 0,
    /** Row 36 (v17, D10), synced: starred, a keep-flag. Never tidied out of New Episodes; its download is kept. */
    @ColumnInfo(defaultValue = "0") val starred: Boolean = false,
    /** v20, synced: snoozed out of New Episodes until this time (ms); 0 = not snoozed. */
    @ColumnInfo(defaultValue = "0") val snoozedUntil: Long = 0,
    /** v20, this phone only: when it last came back from a snooze, so tidy-up counts its days from then. */
    @ColumnInfo(defaultValue = "0") val returnedAt: Long = 0,
    /** v20, from the feed: itunes:episodeType when it is "trailer" or "bonus" (null = a full episode). */
    val episodeType: String? = null,
    /** v21, audiobook parts: the same file's key on every phone (see Books.syncKey), so its place can sync. */
    val bookKey: String? = null,
)

object DownloadState {
    const val NONE = 0
    const val QUEUED = 1
    const val DOWNLOADING = 2
    const val DONE = 3
    const val FAILED = 4
}

data class EpisodeWithPodcast(
    @Embedded val episode: Episode,
    val podcastTitle: String,
    val podcastImageUrl: String?,
    val podcastAdTrim: String? = null,
) {
    val artworkUrl: String? get() = episode.imageUrl ?: podcastImageUrl
}

/** Row 28 (A19): an episode's audio address, stated size and download, as a refresh compares them. */
data class EpisodeAudio(
    val id: String,
    val audioUrl: String,
    val enclosureBytes: Long,
    val downloadState: Int,
    val localPath: String?,
)

data class PodcastWithCount(
    @Embedded val podcast: Podcast,
    val unplayedCount: Int,
)

/**
 * Audiobooks phase 1: a book with its progress. [totalMs] is the length of all its parts, [doneMs]
 * what's been heard (finished parts in full, plus the place in a started part).
 */
data class BookRow(
    @Embedded val podcast: Podcast,
    val parts: Int,
    val totalMs: Long,
    val doneMs: Long,
    val lastPlayedAt: Long,
) {
    val fraction: Float get() = if (totalMs <= 0) 0f else (doneMs.toFloat() / totalMs).coerceIn(0f, 1f)
    val finished: Boolean get() = totalMs > 0 && doneMs >= totalMs - 5_000
}

/**
 * A saved transcript for one episode (v6). [segmentsJson] is the shared format (see
 * data/transcript/TranscriptFormat.kt): [{"s":startMs,"e":endMs,"t":"text","sp":"speaker"}].
 * [plain] is all the text, lower-cased, for search. No foreign key: a transcript outlives its
 * episode leaving the library, so bookmarks still show their quotes.
 */
@Entity(tableName = "transcripts")
data class Transcript(
    @PrimaryKey val episodeId: String,
    /** "feed" (the podcast's own transcript) or "gemini" (transcribed on request). */
    val source: String,
    /** False when the feed's transcript has no timings (one block of text). */
    @ColumnInfo(defaultValue = "1") val timed: Boolean = true,
    val segmentsJson: String,
    val plain: String,
    @ColumnInfo(defaultValue = "0") val dirty: Boolean = false,
    @ColumnInfo(defaultValue = "0") val changedAt: Long = 0,
    /**
     * Row 28 (v13, A18), this phone only: the length of the audio the transcript was made from (Deepgram
     * reports it), so a different copy (other inserted ads) can be noticed. 0 = unknown.
     */
    @ColumnInfo(defaultValue = "0") val audioDurationMs: Long = 0,
)

/**
 * A bookmark (v6): a moment in an episode, the stretch of transcript it quotes ([startMs] to [endMs])
 * and an optional note. Episode details are copied in so it survives the episode leaving the library.
 * [deleted] marks a deletion that still has to reach the other devices.
 */
@Entity(tableName = "bookmarks", indices = [Index("episodeId")])
data class Bookmark(
    @PrimaryKey val id: String,
    val episodeId: String,
    val feedUrl: String = "",
    val episodeTitle: String = "",
    val podcastTitle: String = "",
    val imageUrl: String? = null,
    val audioUrl: String? = null,
    val positionMs: Long,
    val startMs: Long,
    val endMs: Long,
    val note: String = "",
    /** Phase 13 (v10): a short title made from the transcript passage (null = none yet). */
    val title: String? = null,
    /**
     * v19, audiobooks only: the words said from [startMs] to [endMs], transcribed from the book's file
     * for this bookmark. Null = not transcribed yet, "" = no speech there. Podcast bookmarks quote
     * their episode's transcript instead.
     */
    val quote: String? = null,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "0") val deleted: Boolean = false,
    @ColumnInfo(defaultValue = "1") val dirty: Boolean = true,
    @ColumnInfo(defaultValue = "0") val changedAt: Long = System.currentTimeMillis(),
)

/**
 * A smart playlist (v7): a name and saved filters ([filtersJson], see data/PlaylistJson.kt).
 * [position] orders the Playlists tab. [deleted] marks a deletion that still has to reach other devices.
 */
@Entity(tableName = "playlists")
data class Playlist(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(defaultValue = "0") val position: Int = 0,
    val filtersJson: String,
    @ColumnInfo(defaultValue = "0") val deleted: Boolean = false,
    @ColumnInfo(defaultValue = "1") val dirty: Boolean = true,
    @ColumnInfo(defaultValue = "0") val changedAt: Long = System.currentTimeMillis(),
)

/**
 * One stretch of listening (v7), kept for a future Stats page: from pressing play to pausing,
 * switching episode or 30 minutes passing. Episode details are copied in so the history survives
 * the episode leaving the library. [listenedMs] is real time heard; [fromMs]..[toMs] is the part
 * of the episode covered. [device] is "phone", "car" (Android Auto connected) or "web".
 */
@Entity(tableName = "listens", indices = [Index("startedAt")])
data class Listen(
    @PrimaryKey val id: String,
    val episodeId: String,
    val feedUrl: String = "",
    val podcastTitle: String = "",
    val episodeTitle: String = "",
    val startedAt: Long,
    val endedAt: Long,
    val listenedMs: Long,
    val fromMs: Long,
    val toMs: Long,
    val speed: Float = 1f,
    val device: String = "phone",
    @ColumnInfo(defaultValue = "1") val dirty: Boolean = true,
    @ColumnInfo(defaultValue = "0") val changedAt: Long = System.currentTimeMillis(),
)

/**
 * Row 34 (B2): the jump record. Every seek of the playing episode on this phone: when, from, to and
 * why ([com.earshot.app.data.history.JumpCause]); [device] is "car" while Android Auto is connected,
 * else "phone". Kept on the phone only (never synced: it is a fine-grained attention record), and
 * trimmed to [com.earshot.app.data.history.JumpKeep.DAYS] days. v15.
 */
@Entity(tableName = "jumps", indices = [Index("episodeId"), Index("at")])
data class Jump(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val episodeId: String,
    val at: Long,
    val fromMs: Long,
    val toMs: Long,
    val cause: String,
    val device: String,
)

/**
 * A result made from an episode's transcript by the "ai" edge function (v9, phase 11), one per
 * episode and [kind]: "chapters", "summary" or "ads". [dataJson] is the stored shape (times in ms):
 *   chapters: {"chapters":[{"start":ms,"title":"..."}]}
 *   summary:  {"summary":"...","points":[{"at":ms,"text":"..."}]}
 *   ads:      {"ads":[{"start":ms,"end":ms,"label":"..."}]}
 *   topics:     {"asked":["election"],"topics":[{"start":ms,"end":ms,"label":"election"}]} (phase 19)
 *   highlights: {"highlights":[{"start":ms,"end":ms,"label":"..."}]} (phase 19); "soundbites" has the same shape,
 *               comes from the feed and stays on this phone
 * The server saves it (public.episode_ai) and sync brings it to every device, so it never needs uploading.
 */
@Entity(tableName = "episode_ai", primaryKeys = ["episodeId", "kind"])
data class EpisodeAi(
    val episodeId: String,
    val kind: String,
    val dataJson: String,
    val model: String = "",
    @ColumnInfo(defaultValue = "0") val createdAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val changedAt: Long = 0,
)

/**
 * Row 33 (v14, E1 and E2), synced (podcast_terms, supabase/migrations/021_podcast_terms.sql): a show's
 * "Names and terms" list, sent to Deepgram as key terms, and its word fixes, applied when a transcript
 * is shown. Keyed by feed address so it can arrive before the podcast does. [termsJson] null = never
 * edited: the list suggested from the show's title, author and people is used (see Spelling.suggest).
 * [fixesJson]: [{"from":"Ruse","to":"Roose"}].
 */
@Entity(tableName = "podcast_terms")
data class PodcastTerms(
    @PrimaryKey val feedUrl: String,
    val termsJson: String? = null,
    val fixesJson: String,
    @ColumnInfo(defaultValue = "1") val dirty: Boolean = true,
    @ColumnInfo(defaultValue = "0") val changedAt: Long = System.currentTimeMillis(),
)

/**
 * v22: the words of an audiobook part from [startMs] to [endMs], transcribed when asked, up to about 10
 * minutes a row (a whole book in one row would be more than Android can read back at once).
 * [segmentsJson] and [plain] are as in [Transcript]; an empty list is a stretch without speech. Book text
 * is private: it stays on this phone and in the backups made here, and never syncs.
 */
@Entity(tableName = "book_texts", primaryKeys = ["episodeId", "startMs"])
data class BookText(
    val episodeId: String,
    val startMs: Long,
    val endMs: Long,
    val segmentsJson: String,
    val plain: String,
    val createdAt: Long,
)
