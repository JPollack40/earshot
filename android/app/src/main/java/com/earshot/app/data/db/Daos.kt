package com.earshot.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** Current time in ms, in SQL, for stamping a user change ([Episode.changedAt], [Podcast.changedAt]). */
private const val NOW_MS = "CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER)"

/** Marks a row as changed by the user, so the next sync uploads it. */
private const val TOUCH = "dirty = 1, changedAt = $NOW_MS"

/**
 * Phase 15: an episode of an unfollowed (hidden) podcast is kept while it's queued or partly played
 * (the Continue listening rule: unplayed, more than 30 s in). Without the second part, a half-heard
 * episode from a preview or from the web was deleted at the next app start.
 */
private const val KEPT = "(queuePosition IS NOT NULL OR (played = 0 AND positionMs > 30000))"
private const val KEPT_Q = "(q.queuePosition IS NOT NULL OR (q.played = 0 AND q.positionMs > 30000))"

/** Row 36 (D16): pinned shows in her own order ([Podcast.sortOrder]), then by title. */
private const val PIN_ORDER = "CASE WHEN pinned = 1 THEN sortOrder ELSE 0 END"

/** Audiobooks phase 1: books are podcasts rows with this feed prefix (data/books/Books.kt); the Podcasts list leaves them out. */
private const val NOT_BOOK = "feedUrl NOT LIKE 'earshot:book:%'"
private const val NOT_BOOK_P = "p.feedUrl NOT LIKE 'earshot:book:%'"

private const val EPISODE_JOIN =
    "SELECT e.*, p.title AS podcastTitle, p.imageUrl AS podcastImageUrl, p.adTrim AS podcastAdTrim " +
        "FROM episodes e INNER JOIN podcasts p ON p.id = e.podcastId"

@Dao
interface PodcastDao {
    @Query(
        "SELECT p.*, (SELECT COUNT(*) FROM episodes e WHERE e.podcastId = p.id AND e.played = 0) AS unplayedCount " +
            "FROM podcasts p WHERE p.subscribed = 1 AND $NOT_BOOK_P ORDER BY p.pinned DESC, CASE WHEN p.pinned = 1 THEN p.sortOrder ELSE 0 END, p.title COLLATE NOCASE",
    )
    fun observeAllWithCounts(): Flow<List<PodcastWithCount>>

    @Query("SELECT * FROM podcasts WHERE subscribed = 1 AND $NOT_BOOK ORDER BY pinned DESC, $PIN_ORDER, title COLLATE NOCASE")
    suspend fun getAll(): List<Podcast>

    /** Audiobooks phase 1: every book with its progress, last listened first, then by title. */
    @Query(
        "SELECT p.*, " +
            "(SELECT COUNT(*) FROM episodes e WHERE e.podcastId = p.id) AS parts, " +
            "(SELECT COALESCE(SUM(e.durationMs), 0) FROM episodes e WHERE e.podcastId = p.id) AS totalMs, " +
            "(SELECT COALESCE(SUM(CASE WHEN e.played = 1 THEN e.durationMs ELSE MIN(e.positionMs, e.durationMs) END), 0) FROM episodes e WHERE e.podcastId = p.id) AS doneMs, " +
            "(SELECT COALESCE(MAX(e.lastPlayedAt), 0) FROM episodes e WHERE e.podcastId = p.id) AS lastPlayedAt " +
            "FROM podcasts p WHERE p.feedUrl LIKE 'earshot:book:%' ORDER BY lastPlayedAt DESC, p.title COLLATE NOCASE",
    )
    fun observeBooks(): Flow<List<BookRow>>

    @Query("SELECT * FROM podcasts WHERE feedUrl LIKE 'earshot:book:%' ORDER BY title COLLATE NOCASE")
    suspend fun getBooks(): List<Podcast>

    /** Audiobooks phase 1: a book's queue switch (this phone only, so not marked for sync). */
    @Query("UPDATE podcasts SET bookWhole = :whole WHERE id = :id")
    suspend fun setBookWhole(id: Long, whole: Boolean)

    /** Audiobooks phase 1: title, author and cover read from the book's files (not marked for sync). */
    @Query("UPDATE podcasts SET title = :title, author = :author, imageUrl = :imageUrl, lastRefreshedAt = :at WHERE id = :id")
    suspend fun updateBookMeta(id: Long, title: String, author: String, imageUrl: String?, at: Long)

    /** Unfollowed shows that still have episodes kept (queued or partly played), for voice search. */
    @Query("SELECT * FROM podcasts WHERE subscribed = 0 AND id IN (SELECT podcastId FROM episodes) ORDER BY title COLLATE NOCASE")
    suspend fun getUnfollowedWithEpisodes(): List<Podcast>

    @Query("SELECT * FROM podcasts WHERE id = :id")
    fun observe(id: Long): Flow<Podcast?>

    @Query("SELECT * FROM podcasts WHERE id = :id")
    suspend fun get(id: Long): Podcast?

    @Query("SELECT * FROM podcasts")
    suspend fun getAllIncludingHidden(): List<Podcast>

    @Query("SELECT * FROM podcasts WHERE feedUrl = :feedUrl LIMIT 1")
    suspend fun findByFeedUrl(feedUrl: String): Podcast?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(podcast: Podcast): Long

    @Update
    suspend fun update(podcast: Podcast)

    /** Feed-provided fields only, so a refresh never overwrites settings changed meanwhile. */
    @Query(
        "UPDATE podcasts SET title = :title, author = :author, description = :description, " +
            "imageUrl = :imageUrl, lastRefreshedAt = :refreshedAt, fundingUrl = :fundingUrl, fundingText = :fundingText, " +
            "personsJson = :personsJson, complete = :complete, serial = :serial WHERE id = :id",
    )
    suspend fun updateMeta(
        id: Long,
        title: String,
        author: String,
        description: String,
        imageUrl: String?,
        refreshedAt: Long,
        fundingUrl: String?,
        fundingText: String?,
        personsJson: String?,
        complete: Boolean,
        serial: Boolean,
    )

    /** Phase 20 (B3): the one-time serial check after the v12 upgrade (feed field, not synced). */
    @Query("UPDATE podcasts SET serial = :serial WHERE id = :id")
    suspend fun setSerial(id: Long, serial: Boolean)

    /** Phase 20 (B3): this phone only, so not marked for sync. */
    @Query("UPDATE podcasts SET drip = :drip WHERE id = :id")
    suspend fun setDrip(id: Long, drip: Boolean)

    @Query("UPDATE podcasts SET adTrim = :adTrim, $TOUCH WHERE id = :id")
    suspend fun setAdTrim(id: Long, adTrim: String?)

