package com.earshot.app.playback

import androidx.core.net.toUri
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import com.earshot.app.data.db.DownloadState
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.db.Playlist
import com.earshot.app.data.db.Podcast
import java.io.File
import java.util.Calendar

/** Builds the MediaItems the player, the notification and Android Auto see. */
@OptIn(UnstableApi::class)
object EpisodeMedia {
    // Browse-tree ids for Android Auto. Episode ids are hex hashes, so they can't clash with these.
    const val ROOT = "root"
    const val QUEUE = "queue"
    const val INBOX = "inbox"
    const val PODCASTS = "podcasts"
    const val PODCAST_PREFIX = "podcast:"
    /** Smart playlists (phase 7): the car's Playlists tab, and each playlist ("playlist:<id>"). */
    const val PLAYLISTS = "playlists"
    const val PLAYLIST_PREFIX = "playlist:"
    /** "More from <podcast>" at the top of the Queue tab: the loaded episode's podcast. */
    const val MORE_FROM_PREFIX = "morefrom:"
    /** The speed list (a folder at the top of the Queue tab), and its entries ("speed:1.5"). */
    const val SPEED = "speed"
    const val SPEED_PREFIX = "speed:"
    /** The loaded episode's chapters (a folder at the top of the Queue tab), and each one ("chapter:<startMs>"). */
    const val CHAPTERS = "chapters"
    const val CHAPTER_PREFIX = "chapter:"
    /** Phase 13: "Continue listening" (a folder in the Queue tab): started, unfinished, not queued. */
    const val CONTINUE = "continue"
    /** Row 26 (A6): set in an item's metadata extras when its address is an HLS playlist. */
    const val EXTRA_UNSUPPORTED = "earshot.unsupported"

