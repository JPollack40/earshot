@file:OptIn(ExperimentalMaterial3Api::class)

package com.earshot.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Subject
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.PlaylistRemove
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.earshot.app.data.db.DownloadState
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.playback.NowPlaying
import com.earshot.app.ui.formatDate
import com.earshot.app.ui.formatDuration

@Composable
fun Artwork(url: String?, size: Int, modifier: Modifier = Modifier, corner: Int = 6) {
    AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .size(size.dp)
            .clip(RoundedCornerShape(corner.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    )
}

/**
 * The podcast's name as a link (phase 7): tapping it opens the podcast. Same colour as the rest
 * of the line, underlined so it reads as tappable.
 */
@Composable
fun PodcastLink(
    title: String,
    onOpenPodcast: (() -> Unit)?,
    modifier: Modifier = Modifier,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.labelSmall,
    color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Text(
        title,
        style = style,
        color = color,
        textDecoration = if (onOpenPodcast != null) androidx.compose.ui.text.style.TextDecoration.Underline else null,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.then(
            if (onOpenPodcast != null) Modifier.clickable(onClickLabel = "Open podcast", onClick = onOpenPodcast) else Modifier,
        ),
    )
}

/** Second line under an episode title: "Podcast • Nov 24 • 1h 02m" or "… • 32m left". */
private fun episodeMeta(item: EpisodeWithPodcast, showPodcast: Boolean): String {
    val e = item.episode
    val timeText = when {
        e.played -> "Played"
        e.positionMs > 0 && e.durationMs > 0 -> formatDuration(e.durationMs - e.positionMs) + " left"
        else -> formatDuration(e.durationMs)
    }
    return listOfNotNull(
        "\u2605".takeIf { e.starred }, // row 36 (D10): starred
        item.podcastTitle.takeIf { showPodcast },
        com.earshot.app.data.feed.episodeBadge(e.season, e.episodeNo),
        formatDate(e.pubDate).takeIf { it.isNotEmpty() },
        timeText.takeIf { it.isNotEmpty() },
        // Row 28 (A19): the show replaced the audio and it was downloaded again.
        "Updated audio".takeIf { com.earshot.app.data.feed.AudioReplaced.showLabel(e.audioUpdatedAt, System.currentTimeMillis()) },
    ).joinToString(" • ")
}

/** Compact episode row: about 64dp tall so plenty fit on screen. */
@Composable
fun EpisodeRow(
    item: EpisodeWithPodcast,
    showPodcast: Boolean,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
    /** Extra line under the title, e.g. the part of the show notes a search matched. */
    snippet: String? = null,
    /** Opens the episode's podcast (tapping its artwork or name); null where the row is already on that page. */
    onOpenPodcast: (() -> Unit)? = null,
    /** Row 36: small labels ("Part 2 of 3", "Rerun") and a quiet "why it's here" line. */
    chips: List<String> = emptyList(),
    why: String? = null,
    /** Long-press starts selecting; while [selecting], a tap adds or removes the row. */
    selecting: Boolean = false,
    selected: Boolean = false,
    onSelect: (() -> Unit)? = null,
) {
    val e = item.episode
    val isSelected = selected
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Opaque, so a swipe's coloured background only shows where the row has moved away.
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
            .combinedClickable(
                onClick = if (selecting && onSelect != null) onSelect else onOpen,
                onLongClick = onSelect,
                onLongClickLabel = if (onSelect == null) null else if (selected) "Deselect" else "Select",
            )
            .then(if (selecting) Modifier.semantics { this.selected = isSelected } else Modifier)
            .padding(start = if (leading != null) 0.dp else 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        Artwork(
            item.artworkUrl,
            44,
            modifier = if (onOpenPodcast != null) Modifier.clickable(onClickLabel = "Open podcast", onClick = onOpenPodcast) else Modifier,
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).alpha(if (e.played) 0.5f else 1f)) {
            Text(
                e.title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (showPodcast && onOpenPodcast != null) {
                // The podcast's name is its own tap target; the rest of the line opens the episode.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PodcastLink(item.podcastTitle, onOpenPodcast, Modifier.weight(1f, fill = false))
                    Text(
                        episodeMeta(item, showPodcast = false).let { if (it.isEmpty()) "" else " • $it" },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            } else {
                Text(
                    episodeMeta(item, showPodcast),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (chips.isNotEmpty()) {
                Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    chips.forEach { SmallChip(it) }
                }
            }
            if (why != null) {
                Text(
                    why,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (snippet != null) {
                Text(
                    snippet,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!e.played && e.positionMs > 0 && e.durationMs > 0) {
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { (e.positionMs.toFloat() / e.durationMs).coerceIn(0f, 1f) },
                    modifier = Modifier.width(80.dp).height(2.dp),
                    drawStopIndicator = {},
                    gapSize = 0.dp,
                )
            }
        }
        DownloadButton(item, onDownload)
        IconButton(onClick = onPlay) {
            Icon(
                if (isCurrent && isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (isCurrent && isPlaying) "Pause" else "Play",
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** Row 36: a small outlined label on an episode row ("Part 2 of 3", "Rerun"). */
@Composable
fun SmallChip(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        modifier = Modifier
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 0.dp),
    )
}

/**
 * Row 36 (D8): the episode sheet opened from New Episodes: "3 of 12" with arrows, and, when [advance]
 * is set, Queue and Archive move on to the next episode instead of closing.
 */
class SheetStepper(
    val index: Int,
    val total: Int,
    val onPrev: (() -> Unit)?,
    val onNext: (() -> Unit)?,
    val advance: (() -> Unit)?,
)

@Composable
private fun DownloadButton(item: EpisodeWithPodcast, onDownload: () -> Unit) {
    val e = item.episode
    when (e.downloadState) {
        DownloadState.QUEUED, DownloadState.DOWNLOADING -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            if (e.downloadState == DownloadState.DOWNLOADING && e.downloadProgress > 0) {
                CircularProgressIndicator(progress = { e.downloadProgress / 100f }, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
        DownloadState.DONE -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.DownloadDone, contentDescription = "Downloaded", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
        DownloadState.FAILED -> IconButton(onClick = onDownload) {
            Icon(Icons.Filled.ErrorOutline, contentDescription = "Download failed, tap to retry", tint = MaterialTheme.colorScheme.error)
        }
        else -> IconButton(onClick = onDownload) {
            Icon(Icons.Outlined.Download, contentDescription = "Download", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "Snooze", with the mornings to choose from. */
@Composable
private fun SnoozeButton(onSnooze: (com.earshot.app.data.Snooze.Choice) -> Unit) {
    var open by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        OutlinedButton(onClick = { open = true }) {
            Icon(Icons.Filled.Snooze, null, Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("Snooze")
        }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (c in com.earshot.app.data.Snooze.choices(System.currentTimeMillis())) {
                androidx.compose.material3.DropdownMenuItem(text = { Text(c.label) }, onClick = { open = false; onSnooze(c) })
            }
        }
    }
}

/** Bottom sheet with full show notes and actions for one episode. */
@Composable
fun EpisodeSheet(
    item: EpisodeWithPodcast,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onDeleteDownload: () -> Unit,
    onTogglePlayed: () -> Unit,
    onQueueNext: () -> Unit,
    onQueueLast: () -> Unit,
    onRemoveFromQueue: () -> Unit,
    onArchive: () -> Unit,
    hasTranscript: Boolean = false,
    transcribing: Boolean = false,
    bookmarkCount: Int = 0,
    onTranscript: () -> Unit = {},
    onTranscribe: () -> Unit = {},
    onOpenPodcast: (() -> Unit)? = null,
    /** Phase 7b: shown only on podcast pages, and only when there's something to mark. */
    onMarkOlder: (() -> Unit)? = null,
    onMarkNewer: (() -> Unit)? = null,
    /** Phase 13: shown for queued episodes. */
    onMoveToTop: (() -> Unit)? = null,
    onMoveToBottom: (() -> Unit)? = null,
    /** Phase 16: a tapped timestamp in the show notes ("12:34", "1:02:03") plays from there. */
    onTimestamp: ((Long) -> Unit)? = null,
    /** Row 33b: Send to a friend (or make a link). */
    onSend: (() -> Unit)? = null,
    /** Row 33b: follow one of the episode's people (podcast:person). */
    onFollowPerson: ((String) -> Unit)? = null,
    /** Row 36 (D10): star or unstar. */
    onToggleStar: (() -> Unit)? = null,
    /** Row 36 (D11, D12): part and rerun details for this episode. */
    notes: com.earshot.app.ui.EpisodeNotes? = null,
    onQueueEarlierParts: (() -> Unit)? = null,
    /** Row 36 (D8). */
    stepper: SheetStepper? = null,
    /** Shown for New Episodes: out of the list until the given number of mornings from now. */
    onSnooze: ((com.earshot.app.data.Snooze.Choice) -> Unit)? = null,
    /** Phase 19 (A7): plays only the key passages; null for audiobooks. */
    onHighlights: (() -> Unit)? = null,
    makingHighlights: Boolean = false,
    highlightsError: String? = null,
) {
    val e = item.episode
    // After Queue / Archive: the next episode (D8), else close.
    val afterTriage: () -> Unit = stepper?.advance ?: onDismiss
    val linkColor = MaterialTheme.colorScheme.primary
    val showNotes = remember(e.description, onTimestamp != null) {
        val html = AnnotatedString.fromHtml(e.description)
        if (onTimestamp == null) html else com.earshot.app.ui.linkTimestamps(html, e.durationMs, linkColor) { ms -> onDismiss(); onTimestamp(ms) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        // A new episode (D8 moved on) starts at the top.
        val scroll = remember(e.id) { androidx.compose.foundation.ScrollState(0) }
        Column(
            Modifier
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            if (stepper != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${stepper.index + 1} of ${stepper.total}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { stepper.onPrev?.invoke() }, enabled = stepper.onPrev != null) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous episode")
                    }
                    IconButton(onClick = { stepper.onNext?.invoke() }, enabled = stepper.onNext != null) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next episode")
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val open = onOpenPodcast?.let { { onDismiss(); it() } }
                Artwork(
                    item.artworkUrl,
                    56,
                    modifier = if (open != null) Modifier.clickable(onClickLabel = "Open podcast", onClick = open) else Modifier,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(e.title, style = MaterialTheme.typography.titleMedium)
                    if (open != null) {
                        PodcastLink(item.podcastTitle, open, style = MaterialTheme.typography.labelMedium)
                    }
                    Text(
                        episodeMeta(item, showPodcast = open == null),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // Row 36: "Part 2 of 3", "Rerun · You played the original on Mar 3".
                    if (notes != null && notes.chips.isNotEmpty()) {
                        Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            notes.chips.forEach { SmallChip(it) }
                            notes.rerunNote?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    // podcast:person on the episode (guests and hosts), phase 10.
                    val people = remember(e.personsJson) { com.earshot.app.data.feed.Persons.parse(e.personsJson) }
                    if (people.isNotEmpty()) {
                        Text(
                            com.earshot.app.data.feed.Persons.summary(people),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // Row 33b: follow a host or guest; their new episodes on other shows reach Friends and alerts.
                    if (onFollowPerson != null && people.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            people.map { it.name }.distinct().take(4).forEach { name ->
                                Text(
                                    "Follow $name",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clickable(onClickLabel = "Follow $name") { onFollowPerson(name) }.padding(vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { onPlay(); onDismiss() }) {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Play")
                }
                if (e.downloadState == DownloadState.DONE) {
                    OutlinedButton(onClick = onDeleteDownload) {
                        Icon(Icons.Filled.Delete, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Remove download")
                    }
                } else if (e.downloadState == DownloadState.NONE || e.downloadState == DownloadState.FAILED) {
                    OutlinedButton(onClick = onDownload) {
                        Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Download")
                    }
                }
                OutlinedButton(onClick = onTogglePlayed) {
                    Icon(if (e.played) Icons.Outlined.RadioButtonUnchecked else Icons.Filled.CheckCircle, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (e.played) "Unplayed" else "Played")
                }
                if (onSend != null) {
                    OutlinedButton(onClick = onSend) {
                        Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Send to a friend")
                    }
                }
                if (onToggleStar != null) {
                    OutlinedButton(onClick = onToggleStar) {
                        Icon(if (e.starred) Icons.Filled.Star else Icons.Outlined.StarOutline, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (e.starred) "Starred" else "Star")
                    }
                }
            }
            if (onQueueEarlierParts != null && notes?.partButton != null) {
                Spacer(Modifier.height(4.dp))
                OutlinedButton(onClick = { onQueueEarlierParts(); afterTriage() }) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(notes.partButton)
                }
            }
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (e.queuePosition != null && onMoveToTop != null && onMoveToBottom != null) {
                    // Phase 13: already queued: move it within the queue.
                    OutlinedButton(onClick = { onMoveToTop(); onDismiss() }) {
                        Icon(Icons.Filled.VerticalAlignTop, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Move to top")
                    }
                    OutlinedButton(onClick = { onMoveToBottom(); onDismiss() }) {
                        Icon(Icons.Filled.VerticalAlignBottom, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Move to bottom")
                    }
                } else {
                    OutlinedButton(onClick = { onQueueNext(); afterTriage() }) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Play next")
                    }
                }
                if (e.queuePosition != null) {
                    OutlinedButton(onClick = { onRemoveFromQueue(); onDismiss() }) {
                        Icon(Icons.Filled.PlaylistRemove, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Remove from queue")
                    }
                } else {
                    OutlinedButton(onClick = { onQueueLast(); afterTriage() }) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Play last")
                    }
                }
                if (e.inInbox) {
                    OutlinedButton(onClick = { onArchive(); afterTriage() }) {
                        Icon(Icons.Filled.Archive, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Archive")
                    }
                    if (onSnooze != null) SnoozeButton { onSnooze(it); afterTriage() }
                }
            }
            if (onMarkOlder != null || onMarkNewer != null) {
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // The list is newest first, so newer episodes are above this one and older below.
                    if (onMarkNewer != null) {
                        OutlinedButton(onClick = onMarkNewer) {
                            Icon(Icons.Filled.DoneAll, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Mark newer played")
                        }
                    }
                    if (onMarkOlder != null) {
                        OutlinedButton(onClick = onMarkOlder) {
                            Icon(Icons.Filled.DoneAll, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Mark older played")
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onTranscript(); onDismiss() }) {
                    Icon(Icons.AutoMirrored.Outlined.Subject, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        when {
                            transcribing -> "Transcribing…"
                            bookmarkCount > 0 -> "Transcript · $bookmarkCount bookmark${if (bookmarkCount == 1) "" else "s"}"
                            hasTranscript || e.transcriptUrl != null -> "Transcript"
                            else -> "No transcript"
                        },
                    )
                }
                // Cloud transcription only when asked, and only when the feed has no transcript of its own.
                if (!hasTranscript && e.transcriptUrl == null && !transcribing) {
                    OutlinedButton(onClick = { onTranscribe(); onDismiss() }) {
                        Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Transcribe")
                    }
                }
                if (onHighlights != null) {
                    OutlinedButton(onClick = onHighlights, enabled = !makingHighlights) {
                        Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (makingHighlights) "Picking highlights…" else "Play highlights")
                    }
                }
            }
            highlightsError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))
            Text(showNotes, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Slim now-playing bar above the system nav bar. */
@Composable
fun MiniPlayer(now: NowPlaying, onOpen: () -> Unit, onTogglePlay: () -> Unit, onOpenPodcast: (() -> Unit)? = null) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 2.dp) {
        Column(Modifier.navigationBarsPadding()) {
            LinearProgressIndicator(
                progress = { if (now.durationMs > 0) (now.positionMs.toFloat() / now.durationMs).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                drawStopIndicator = {},
                gapSize = 0.dp,
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpen)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(
                    now.artworkUrl,
                    40,
                    modifier = if (onOpenPodcast != null) Modifier.clickable(onClickLabel = "Open podcast", onClick = onOpenPodcast) else Modifier,
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(now.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PodcastLink(now.podcastTitle, onOpenPodcast, modifier = Modifier.weight(1f, fill = false))
                        // Phase 16: time left at this speed, or "Buffering…".
                        val status = com.earshot.app.ui.miniPlayerStatus(now.isBuffering, now.positionMs, now.durationMs, now.speed)
                        if (status.isNotEmpty()) {
                            Text(
                                " · $status",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (now.isBuffering) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                } else {
                    IconButton(onClick = onTogglePlay) {
                        Icon(
                            if (now.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (now.isPlaying) "Pause" else "Play",
                        )
                    }
                }
            }
        }
    }
}