    @Query("UPDATE podcasts SET adTrim = :adTrim WHERE id = :id")
    suspend fun applyRemoteAdTrim(id: Long, adTrim: String?)

    @Query(
        "UPDATE podcasts SET speed = :speed, smartSpeed = :smartSpeed, voiceBoost = :voiceBoost, " +
            "skipBackMs = :skipBackMs, skipForwardMs = :skipForwardMs, $TOUCH WHERE id = :id",
    )
    suspend fun updatePlayback(
        id: Long,
        speed: Float?,
        smartSpeed: Boolean?,
        voiceBoost: Boolean?,
        skipBackMs: Long?,
        skipForwardMs: Long?,
    )

    /** Row 28 (K2): the feed's validators from its last full fetch (this phone only). */
    @Query("UPDATE podcasts SET feedEtag = :etag, feedLastModified = :lastModified WHERE id = :id")
    suspend fun setFeedValidators(id: Long, etag: String?, lastModified: String?)

    /** Row 28 (K2): a refresh that found the feed unchanged (304) still counts as a refresh. */
    @Query("UPDATE podcasts SET lastRefreshedAt = :at WHERE id = :id")
    suspend fun setRefreshedAt(id: Long, at: Long)

    /** Row 28 (B11): this phone only, so not marked dirty. */
    @Query("UPDATE podcasts SET smartSpeedStrength = :strength WHERE id = :id")
    suspend fun setSmartSpeedStrength(id: Long, strength: String?)

    /** Row 35 (B4): this show's "counts as finished" threshold; this phone only, so not marked dirty. */
    @Query("UPDATE podcasts SET finishThresholdMs = :ms WHERE id = :id")
    suspend fun setFinishThreshold(id: Long, ms: Long?)

    @Query("DELETE FROM podcasts WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT id FROM podcasts WHERE subscribed = 0")
    suspend fun unsubscribedIds(): List<Long>

    // Only a real change counts (tidying a hidden podcast mustn't overwrite a newer change made elsewhere).
    @Query(
        "UPDATE podcasts SET dirty = CASE WHEN subscribed IS NOT :subscribed THEN 1 ELSE dirty END, " +
            "changedAt = CASE WHEN subscribed IS NOT :subscribed THEN $NOW_MS ELSE changedAt END, " +
            "subscribed = :subscribed WHERE id = :id",
    )
    suspend fun setSubscribed(id: Long, subscribed: Boolean)

    /** A newly pinned show goes after the other pinned ones (row 36, D16). */
    @Query(
        "UPDATE podcasts SET sortOrder = CASE WHEN :pinned AND pinned = 0 THEN " +
            "(SELECT COALESCE(MAX(q.sortOrder), -1) + 1 FROM podcasts q WHERE q.pinned = 1 AND q.id != :id) " +
            "WHEN :pinned THEN sortOrder ELSE 0 END, pinned = :pinned, $TOUCH WHERE id = :id",
    )
    suspend fun setPinned(id: Long, pinned: Boolean)

    /** Row 36 (D16): a dragged show's place among the pinned ones. Marked for sync only when it changes. */
    @Query(
        "UPDATE podcasts SET dirty = CASE WHEN sortOrder != :order THEN 1 ELSE dirty END, " +
            "changedAt = CASE WHEN sortOrder != :order THEN $NOW_MS ELSE changedAt END, sortOrder = :order WHERE id = :id",
    )
    suspend fun setPinOrder(id: Long, order: Int)

    @Query("UPDATE podcasts SET sortOrder = :order WHERE id = :id")
    suspend fun applyRemotePinOrder(id: Long, order: Int)

    /** Automation rules (phase 7); null = not set. */
    @Query(
        "UPDATE podcasts SET newEpisodeAction = :action, includeWords = :includeWords, excludeWords = :excludeWords, " +
            "minMinutes = :minMinutes, maxMinutes = :maxMinutes, inboxDays = :inboxDays, inboxKeep = :inboxKeep, skipTypes = :skipTypes, $TOUCH " +
            "WHERE id = :id",
    )
    suspend fun updateRules(
        id: Long,
        action: String?,
        includeWords: String?,
        excludeWords: String?,
        minMinutes: Int?,
        maxMinutes: Int?,
        inboxDays: Int?,
        inboxKeep: Int?,
        skipTypes: String?,
    )

    @Query("UPDATE podcasts SET skipTypes = :skipTypes WHERE id = :id")
    suspend fun applyRemoteSkipTypes(id: Long, skipTypes: String?)

    /** v20: the feed is read from [url] from now on (null = its own address again), in full the first time. */
    @Query("UPDATE podcasts SET fetchUrl = :url, feedEtag = NULL, feedLastModified = NULL WHERE id = :id")
    suspend fun setFetchUrl(id: Long, url: String?)

    @Query("UPDATE podcasts SET redirectUrl = :url WHERE id = :id")
    suspend fun setRedirectUrl(id: Long, url: String?)

    // ---- Sync ----

    @Query("SELECT * FROM podcasts WHERE dirty = 1")
    suspend fun dirty(): List<Podcast>

    @Query("SELECT COUNT(*) FROM podcasts WHERE dirty = 1")
    fun observeDirtyCount(): Flow<Int>

    /** Clears dirty only if the row hasn't changed again since it was read for upload. */
    @Query("UPDATE podcasts SET dirty = 0 WHERE id = :id AND changedAt = :changedAt")
    suspend fun markClean(id: Long, changedAt: Long)

    /** Applies a change from another device (not marked dirty). */
    @Query(
        "UPDATE podcasts SET subscribed = :subscribed, pinned = :pinned, speed = :speed, smartSpeed = :smartSpeed, " +
            "voiceBoost = :voiceBoost, skipBackMs = :skipBackMs, skipForwardMs = :skipForwardMs, " +
            "newEpisodeAction = :action, includeWords = :includeWords, excludeWords = :excludeWords, " +
            "minMinutes = :minMinutes, maxMinutes = :maxMinutes, inboxDays = :inboxDays, inboxKeep = :inboxKeep, " +
            "changedAt = :changedAt WHERE id = :id",
    )
    suspend fun applyRemote(
        id: Long,
        subscribed: Boolean,
        pinned: Boolean,
        speed: Float?,
        smartSpeed: Boolean?,
        voiceBoost: Boolean?,
        skipBackMs: Long?,
        skipForwardMs: Long?,
        action: String?,
        includeWords: String?,
        excludeWords: String?,
        minMinutes: Int?,
        maxMinutes: Int?,
        inboxDays: Int?,
        inboxKeep: Int?,
        changedAt: Long,
    )