    /**
     * A playable episode, from its download when there is one. Android Auto shows its progress
     * (unplayed, partly played with a bar, played) and whether it's downloaded. [group] puts it
     * under a heading in the list (items with the same heading must be next to each other).
     * [row] is true for browse and search rows (row 37 C2: "The Daily · 42 min left" under the
     * title); false for the player's own items, whose subtitle stays the show's name because that
     * is what the playing screen shows (and what C1 links to the podcast).
     */
    fun item(item: EpisodeWithPodcast, group: String? = null, row: Boolean = false): MediaItem {
        val e = item.episode
        val localFile = e.localPath?.let { File(it) }?.takeIf { it.exists() }
        val uri: Uri = localFile?.let { Uri.fromFile(it) } ?: e.audioUrl.toUri()

        val extras = Bundle()
        val status = when {
            e.played -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED
            e.positionMs > 0 -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED
            else -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED
        }
        extras.putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, status)
        if (status == MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED && e.durationMs > 0) {
            val done = (e.positionMs.toDouble() / e.durationMs).coerceIn(0.0, 1.0)
            extras.putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, done)
        }
        val download = when {
            localFile != null -> MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADED
            e.downloadState == DownloadState.QUEUED || e.downloadState == DownloadState.DOWNLOADING ->
                MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADING
            else -> MediaConstants.EXTRAS_VALUE_STATUS_NOT_DOWNLOADED
        }
        extras.putLong(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS, download)
        if (group != null) extras.putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, group)
        // Row 26 (A6): an HLS playlist. Media3 would throw while building the playlist (its HLS module
        // isn't in the build), so it is handed over as plain audio: it then fails as an ordinary
        // playback error, which the service shows as "not supported" (it checks this flag).
        val unsupported = localFile == null && !MediaSupport.canPlay(e.audioUrl, e.mimeType)
        if (unsupported) extras.putBoolean(EXTRA_UNSUPPORTED, true)
        addPodcastLink(extras, e.podcastId)

        val metadata = MediaMetadata.Builder()
            .setTitle(e.title)
            .setArtist(item.podcastTitle)
            .setAlbumTitle(item.podcastTitle)
        setSubtitle(metadata, item, row)

        return MediaItem.Builder()
            .setMediaId(e.id)
            .setUri(uri)
            .apply { if (unsupported) setMimeType(MimeTypes.AUDIO_MPEG) }
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                metadata
                    .setArtworkUri(item.artworkUrl?.toUri())
                    .setDurationMs(e.durationMs.takeIf { it > 0 })
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    /**
     * Row 37 C1: the subtitle (the podcast's name) links to the podcast's episode list, which
     * onGetItem resolves ("podcast:<id>"). Android Auto: "If the car supports this feature, users
     * can tap the link to browse to that content" (developer.android.com/training/cars/media/enable-playback).
     */
    private fun addPodcastLink(extras: Bundle, podcastId: Long) {
        if (!CarRows.SUBTITLE_LINK) return
        extras.putString(CarRows.KEY_SUBTITLE_LINK_MEDIA_ID, PODCAST_PREFIX + podcastId)
    }

    /**
     * The subtitle. The link (C1) needs it set explicitly. Rows (C2) get the show plus the time:
     * Media3 only hands a browse row its subtitle when a display title is set (otherwise the row's
     * second line is the artist), so rows set both.
     */
    private fun setSubtitle(b: MediaMetadata.Builder, item: EpisodeWithPodcast, row: Boolean) {
        val e = item.episode
        if (row && CarRows.ROW_TIME_LEFT) {
            b.setDisplayTitle(e.title)
            b.setSubtitle(CarRows.rowSubtitle(item.podcastTitle, e.durationMs, e.positionMs, e.played))
        } else if (CarRows.SUBTITLE_LINK) {
            b.setSubtitle(item.podcastTitle)
        }
    }

    /** Episodes newest first, under date headings: Today, Yesterday, This week, This month, Older. */
    fun itemsByDate(items: List<EpisodeWithPodcast>, now: Long = System.currentTimeMillis()): List<MediaItem> {
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val today = cal.timeInMillis
        val yesterday = today - 86_400_000L
        val week = today - 6 * 86_400_000L
        val month = today - 29 * 86_400_000L
        return items.map {
            val t = it.episode.pubDate
            val group = when {
                t >= today -> "Today"
                t >= yesterday -> "Yesterday"
                t >= week -> "This week"
                t >= month -> "This month"
                else -> "Older"
            }
            item(it, group, row = true)
        }
    }

    /** Where to start: the saved position, unless the episode is finished (or nearly). */
    fun startPosition(item: EpisodeWithPodcast): Long {
        val e = item.episode
        val nearEnd = e.durationMs > 0 && e.positionMs > e.durationMs - 5_000
        return if (e.played || nearEnd) 0L else e.positionMs
    }

    /**
     * A folder. [icon] is shown when the folder is a tab at the top of Android Auto. [childStyle]
     * sets how its contents are shown: as a list or as a grid of artwork.
     */
    fun folder(
        id: String,
        title: String,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        icon: Uri? = null,
        childStyle: Int? = null,
    ): MediaItem {
        val extras = Bundle()
        if (childStyle != null) {
            extras.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, childStyle)
            extras.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, childStyle)
        }
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtworkUri(icon)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(mediaType)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    /** [group]: a heading, used in search results (row 37 C6: "Podcasts" above the shows). */
    fun podcastFolder(p: Podcast, group: String? = null): MediaItem {
        // A podcast's episodes are a list; the podcast itself is a tile in the Podcasts grid.
        val extras = Bundle()
        extras.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        if (group != null) extras.putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, group)
        return MediaItem.Builder()
            .setMediaId(PODCAST_PREFIX + p.id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(p.title)
                    .setArtist(p.author.ifBlank { null })
                    .setArtworkUri(p.imageUrl?.toUri())
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    /** A smart playlist in the car's Playlists tab; its episodes are a list. */
    fun playlistFolder(p: Playlist, icon: Uri): MediaItem {
        val extras = Bundle()
        extras.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        return MediaItem.Builder()
            .setMediaId(PLAYLIST_PREFIX + p.id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(p.name)
                    .setArtworkUri(icon)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    /**
     * "More from <podcast>" (phase 7): the nearest the car gets to tapping the podcast's name, since
     * Android Auto's playing screen can't open a page. Opens that podcast's episodes.
     */
    fun moreFromFolder(p: Podcast): MediaItem {
        val extras = Bundle()
        extras.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        return MediaItem.Builder()
            .setMediaId(MORE_FROM_PREFIX + p.id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("More from ${p.title}")
                    .setSubtitle("The playing episode's podcast")
                    .setArtworkUri(p.imageUrl?.toUri())
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    /** "Continue listening (3)", a folder of started, unfinished episodes that aren't queued (phase 13). */
    fun continueFolder(count: Int, newest: String?, icon: Uri): MediaItem {
        val extras = Bundle()
        extras.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        return MediaItem.Builder()
            .setMediaId(CONTINUE)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Continue listening ($count)")
                    .setSubtitle(newest ?: "Started episodes that aren't queued")
                    .setArtworkUri(icon)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    /** "Playback speed: 1.3x", a folder holding [speedChoice]s. */
    fun speedFolder(current: Float, icon: Uri): MediaItem =
        MediaItem.Builder()
            .setMediaId(SPEED)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Playback speed: ${PlayerButtons.speedLabel(current)}")
                    .setSubtitle("Tap to pick a speed")
                    .setArtworkUri(icon)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build(),
            )
            .build()

    /** One speed in the list. Tapping it sets the speed and goes back to the playing screen. */
    fun speedChoice(speed: Float, current: Boolean, icon: Uri): MediaItem =
        MediaItem.Builder()
            .setMediaId(SPEED_PREFIX + speed)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(PlayerButtons.speedLabel(speed) + if (current) "  (current)" else "")
                    .setArtworkUri(icon)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MIXED)
                    .build(),
            )
            .build()

    /** "Chapters (12)", a folder holding [chapterChoice]s for the loaded episode. */
    fun chaptersFolder(count: Int, current: String?, icon: Uri): MediaItem =
        MediaItem.Builder()
            .setMediaId(CHAPTERS)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Chapters ($count)")
                    .setSubtitle(current?.let { "Now: $it" } ?: "Tap to jump to a chapter")
                    .setArtworkUri(icon)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build(),
            )
            .build()

    /** One chapter. Tapping it jumps there in the loaded episode and goes back to the playing screen. */
    fun chapterChoice(startMs: Long, title: String, current: Boolean, icon: Uri): MediaItem {
        val s = startMs / 1000
        val time = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        return MediaItem.Builder()
            .setMediaId(CHAPTER_PREFIX + startMs)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title + if (current) "  (playing)" else "")
                    .setSubtitle(time)
                    .setArtworkUri(icon)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MIXED)
                    .build(),
            )
            .build()
    }
}