    /** Unsubscribed podcasts are kept only while one of their episodes is queued or partly played. */
    @Query(
        "DELETE FROM podcasts WHERE subscribed = 0 AND NOT EXISTS " +
            "(SELECT 1 FROM episodes q WHERE q.podcastId = podcasts.id AND $KEPT_Q)",
    )
    suspend fun deleteUnusedUnsubscribed(): Int

    /** Downloads belonging to podcasts that [deleteUnusedUnsubscribed] is about to remove. */
    @Query(
        "SELECT e.* FROM episodes e INNER JOIN podcasts p ON p.id = e.podcastId " +
            "WHERE p.subscribed = 0 AND e.downloadState != 0 AND NOT EXISTS " +
            "(SELECT 1 FROM episodes q WHERE q.podcastId = p.id AND $KEPT_Q)",
    )
    suspend fun downloadsOfUnusedUnsubscribed(): List<Episode>

    /** Subscribed podcasts whose title matches [pattern] (a LIKE pattern, escaped with a backslash), for Android Auto search. */
    @Query(
        "SELECT * FROM podcasts WHERE subscribed = 1 AND title LIKE :pattern ESCAPE '\\' " +
            "ORDER BY pinned DESC, $PIN_ORDER, title COLLATE NOCASE",
    )
    suspend fun search(pattern: String): List<Podcast>
}

@Dao
interface EpisodeDao {
    @Query("$EPISODE_JOIN WHERE e.podcastId = :podcastId ORDER BY e.pubDate DESC, e.episodeNo")
    fun observeForPodcast(podcastId: Long): Flow<List<EpisodeWithPodcast>>

    @Query("$EPISODE_JOIN WHERE p.subscribed = 1 AND $NOT_BOOK_P ORDER BY e.pubDate DESC LIMIT :limit")
    fun observeLatest(limit: Int): Flow<List<EpisodeWithPodcast>>

    /** Phase 22 (B6): every episode of a followed show, plus anything queued, for the Library check-up. */
    @Query("SELECT * FROM episodes WHERE queuePosition IS NOT NULL OR podcastId IN (SELECT id FROM podcasts WHERE subscribed = 1)")
    suspend fun forCheckup(): List<Episode>

    /** Phase 20 (B3): all of a podcast's episodes, for the catch-up drip. */
    @Query("SELECT * FROM episodes WHERE podcastId = :podcastId")
    suspend fun allForPodcast(podcastId: Long): List<Episode>

    /** A feed without dates (LibriVox books) comes in its own numbers' order, so chapter 1 is first. */
    @Query("$EPISODE_JOIN WHERE e.podcastId = :podcastId ORDER BY e.pubDate DESC, e.episodeNo LIMIT :limit")
    suspend fun getForPodcast(podcastId: Long, limit: Int): List<EpisodeWithPodcast>

    @Query("$EPISODE_JOIN WHERE p.subscribed = 1 AND $NOT_BOOK_P ORDER BY e.pubDate DESC LIMIT :limit")
    suspend fun getLatest(limit: Int): List<EpisodeWithPodcast>

    /** Audiobooks phase 1: a book's parts in listening order (episodeNo is the part number). */
    @Query("$EPISODE_JOIN WHERE e.podcastId = :podcastId ORDER BY e.episodeNo, e.title COLLATE NOCASE")
    fun observeBookParts(podcastId: Long): Flow<List<EpisodeWithPodcast>>

    @Query("$EPISODE_JOIN WHERE e.podcastId = :podcastId ORDER BY e.episodeNo, e.title COLLATE NOCASE")
    suspend fun getBookParts(podcastId: Long): List<EpisodeWithPodcast>

    /** Audiobooks phase 1: a book file replaced on the phone (its length and size read again). */
    @Query("UPDATE episodes SET durationMs = :ms, enclosureBytes = :bytes WHERE id = :id")
    suspend fun updateBookPart(id: String, ms: Long, bytes: Long)

    /** Audiobooks phase 1: a one-file book's title from its tags (not marked for sync). */
    @Query("UPDATE episodes SET title = :title WHERE id = :id")
    suspend fun setTitle(id: String, title: String)

    /** Audiobooks phase 1: the length read from the file (books have no feed to give it). */
    @Query("UPDATE episodes SET durationMs = :ms WHERE id = :id AND durationMs = 0")
    suspend fun setDurationIfUnknown(id: String, ms: Long)

    @Query("DELETE FROM episodes WHERE id = :id")
    suspend fun deleteById(id: String)

    /** Phase 13 "Continue listening": started (over 30 s in), unfinished, not queued; last played first. */
    @Query("$EPISODE_JOIN WHERE e.played = 0 AND e.positionMs > 30000 AND e.queuePosition IS NULL ORDER BY e.lastPlayedAt DESC LIMIT :limit")
    fun observeContinue(limit: Int): Flow<List<EpisodeWithPodcast>>

    @Query("$EPISODE_JOIN WHERE e.played = 0 AND e.positionMs > 30000 AND e.queuePosition IS NULL ORDER BY e.lastPlayedAt DESC LIMIT :limit")
    suspend fun getContinue(limit: Int): List<EpisodeWithPodcast>

    /** Episodes of subscribed podcasts whose title, or podcast's title, matches [pattern] (LIKE, escaped with a backslash). */
    @Query(
        "$EPISODE_JOIN WHERE p.subscribed = 1 AND (e.title LIKE :pattern ESCAPE '\\' OR p.title LIKE :pattern ESCAPE '\\') " +
            "ORDER BY e.pubDate DESC LIMIT :limit",
    )
    suspend fun search(pattern: String, limit: Int): List<EpisodeWithPodcast>

    /**
     * Row 32 (D3): episodes of followed podcasts, and queued ones, whose title or show notes contain
     * [pattern] (LIKE, escaped with a backslash), newest first. The one search field then checks every word.
     */
    @Query(
        "$EPISODE_JOIN WHERE (p.subscribed = 1 OR e.queuePosition IS NOT NULL) AND " +
            "(e.title LIKE :pattern ESCAPE '\\' OR e.description LIKE :pattern ESCAPE '\\') " +
            "ORDER BY e.pubDate DESC LIMIT :limit",
    )
    suspend fun searchText(pattern: String, limit: Int): List<EpisodeWithPodcast>

    // ---- Inbox ----

    @Query("$EPISODE_JOIN WHERE e.inInbox = 1 ORDER BY MAX(e.pubDate, e.returnedAt) DESC")
    fun observeInbox(): Flow<List<EpisodeWithPodcast>>

    @Query("$EPISODE_JOIN WHERE e.inInbox = 1 ORDER BY MAX(e.pubDate, e.returnedAt) DESC")
    suspend fun getInbox(): List<EpisodeWithPodcast>

    /** Also ends a snooze: queued, archived or put back by hand, it mustn't return on its own later. */
    @Query("UPDATE episodes SET inInbox = :inInbox, snoozedUntil = 0, " +
            "dirty = CASE WHEN inInbox IS NOT :inInbox OR snoozedUntil != 0 THEN 1 ELSE dirty END, " +
            "changedAt = CASE WHEN inInbox IS NOT :inInbox OR snoozedUntil != 0 THEN $NOW_MS ELSE changedAt END WHERE id = :id")
    suspend fun setInInbox(id: String, inInbox: Boolean)

    @Query("UPDATE episodes SET inInbox = 0, $TOUCH WHERE inInbox = 1")
    suspend fun archiveInbox(): Int

    /** New Episodes entries, for the tidy-up rules (which leave starred ones alone, row 36, D10). */
    @Query("SELECT id, podcastId, MAX(pubDate, returnedAt) AS pubDate, starred FROM episodes WHERE inInbox = 1")
    suspend fun inboxEntries(): List<com.earshot.app.data.Automation.InboxEntry>

    // ---- Snooze (v20) ----

    @Query("UPDATE episodes SET inInbox = 0, snoozedUntil = :until, $TOUCH WHERE id = :id AND played = 0 AND queuePosition IS NULL")
    suspend fun snooze(id: String, until: Long)

    /** Snoozed and still wanted: one queued or played meanwhile isn't listed and won't come back. */
    @Query("$EPISODE_JOIN WHERE e.snoozedUntil > 0 AND e.played = 0 AND e.queuePosition IS NULL AND p.subscribed = 1 ORDER BY e.snoozedUntil, e.pubDate DESC")
    fun observeSnoozed(): Flow<List<EpisodeWithPodcast>>

    @Query("SELECT MIN(snoozedUntil) FROM episodes WHERE snoozedUntil > 0")
    suspend fun nextSnoozeEnd(): Long?

    /** Ends every snooze that is due: back in New Episodes, unless it was queued or played meanwhile or the show is unfollowed. */
    @Query(
        "UPDATE episodes SET inInbox = CASE WHEN played = 0 AND queuePosition IS NULL " +
            "AND podcastId IN (SELECT id FROM podcasts WHERE subscribed = 1) THEN 1 ELSE inInbox END, " +
            "returnedAt = :now, snoozedUntil = 0, $TOUCH WHERE snoozedUntil > 0 AND snoozedUntil <= :now",
    )
    suspend fun wakeSnoozed(now: Long): Int

    @Query("UPDATE episodes SET inInbox = 1, returnedAt = :now, snoozedUntil = 0, $TOUCH WHERE id = :id AND snoozedUntil > 0")
    suspend fun wake(id: String, now: Long)

    /** From another device, after [applyRemote]; one that came back there counts its tidy-up days from now. */
    @Query(
        "UPDATE episodes SET returnedAt = CASE WHEN :until = 0 AND snoozedUntil > 0 AND inInbox = 1 THEN :now ELSE returnedAt END, " +
            "snoozedUntil = :until WHERE id = :id",
    )
    suspend fun applyRemoteSnooze(id: String, until: Long, now: Long)

    // ---- Row 36 ----

    /** Every episode of the shows that have something in New Episodes (parts, reruns, "why it's here"). */
    @Query(
        "SELECT id, podcastId, title, pubDate, durationMs, feedDurationMs, positionMs, played, lastPlayedAt, inInbox, " +
            "(queuePosition IS NOT NULL) AS queued, changedAt, starred FROM episodes " +
            "WHERE podcastId IN (SELECT DISTINCT podcastId FROM episodes WHERE inInbox = 1)",
    )
    fun observeInboxShowRows(): Flow<List<TriageRow>>

    /** D10: star or unstar (synced). */
    @Query("UPDATE episodes SET starred = :starred, $TOUCH WHERE id = :id")
    suspend fun setStarred(id: String, starred: Boolean)

    @Query("UPDATE episodes SET starred = :starred WHERE id = :id")
    suspend fun applyRemoteStarred(id: String, starred: Boolean)

    // ---- Smart playlists ----

    /** What playlist filters look at, for every episode of a subscribed podcast. Re-emits on any change. */
    @Query(
        "SELECT e.id AS id, p.feedUrl AS feedUrl, e.title AS title, e.pubDate AS pubDate, e.durationMs AS durationMs, " +
            "e.positionMs AS positionMs, e.played AS played, e.downloadState AS downloadState, e.starred AS starred " +
            "FROM episodes e INNER JOIN podcasts p ON p.id = e.podcastId WHERE p.subscribed = 1",
    )
    fun observePlaylistRows(): Flow<List<PlaylistRow>>

    @Query(
        "SELECT e.id AS id, p.feedUrl AS feedUrl, e.title AS title, e.pubDate AS pubDate, e.durationMs AS durationMs, " +
            "e.positionMs AS positionMs, e.played AS played, e.downloadState AS downloadState, e.starred AS starred " +
            "FROM episodes e INNER JOIN podcasts p ON p.id = e.podcastId WHERE p.subscribed = 1",
    )
    suspend fun getPlaylistRows(): List<PlaylistRow>

    /** Episodes by id (at most 500 at a time), in no particular order. */
    @Query("$EPISODE_JOIN WHERE e.id IN (:ids)")
    suspend fun getManyWithPodcast(ids: List<String>): List<EpisodeWithPodcast>

    @Query("$EPISODE_JOIN WHERE e.id IN (:ids)")
    fun observeManyWithPodcast(ids: List<String>): Flow<List<EpisodeWithPodcast>>

    // ---- Queue ----

    @Query("$EPISODE_JOIN WHERE e.queuePosition IS NOT NULL ORDER BY e.queuePosition")
    fun observeQueue(): Flow<List<EpisodeWithPodcast>>

    @Query("$EPISODE_JOIN WHERE e.queuePosition IS NOT NULL ORDER BY e.queuePosition")
    suspend fun getQueue(): List<EpisodeWithPodcast>

    @Query("$EPISODE_JOIN WHERE e.queuePosition IS NOT NULL ORDER BY e.queuePosition LIMIT 1")
    suspend fun queueHead(): EpisodeWithPodcast?

    @Query("SELECT id FROM episodes WHERE queuePosition IS NOT NULL ORDER BY queuePosition")
    suspend fun queueIds(): List<String>

    @Query("UPDATE episodes SET dirty = CASE WHEN queuePosition IS NOT :position THEN 1 ELSE dirty END, " +
            "changedAt = CASE WHEN queuePosition IS NOT :position THEN $NOW_MS ELSE changedAt END, queuePosition = :position WHERE id = :id")
    suspend fun setQueuePosition(id: String, position: Long?)

    /** Episodes of a podcast that are neither queued, partly played, nor [keepId]; used when unsubscribing. */
    @Query("SELECT * FROM episodes WHERE podcastId = :podcastId AND NOT $KEPT AND id != :keepId")
    suspend fun unqueuedForPodcast(podcastId: Long, keepId: String): List<Episode>

    @Query("DELETE FROM episodes WHERE podcastId = :podcastId AND NOT $KEPT AND id != :keepId")
    suspend fun deleteUnqueuedForPodcast(podcastId: Long, keepId: String)

    @Query("$EPISODE_JOIN WHERE e.id = :id")
    fun observeWithPodcast(id: String): Flow<EpisodeWithPodcast?>

    @Query("$EPISODE_JOIN WHERE e.id = :id")
    suspend fun getWithPodcast(id: String): EpisodeWithPodcast?

    @Query("SELECT * FROM episodes WHERE id = :id")
    suspend fun get(id: String): Episode?

    @Query("SELECT id FROM episodes WHERE podcastId = :podcastId")
    suspend fun idsForPodcast(podcastId: Long): List<String>

    /** Row 28 (A19): what a refresh compares to notice replaced audio. */
    @Query("SELECT id, audioUrl, enclosureBytes, downloadState, localPath FROM episodes WHERE podcastId = :podcastId")
    suspend fun audioForPodcast(podcastId: Long): List<EpisodeAudio>

    /** An article's audio was made smaller: same sound, another file. */
    @Query("UPDATE episodes SET audioUrl = :audioUrl, mimeType = :mimeType WHERE id = :id")
    suspend fun setAudio(id: String, audioUrl: String, mimeType: String)

    /** Row 28 (A19): this phone only. */
    @Query("UPDATE episodes SET audioUpdatedAt = :at WHERE id = :id")
    suspend fun setAudioUpdatedAt(id: String, at: Long)

    @Query("SELECT * FROM episodes WHERE podcastId = :podcastId AND downloadState != 0")
    suspend fun downloadsForPodcast(podcastId: Long): List<Episode>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(episodes: List<Episode>)

    /** Refreshes feed-provided fields without touching listening or download state. */
    @Query(
        "UPDATE episodes SET title = :title, description = :description, pubDate = :pubDate, " +
            "audioUrl = :audioUrl, mimeType = :mimeType, durationMs = CASE WHEN :durationMs > 0 THEN :durationMs ELSE durationMs END, " +
            "imageUrl = :imageUrl, chaptersUrl = :chaptersUrl, transcriptUrl = :transcriptUrl, transcriptType = :transcriptType, " +
            "season = :season, episodeNo = :episodeNo, personsJson = :personsJson, feedDurationMs = :durationMs, " +
            "enclosureBytes = CASE WHEN :enclosureBytes > 0 THEN :enclosureBytes ELSE enclosureBytes END, episodeType = :episodeType " +
            "WHERE id = :id",
    )
    suspend fun updateMeta(
        id: String,
        title: String,
        description: String,
        pubDate: Long,
        audioUrl: String,
        mimeType: String?,
        durationMs: Long,
        imageUrl: String?,
        chaptersUrl: String?,
        transcriptUrl: String?,
        transcriptType: String?,
        season: Int?,
        episodeNo: Double?,
        personsJson: String?,
        enclosureBytes: Long,
        episodeType: String?,
    )

    @Query("UPDATE episodes SET skippedChapters = :skipped, $TOUCH WHERE id = :id")
    suspend fun setSkippedChapters(id: String, skipped: String?)

    @Query("UPDATE episodes SET skippedChapters = :skipped WHERE id = :id")
    suspend fun applyRemoteSkippedChapters(id: String, skipped: String?)

    @Query("UPDATE episodes SET positionMs = :positionMs, lastPlayedAt = :at, $TOUCH WHERE id = :id")
    suspend fun savePosition(id: String, positionMs: Long, at: Long)

    /** The play position plus the time saved since the last save, in one write (phase 15). */
    @Query(
        "UPDATE episodes SET positionMs = :positionMs, lastPlayedAt = :at, timeSavedMs = timeSavedMs + :timeSavedMs, " +
            "$TOUCH WHERE id = :id",
    )
    suspend fun savePositionAndTimeSaved(id: String, positionMs: Long, at: Long, timeSavedMs: Long)

    @Query("UPDATE episodes SET timeSavedMs = timeSavedMs + :ms WHERE id = :id")
    suspend fun addTimeSaved(id: String, ms: Long)

    @Query("UPDATE episodes SET durationMs = :durationMs WHERE id = :id AND durationMs != :durationMs")
    suspend fun setDuration(id: String, durationMs: Long)

    /** Marking played also takes the episode out of the inbox and the queue. */
    @Query(
        "UPDATE episodes SET played = :played, positionMs = 0, " +
            "inInbox = CASE WHEN :played THEN 0 ELSE inInbox END, " +
            "queuePosition = CASE WHEN :played THEN NULL ELSE queuePosition END, $TOUCH WHERE id = :id",
    )
    suspend fun setPlayed(id: String, played: Boolean)

    /** Phase 16 Undo: puts an episode's played / position / New Episodes state back. */
    @Query("UPDATE episodes SET played = :played, positionMs = :positionMs, inInbox = :inInbox, snoozedUntil = 0, $TOUCH WHERE id = :id")
    suspend fun restoreState(id: String, played: Boolean, positionMs: Long, inInbox: Boolean)

    @Query("UPDATE episodes SET positionMs = :positionMs, $TOUCH WHERE id = :id")
    suspend fun restorePosition(id: String, positionMs: Long)

    /**
     * Marks many episodes played at once (phase 7b, "mark older/newer played"). Callers leave queued
     * episodes out, so the queue isn't touched. Keep [ids] to 500 or fewer (SQLite's variable limit).
     */
    @Query("UPDATE episodes SET played = 1, positionMs = 0, inInbox = 0, $TOUCH WHERE id IN (:ids) AND played = 0")
    suspend fun markPlayed(ids: List<String>): Int

    @Query("UPDATE episodes SET downloadState = :state, downloadProgress = :progress, localPath = :localPath WHERE id = :id")
    suspend fun setDownload(id: String, state: Int, progress: Int, localPath: String?)

    @Query("UPDATE episodes SET downloadProgress = :progress WHERE id = :id")
    suspend fun setDownloadProgress(id: String, progress: Int)

    @Query(
        "UPDATE episodes SET downloadState = ${DownloadState.DONE}, downloadProgress = 100, " +
            "localPath = :localPath, downloadedAt = :at WHERE id = :id",
    )
    suspend fun markDownloaded(id: String, localPath: String, at: Long)

    @Query(
        "UPDATE episodes SET downloadState = ${DownloadState.NONE}, downloadProgress = 0, " +
            "localPath = NULL, downloadedAt = 0 WHERE id = :id",
    )
    suspend fun clearDownload(id: String)

    @Query("UPDATE episodes SET downloadedAt = :at WHERE id = :id")
    suspend fun setDownloadedAt(id: String, at: Long)

    @Query("SELECT * FROM episodes WHERE downloadState = ${DownloadState.DONE}")
    suspend fun completedDownloads(): List<Episode>

    /** Phase 14: every episode with a download (done, waiting, running or failed), for "Delete all downloads". */
    @Query("SELECT * FROM episodes WHERE downloadState != ${DownloadState.NONE} OR localPath IS NOT NULL")
    suspend fun anyDownloads(): List<Episode>

    // ---- Sync ----

    @Query("SELECT * FROM episodes WHERE dirty = 1 LIMIT :limit")
    suspend fun dirty(limit: Int): List<Episode>

    @Query("SELECT COUNT(*) FROM episodes WHERE dirty = 1")
    fun observeDirtyCount(): Flow<Int>

    /** After subscribing to a previewed podcast: upload its recent episodes for the web player's Latest tab. */
    @Query(
        "UPDATE episodes SET dirty = 1, changedAt = CASE WHEN changedAt = 0 THEN :stamp ELSE changedAt END " +
            "WHERE podcastId = :podcastId AND pubDate > :since",
    )
    suspend fun markRecentForUpload(podcastId: Long, since: Long, stamp: Long)

    @Query("UPDATE episodes SET dirty = 0 WHERE id = :id AND changedAt = :changedAt")
    suspend fun markClean(id: String, changedAt: Long)

    /** Applies listening state from another device (not marked dirty). */
    @Query(
        "UPDATE episodes SET positionMs = :positionMs, played = :played, lastPlayedAt = :lastPlayedAt, " +
            "inInbox = :inInbox, queuePosition = :queuePosition, changedAt = :changedAt WHERE id = :id",
    )
    suspend fun applyRemote(
        id: String,
        positionMs: Long,
        played: Boolean,
        lastPlayedAt: Long,
        inInbox: Boolean,
        queuePosition: Long?,
        changedAt: Long,
    )

    // ---- Audiobook sync ----

    /** Every part of every audiobook on this phone. */
    @Query("SELECT * FROM episodes WHERE podcastId IN (SELECT id FROM podcasts WHERE feedUrl LIKE 'earshot:book:%')")
    suspend fun bookParts(): List<Episode>

    @Query("UPDATE episodes SET bookKey = :key WHERE id = :id")
    suspend fun setBookKey(id: String, key: String)
}

@Dao
interface TranscriptDao {
    @Query("SELECT * FROM transcripts WHERE episodeId = :episodeId")
    suspend fun get(episodeId: String): Transcript?

    @Query("SELECT * FROM transcripts WHERE episodeId = :episodeId")
    fun observe(episodeId: String): Flow<Transcript?>

    /** Phase 19 (A5): the newest timed transcripts of the same show's other episodes. */
    @Query(
        "SELECT t.* FROM transcripts t JOIN episodes e ON e.id = t.episodeId WHERE t.timed = 1 AND t.episodeId != :episodeId " +
            "AND e.podcastId = (SELECT podcastId FROM episodes WHERE id = :episodeId) ORDER BY e.pubDate DESC LIMIT :limit",
    )
    suspend fun othersOfShow(episodeId: String, limit: Int): List<Transcript>

    @Query("SELECT p.title FROM podcasts p JOIN episodes e ON e.podcastId = p.id WHERE e.id = :episodeId")
    suspend fun showOf(episodeId: String): String?

    @Query("SELECT episodeId FROM transcripts")
    fun observeIds(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(t: Transcript)

    /**
     * Transcripts containing every one of up to 6 terms (lower-cased; unused terms are ""), for search.
     * Only the episode id and segments are needed, newest first.
     */
    @Query(
        "SELECT * FROM transcripts WHERE plain LIKE '%' || :a || '%' AND plain LIKE '%' || :b || '%' " +
            "AND plain LIKE '%' || :c || '%' AND plain LIKE '%' || :d || '%' AND plain LIKE '%' || :e || '%' " +
            "AND plain LIKE '%' || :f || '%' ORDER BY changedAt DESC LIMIT :limit",
    )
    suspend fun search(a: String, b: String, c: String, d: String, e: String, f: String, limit: Int): List<Transcript>

    /** Episodes that are queued, new or played and have a feed transcript not saved yet (newest first). */
    @Query(
        "SELECT e.* FROM episodes e WHERE e.transcriptUrl IS NOT NULL AND " +
            "(e.queuePosition IS NOT NULL OR e.inInbox = 1 OR e.played = 1 OR e.positionMs > 0) " +
            "AND NOT EXISTS (SELECT 1 FROM transcripts t WHERE t.episodeId = e.id) " +
            "ORDER BY e.lastPlayedAt DESC, e.pubDate DESC LIMIT :limit",
    )
    suspend fun missingFeedTranscripts(limit: Int): List<Episode>

    @Query("SELECT * FROM transcripts WHERE dirty = 1 LIMIT :limit")
    suspend fun dirty(limit: Int): List<Transcript>

    @Query("SELECT COUNT(*) FROM transcripts WHERE dirty = 1")
    fun observeDirtyCount(): Flow<Int>

    @Query("UPDATE transcripts SET dirty = 0 WHERE episodeId = :episodeId AND changedAt = :changedAt")
    suspend fun markClean(episodeId: String, changedAt: Long)
}

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks WHERE deleted = 0 ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<Bookmark>>

    @Query("SELECT * FROM bookmarks WHERE deleted = 0 ORDER BY createdAt DESC")
    suspend fun getAll(): List<Bookmark>

    @Query("SELECT * FROM bookmarks WHERE episodeId = :episodeId AND deleted = 0 ORDER BY positionMs")
    fun observeForEpisode(episodeId: String): Flow<List<Bookmark>>

    @Query("SELECT * FROM bookmarks WHERE episodeId = :episodeId AND deleted = 0 ORDER BY positionMs")
    suspend fun getForEpisode(episodeId: String): List<Bookmark>

    @Query("SELECT * FROM bookmarks WHERE id = :id")
    suspend fun get(id: String): Bookmark?

    /**
     * Phase 14: bookmarks with no title yet whose episode has a timed transcript on this phone, so a
     * title can be made for them (newest first).
     */
    @Query(
        "SELECT b.* FROM bookmarks b JOIN transcripts t ON t.episodeId = b.episodeId " +
            "WHERE b.deleted = 0 AND (b.title IS NULL OR b.title = '') AND t.timed = 1 " +
            "ORDER BY b.createdAt DESC LIMIT :limit",
    )
    suspend fun untitledWithTranscript(limit: Int): List<Bookmark>

    /** Audiobook bookmarks whose words haven't been transcribed yet, newest first ("book-": see Books). */
    @Query("SELECT * FROM bookmarks WHERE deleted = 0 AND quote IS NULL AND episodeId LIKE 'book-%' ORDER BY createdAt DESC LIMIT :limit")
    suspend fun booksWithoutQuote(limit: Int): List<Bookmark>

    /** Audiobook bookmarks that have their words but no title yet, newest first. */
    @Query(
        "SELECT * FROM bookmarks WHERE deleted = 0 AND episodeId LIKE 'book-%' AND quote IS NOT NULL AND quote != '' " +
            "AND (title IS NULL OR title = '') ORDER BY createdAt DESC LIMIT :limit",
    )
    suspend fun untitledWithQuote(limit: Int): List<Bookmark>

    /**
     * Saves the words of a bookmark, unless it was deleted or its stretch changed while they were being
     * transcribed. Returns the rows changed (0 or 1).
     */
    @Query(
        "UPDATE bookmarks SET quote = :quote, dirty = 1, changedAt = :now " +
            "WHERE id = :id AND deleted = 0 AND startMs = :startMs AND endMs = :endMs",
    )
    suspend fun setQuote(id: String, startMs: Long, endMs: Long, quote: String, now: Long): Int

    /** Phase 14: how many bookmarks of [episodeId] have no title yet. */
    @Query("SELECT COUNT(*) FROM bookmarks WHERE episodeId = :episodeId AND deleted = 0 AND (title IS NULL OR title = '')")
    suspend fun untitledCount(episodeId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(b: Bookmark)

    /** Audiobook sync: this phone's audiobook bookmarks go up the first time the server has room for them. */
    @Query("UPDATE bookmarks SET dirty = 1 WHERE episodeId LIKE 'book-%'")
    suspend fun markBooksDirty()

    /** A part's file could be read again: its bookmarks, held back until then, can go up. */
    @Query("UPDATE bookmarks SET dirty = 1 WHERE episodeId = :episodeId")
    suspend fun markPartDirty(episodeId: String)

    /** Bookmarks made on another phone in a book this one didn't have when they arrived. */
    @Query("SELECT DISTINCT episodeId FROM bookmarks WHERE episodeId LIKE 'bookpart-%'")
    suspend fun waitingForBook(): List<String>

    @Query("UPDATE bookmarks SET episodeId = :episodeId, feedUrl = :feedUrl, audioUrl = :audioUrl, imageUrl = :imageUrl WHERE episodeId = :from")
    suspend fun joinToBook(from: String, episodeId: String, feedUrl: String, audioUrl: String, imageUrl: String?)

    @Query("SELECT * FROM bookmarks WHERE dirty = 1 LIMIT :limit")
    suspend fun dirty(limit: Int): List<Bookmark>

    @Query("SELECT COUNT(*) FROM bookmarks WHERE dirty = 1")
    fun observeDirtyCount(): Flow<Int>

    @Query("UPDATE bookmarks SET dirty = 0 WHERE id = :id AND changedAt = :changedAt")
    suspend fun markClean(id: String, changedAt: Long)

    /** Deletions that have reached the server and are older than [before] can go for good. */
    @Query("DELETE FROM bookmarks WHERE deleted = 1 AND dirty = 0 AND changedAt < :before")
    suspend fun purgeDeleted(before: Long)
}

/** One row for playlist filtering (see [EpisodeDao.observePlaylistRows]). */
data class PlaylistRow(
    val id: String,
    val feedUrl: String,
    val title: String,
    val pubDate: Long,
    val durationMs: Long,
    val positionMs: Long,
    val played: Boolean,
    val downloadState: Int,
    /** Row 36 (D10). */
    val starred: Boolean = false,
)

/** Row 36: what the triage rules ([com.earshot.app.data.TriageEp]) look at, for the shows in New Episodes. */
data class TriageRow(
    val id: String,
    val podcastId: Long,
    val title: String,
    val pubDate: Long,
    val durationMs: Long,
    val feedDurationMs: Long,
    val positionMs: Long,
    val played: Boolean,
    val lastPlayedAt: Long,
    val inInbox: Boolean,
    val queued: Boolean,
    val changedAt: Long,
    val starred: Boolean,
)

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists WHERE deleted = 0 ORDER BY position, name COLLATE NOCASE")
    fun observeAll(): Flow<List<Playlist>>

    @Query("SELECT * FROM playlists WHERE deleted = 0 ORDER BY position, name COLLATE NOCASE")
    suspend fun getAll(): List<Playlist>

    @Query("SELECT * FROM playlists WHERE id = :id")
    suspend fun get(id: String): Playlist?

    @Query("SELECT * FROM playlists WHERE id = :id")
    fun observe(id: String): Flow<Playlist?>

    @Query("SELECT COALESCE(MAX(position), -1) FROM playlists WHERE deleted = 0")
    suspend fun maxPosition(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(p: Playlist)

    @Query("SELECT * FROM playlists WHERE dirty = 1 LIMIT :limit")
    suspend fun dirty(limit: Int): List<Playlist>

    @Query("SELECT COUNT(*) FROM playlists WHERE dirty = 1")
    fun observeDirtyCount(): Flow<Int>

    @Query("UPDATE playlists SET dirty = 0 WHERE id = :id AND changedAt = :changedAt")
    suspend fun markClean(id: String, changedAt: Long)

    @Query("DELETE FROM playlists WHERE deleted = 1 AND dirty = 0 AND changedAt < :before")
    suspend fun purgeDeleted(before: Long)
}

@Dao
interface ListenDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(l: Listen)

    @Query("SELECT * FROM listens WHERE id = :id")
    suspend fun get(id: String): Listen?

    @Query("SELECT * FROM listens WHERE dirty = 1 LIMIT :limit")
    suspend fun dirty(limit: Int): List<Listen>

    @Query("SELECT COUNT(*) FROM listens WHERE dirty = 1")
    fun observeDirtyCount(): Flow<Int>

    @Query("UPDATE listens SET dirty = 0 WHERE id = :id AND changedAt = :changedAt")
    suspend fun markClean(id: String, changedAt: Long)

    @Query("SELECT COUNT(*) FROM listens")
    suspend fun count(): Int

    /** All listening history (phone, car and web), for the Stats page. */
    @Query("SELECT * FROM listens ORDER BY startedAt")
    fun observeAll(): Flow<List<Listen>>

    /** Known episode lengths, for "finished" on the Stats page. */
    @Query("SELECT id, durationMs FROM episodes WHERE durationMs > 0")
    suspend fun episodeLengths(): List<EpisodeLength>

    /**
     * Stretches still marked as in progress (changedAt = 0) when the player was stopped without
     * finishing them (e.g. the app was killed): finish them now so they get uploaded.
     */
    @Query("UPDATE listens SET dirty = 1, changedAt = :now WHERE changedAt = 0")
    suspend fun finishOrphans(now: Long): Int

    /** Row 34 (B1): one episode's stretches, newest first, for the player's History chip. */
    @Query("SELECT * FROM listens WHERE episodeId = :episodeId ORDER BY endedAt DESC LIMIT 200")
    fun observeForEpisode(episodeId: String): Flow<List<Listen>>

    /** Row 34 (D2): length and played state of every episode in the history, for "how far". */
    @Query("SELECT id, durationMs, played FROM episodes WHERE id IN (SELECT DISTINCT episodeId FROM listens)")
    suspend fun historyEpisodes(): List<HistoryEpisodeInfo>
}

/** Row 34 (B2): the phone's jump record. */
@Dao
interface JumpDao {
    @Insert
    suspend fun insert(j: Jump)

    /** One episode's jumps, newest first. */
    @Query("SELECT * FROM jumps WHERE episodeId = :episodeId ORDER BY at DESC LIMIT 200")
    fun observeForEpisode(episodeId: String): Flow<List<Jump>>

    /** Row 39 (J2): one episode's jumps, oldest first. */
    @Query("SELECT * FROM jumps WHERE episodeId = :episodeId ORDER BY at ASC LIMIT 500")
    suspend fun forEpisode(episodeId: String): List<Jump>

    @Query("DELETE FROM jumps WHERE at < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int

    /** Keeps only the newest [keep] rows. */
    @Query("DELETE FROM jumps WHERE id NOT IN (SELECT id FROM jumps ORDER BY at DESC, id DESC LIMIT :keep)")
    suspend fun trimTo(keep: Int): Int

    @Query("SELECT COUNT(*) FROM jumps")
    suspend fun count(): Int
}

@Dao
interface EpisodeAiDao {
    @Query("SELECT * FROM episode_ai WHERE episodeId = :episodeId AND kind = :kind")
    suspend fun get(episodeId: String, kind: String): EpisodeAi?

    @Query("SELECT * FROM episode_ai WHERE episodeId = :episodeId")
    fun observe(episodeId: String): Flow<List<EpisodeAi>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: EpisodeAi)

    /** Audiobook parts only: their results are kept nowhere else, so this is for a file that was replaced. */
    @Query("DELETE FROM episode_ai WHERE episodeId = :episodeId")
    suspend fun deleteAll(episodeId: String)
}

/** An episode's id and length (Stats page). */
data class EpisodeLength(val id: String, val durationMs: Long)

data class HistoryEpisodeInfo(val id: String, val durationMs: Long, val played: Boolean)

/** Row 33 (v14): per-show Names and terms and word fixes. */
@Dao
interface PodcastTermsDao {
    @Query("SELECT * FROM podcast_terms WHERE feedUrl = :feedUrl")
    suspend fun get(feedUrl: String): PodcastTerms?

    @Query("SELECT * FROM podcast_terms WHERE feedUrl = :feedUrl")
    fun observe(feedUrl: String): Flow<PodcastTerms?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(t: PodcastTerms)

    @Query("SELECT * FROM podcast_terms WHERE dirty = 1 LIMIT :limit")
    suspend fun dirty(limit: Int): List<PodcastTerms>

    @Query("SELECT COUNT(*) FROM podcast_terms WHERE dirty = 1")
    fun observeDirtyCount(): Flow<Int>

    @Query("UPDATE podcast_terms SET dirty = 0 WHERE feedUrl = :feedUrl AND changedAt = :changedAt")
    suspend fun markClean(feedUrl: String, changedAt: Long)

    /** The saved transcripts of one show (lower-cased text), to count a word fix across the show. */
    @Query(
        "SELECT t.plain FROM transcripts t JOIN episodes e ON e.id = t.episodeId WHERE e.podcastId = :podcastId " +
            "UNION ALL SELECT b.plain FROM book_texts b JOIN episodes e ON e.id = b.episodeId WHERE e.podcastId = :podcastId",
    )
    suspend fun transcriptTexts(podcastId: Long): List<String>
}

/** v22: which stretch of a part has its text (see [BookText]). */
data class BookTextSpan(val episodeId: String, val startMs: Long, val endMs: Long)

@Dao
interface BookTextDao {
    @Query("SELECT * FROM book_texts WHERE episodeId = :episodeId ORDER BY startMs")
    fun observe(episodeId: String): Flow<List<BookText>>

    @Query("SELECT * FROM book_texts WHERE episodeId = :episodeId ORDER BY startMs")
    suspend fun get(episodeId: String): List<BookText>

    @Query("SELECT episodeId, startMs, endMs FROM book_texts WHERE episodeId = :episodeId ORDER BY startMs")
    suspend fun spans(episodeId: String): List<BookTextSpan>

    @Query(
        "SELECT t.episodeId, t.startMs, t.endMs FROM book_texts t JOIN episodes e ON e.id = t.episodeId " +
            "WHERE e.podcastId = :podcastId ORDER BY t.startMs",
    )
    fun observeSpans(podcastId: Long): Flow<List<BookTextSpan>>

    @Query("SELECT DISTINCT episodeId FROM book_texts")
    fun observeIds(): Flow<List<String>>

    /** Like [TranscriptDao.search]: pieces containing every one of up to 6 terms (unused terms are ""). */
    @Query(
        "SELECT * FROM book_texts WHERE plain LIKE '%' || :a || '%' AND plain LIKE '%' || :b || '%' " +
            "AND plain LIKE '%' || :c || '%' AND plain LIKE '%' || :d || '%' AND plain LIKE '%' || :e || '%' " +
            "AND plain LIKE '%' || :f || '%' ORDER BY episodeId, startMs LIMIT :limit",
    )
    suspend fun search(a: String, b: String, c: String, d: String, e: String, f: String, limit: Int): List<BookText>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(t: BookText)

    @Query("DELETE FROM book_texts WHERE episodeId = :episodeId")
    suspend fun delete(episodeId: String)
}
