package com.earshot.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.PlaylistRemove
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import com.earshot.app.data.Settings
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.db.DownloadState
import com.earshot.app.data.Triage
import com.earshot.app.data.TriageEp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.DisposableEffect
import com.earshot.app.ui.AppViewModel
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * Inbox: new episodes waiting to be triaged. Swipe right to add to the end of the queue,
 * swipe left to archive. The episode sheet has "Play next" for putting one at the front.
 *
 * Row 36: date headings and a "New since Tue 18:40 · 7" line (D7); the sheet moves on to the next
 * episode after Queue or Archive (D8); by date or by show, with quick filters whose line always says
 * what they hide (D6); "Part 2 of 3" and "Rerun" labels (D11, D12); a quiet "why it's here" line (D13).
 */
@Composable
fun InboxList(vm: AppViewModel, modifier: Modifier = Modifier) {
    val inbox by vm.inbox.collectAsStateWithLifecycle()
    val swipes by vm.inboxSwipes.collectAsStateWithLifecycle()
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val view by vm.inboxView.collectAsStateWithLifecycle()
    val notes by vm.inboxNotes.collectAsStateWithLifecycle()
    val whyOn by vm.whyHereOn.collectAsStateWithLifecycle()
    val autoAdvance by vm.autoAdvance.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    var openId by remember { mutableStateOf<String?>(null) }
    // D7: read when the tab opens and kept while she is here; moved on only when she leaves it.
    val lastLooked = remember { vm.inboxLastLooked() }
    DisposableEffect(Unit) { onDispose { vm.markInboxLooked() } }
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    val snoozed by vm.snoozed.collectAsStateWithLifecycle()
    var snoozedOpen by remember { mutableStateOf(false) }

    if (inbox.isEmpty()) {
        androidx.compose.foundation.layout.Column(modifier) {
            ForYouRow(vm)
            EmptyMessage("All caught up", "New episodes from your podcasts show up here. Swipe right to queue, left to archive.", Modifier.weight(1f))
            LazyColumn(Modifier.heightIn(max = 280.dp)) { snoozedSection(snoozed, snoozedOpen, { snoozedOpen = !snoozedOpen }, vm::wake) }
        }
        return
    }
    val pinnedIds = remember(library) { library.filter { it.podcast.pinned }.map { it.podcast.id }.toSet() }
    val byId = remember(inbox) { inbox.associateBy { it.episode.id } }
    val triage = remember(inbox, pinnedIds) {
        inbox.map {
            val e = it.episode
            TriageEp(
                id = e.id,
                show = e.podcastId.toString(),
                showTitle = it.podcastTitle,
                title = e.title,
                pubDate = maxOf(e.pubDate, e.returnedAt), // back from a snooze: listed as new that day
                durationMs = if (e.feedDurationMs > 0) e.feedDurationMs else e.durationMs,
                downloaded = e.downloadState == DownloadState.DONE,
                pinned = e.podcastId in pinnedIds,
            )
        }
    }
    val filtered = remember(triage, view) { Triage.inboxFilter(triage, view.pinned, view.short, view.downloaded) }
    val todayStart = remember { startOfToday() }
    val entries = remember(filtered, lastLooked, todayStart) { Triage.inboxEntries(filtered.shown, todayStart, lastLooked) }
    val groups = remember(filtered) { Triage.groupByShow(filtered.shown) }
    // The order on screen, for the sheet's "3 of 12" and moving on.
    val shownIds = if (view.byShow) groups.flatMap { g -> g.episodes.map { it.id } } else entries.mapNotNull { (it as? Triage.Entry.Item)?.ep?.id }
    val filtering = view.pinned || view.short || view.downloaded
    // Long-press selects; only episodes on screen count, so a filter never acts on what it hides.
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    val picked = remember(selectedIds, shownIds, byId) { shownIds.filter { it in selectedIds }.mapNotNull { byId[it] } }
    val selecting = picked.isNotEmpty()

    @Composable
    fun InboxRow(item: EpisodeWithPodcast) {
        val isCurrent = now.episodeId == item.episode.id
        // Phase 22: which way does what is a setting (Settings > New Episodes swipes).
        val right = if (swipes.first == Settings.SWIPE_QUEUE_NEXT) {
            SwipeAction(Icons.AutoMirrored.Filled.PlaylistAdd, "Play next", MaterialTheme.colorScheme.primaryContainer) { vm.queueNext(item) }
        } else {
            SwipeAction(Icons.AutoMirrored.Filled.PlaylistAdd, "Queue", MaterialTheme.colorScheme.primaryContainer) { vm.queueLast(item) }
        }
        val left = if (swipes.second == Settings.SWIPE_MARK_PLAYED) {
            SwipeAction(Icons.Filled.Archive, "Mark played", MaterialTheme.colorScheme.surfaceContainerHighest) { vm.setPlayed(item, true) }
        } else {
            SwipeAction(Icons.Filled.Archive, "Archive", MaterialTheme.colorScheme.surfaceContainerHighest) { vm.archive(item) }
        }
        val n = notes[item.episode.id]
        SwipeRow(startToEnd = right.takeIf { !selecting }, endToStart = left.takeIf { !selecting }) {
            EpisodeRow(
                item = item,
                showPodcast = true,
                isCurrent = isCurrent,
                isPlaying = now.isPlaying,
                onOpen = { openId = item.episode.id },
                onPlay = { if (isCurrent) vm.player.togglePlay() else vm.play(item) },
                onDownload = { vm.download(item) },
                onOpenPodcast = if (selecting) null else ({ vm.openPodcastPage(item.episode.podcastId) }),
                chips = n?.chips.orEmpty(),
                why = n?.why?.takeIf { whyOn },
                selecting = selecting,
                selected = item.episode.id in selectedIds,
                onSelect = { selectedIds = toggled(selectedIds, item.episode.id) },
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
    }

    Column(modifier) {
        if (picked.isNotEmpty()) SelectionBar(vm, shownIds.mapNotNull { byId[it] }, picked) { selectedIds = it }
        LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = 8.dp)) {
            item(key = "foryou") { ForYouRow(vm) }
            item(key = "header") {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${inbox.size} new · swipe right to ${if (swipes.first == Settings.SWIPE_QUEUE_NEXT) "play next" else "queue"}, left to ${if (swipes.second == Settings.SWIPE_MARK_PLAYED) "mark played" else "archive"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (filtering) {
                        // Only what is shown: the filters never act on what they hide.
                        TextButton(onClick = { vm.archiveMany(filtered.shown.map { it.id }) }, enabled = filtered.shown.isNotEmpty()) { Text("Archive shown") }
                    } else {
                        TextButton(onClick = vm::archiveInbox) { Text("Archive all") }
                    }
                }
                // D6: view and quick filters.
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(selected = view.byShow, onClick = { vm.setInboxView(view.copy(byShow = !view.byShow)) }, label = { Text("By show") })
                    FilterChip(selected = view.pinned, onClick = { vm.setInboxView(view.copy(pinned = !view.pinned)) }, label = { Text("Pinned") })
                    FilterChip(selected = view.short, onClick = { vm.setInboxView(view.copy(short = !view.short)) }, label = { Text("Short") })
                    FilterChip(selected = view.downloaded, onClick = { vm.setInboxView(view.copy(downloaded = !view.downloaded)) }, label = { Text("Downloaded") })
                }
                if (filtered.text.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            filtered.text,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { vm.setInboxView(view.copy(pinned = false, short = false, downloaded = false)) }) { Text("Show all") }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
            }
            if (!view.byShow) {
                items(entries, key = {
                    when (it) {
                        is Triage.Entry.Heading -> "h:" + it.label
                        is Triage.Entry.NewLine -> "new-since"
                        is Triage.Entry.Item -> it.ep.id
                    }
                }) { entry ->
                    when (entry) {
                        is Triage.Entry.Heading -> Text(
                            entry.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 2.dp),
                        )
                        is Triage.Entry.NewLine -> Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), thickness = 0.5.dp)
                            Text(
                                "New since ${sinceLabel(lastLooked)} · ${entry.count}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                            HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), thickness = 0.5.dp)
                        }
                        is Triage.Entry.Item -> byId[entry.ep.id]?.let { InboxRow(it) }
                    }
                }
            } else {
                for (g in groups) {
                    item(key = "g:" + g.show) {
                        val open = g.show in expanded
                        val first = byId[g.newest.id]
                        Row(
                            Modifier.fillMaxWidth().clickable { expanded = if (open) expanded - g.show else expanded + g.show }
                                .padding(start = 12.dp, end = 4.dp, top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Artwork(first?.artworkUrl, 36)
                            Spacer(Modifier.size(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(g.showTitle, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                Text(
                                    "${g.episodes.size} new · newest ${com.earshot.app.ui.formatDate(g.newest.pubDate)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = if (open) "Hide episodes" else "Show episodes",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(Modifier.fillMaxWidth().padding(start = 52.dp), horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                            // Oldest first, so a show's episodes play in order.
                            TextButton(onClick = { vm.queueAllLast(g.episodes.reversed().map { it.id }) }) { Text("Queue all") }
                            TextButton(onClick = { vm.archiveMany(g.episodes.map { it.id }) }) { Text("Archive all") }
                            if (g.episodes.size > 1) TextButton(onClick = { vm.archiveMany(g.allButNewest) }) { Text("Keep newest") }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
                    }
                    if (g.show in expanded) {
                        items(g.episodes, key = { it.id }) { ep -> byId[ep.id]?.let { InboxRow(it) } }
                    }
                }
            }
            snoozedSection(snoozed, snoozedOpen, { snoozedOpen = !snoozedOpen }, vm::wake)
        }
    }
    val openItem = openId?.let { byId[it] }
    val index = openId?.let { shownIds.indexOf(it) } ?: -1
    EpisodeSheetFor(
        vm,
        openItem,
        notes = openId?.let { notes[it] },
        stepper = if (openItem != null && index >= 0) {
            SheetStepper(
                index = index,
                total = shownIds.size,
                onPrev = shownIds.getOrNull(index - 1)?.let { id -> { openId = id } },
                onNext = shownIds.getOrNull(index + 1)?.let { id -> { openId = id } },
                advance = if (autoAdvance) ({ openId = Triage.advanceTarget(shownIds, openItem.episode.id) }) else null,
            )
        } else null,
    ) { openId = null }
}

/** Snoozed episodes, closed until tapped, at the end of New Episodes. */
private fun androidx.compose.foundation.lazy.LazyListScope.snoozedSection(
    snoozed: List<EpisodeWithPodcast>,
    open: Boolean,
    onToggle: () -> Unit,
    onWake: (EpisodeWithPodcast) -> Unit,
) {
    if (snoozed.isEmpty()) return
    item(key = "snoozed") {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Snoozed (${snoozed.size})", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Icon(
                if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = if (open) "Hide snoozed episodes" else "Show snoozed episodes",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (open) {
        items(snoozed, key = { "z:" + it.episode.id }) { item ->
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Artwork(item.artworkUrl, 36)
                Spacer(Modifier.size(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.episode.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                    Text(
                        "${item.podcastTitle} · back ${com.earshot.app.ui.formatDate(item.episode.snoozedUntil)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                TextButton(onClick = { onWake(item) }) { Text("Bring back") }
            }
        }
    }
}

/** Local midnight today. */
private fun startOfToday(): Long = java.util.Calendar.getInstance().apply {
    set(java.util.Calendar.HOUR_OF_DAY, 0)
    set(java.util.Calendar.MINUTE, 0)
    set(java.util.Calendar.SECOND, 0)
    set(java.util.Calendar.MILLISECOND, 0)
}.timeInMillis

/** "Tue 18:40" within the week, else "Nov 12 18:40". */
private fun sinceLabel(at: Long): String {
    val pattern = if (System.currentTimeMillis() - at < 6 * Triage.DAY_MS) "EEE HH:mm" else "MMM d HH:mm"
    return java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault()).format(java.util.Date(at))
}

/**
 * Row 33b: one compact row at the top of New Episodes: what friends sent, topic alert matches and new episodes
 * of people you follow, with the count of new ones. Opens Friends and alerts.
 */
@Composable
private fun ForYouRow(vm: AppViewModel) {
    val m = vm.forYou
    androidx.compose.runtime.LaunchedEffect(Unit) { m.load() }
    val n = m.newCount
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Open Friends and alerts") { vm.navigate(com.earshot.app.ui.Screen.ForYou) }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Friends and alerts", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        Text(
            if (n > 0) "$n new" else "Sent to you, topics, people",
            style = MaterialTheme.typography.labelSmall,
            color = if (n > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
}

/**
 * The queue, top plays first. Drag the handle to reorder, swipe left to remove.
 * Whatever you play moves to the top; when it finishes the next one starts.
 */
@Composable
fun QueueList(vm: AppViewModel, modifier: Modifier = Modifier) {
    val queue by vm.queue.collectAsStateWithLifecycle()
    val continuing by vm.continueListening.collectAsStateWithLifecycle()
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    var openId by remember { mutableStateOf<String?>(null) }
    var showAllContinue by remember { mutableStateOf(false) }
    var sortOpen by remember { mutableStateOf(false) }
    // Row 36 (D14): more than three-quarters heard, untouched for three days.
    val letGo by vm.looseEndsLetGo.collectAsStateWithLifecycle()
    val looseEnds = remember(continuing, letGo) {
        val ids = Triage.looseEnds(
            continuing.map { TriageEp(it.episode.id, durationMs = it.episode.durationMs, positionMs = it.episode.positionMs, lastPlayedAt = it.episode.lastPlayedAt) },
            System.currentTimeMillis(),
            letGo,
        ).map { it.id }
        // A few at most; any others stay in the list below.
        ids.mapNotNull { id -> continuing.firstOrNull { it.episode.id == id } }.take(3)
    }
    val otherContinuing = remember(continuing, looseEnds) { continuing.filter { c -> looseEnds.none { it.episode.id == c.episode.id } } }

    // Local copy so a drag moves rows instantly; saved to the database when the drag ends.
    var local by remember { mutableStateOf(queue) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(queue) { if (!dragging) local = queue }

    if (local.isEmpty() && continuing.isEmpty()) {
        EmptyMessage(
            "Queue is empty",
            "Swipe right on a new episode, or use Play next / Play last in any episode's details.",
            modifier,
        )
        return
    }

    val listState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        val list = local.toMutableList()
        val fromIndex = list.indexOfFirst { it.episode.id == from.key }
        val toIndex = list.indexOfFirst { it.episode.id == to.key }
        if (fromIndex >= 0 && toIndex >= 0) {
            list.add(toIndex, list.removeAt(fromIndex))
            local = list
        }
    }

    // Phase 16: time left in the queue at each show's speed, and when it would be done.
    val library by vm.library.collectAsStateWithLifecycle()
    val defaults by vm.playbackDefaults.collectAsStateWithLifecycle()
    val speeds = remember(library) { library.associate { it.podcast.id to it.podcast.speed } }
    val timeLabel = com.earshot.app.ui.queueTimeLabel(
        com.earshot.app.ui.queueTimeLeftMs(local, { id -> speeds[id] ?: defaults.speed }, now.episodeId, now.positionMs),
    )

    @Composable
    fun SortButton() {
        // D5: one-shot sorts, with Undo.
        if (local.size > 1) TextButton(onClick = { sortOpen = true }) { Text("Sort") }
    }

    LazyColumn(modifier = modifier, state = listState, contentPadding = PaddingValues(bottom = 8.dp)) {
        if (continuing.isEmpty() && local.isNotEmpty()) {
            item(key = "queue-time") {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Queue · ${local.size}" + if (timeLabel.isNotEmpty()) " · $timeLabel" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(top = 8.dp, bottom = 4.dp),
                    )
                    SortButton()
                }
            }
        }
        // Phase 13: Continue listening (started, unfinished, not queued).
        if (continuing.isNotEmpty()) {
            item(key = "continue-header") {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Continue listening · ${continuing.size}",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    if (otherContinuing.size > 3) {
                        TextButton(onClick = { showAllContinue = !showAllContinue }) { Text(if (showAllContinue) "Show less" else "Show all") }
                    }
                }
            }
            // D14: Loose ends, a small row of its own. No notification.
            if (looseEnds.isNotEmpty()) {
                item(key = "loose-header") {
                    Text(
                        "Loose ends · nearly finished, untouched for 3 days",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp, top = 2.dp),
                    )
                }
                items(looseEnds, key = { "l:" + it.episode.id }) { item ->
                    val e = item.episode
                    Column {
                        EpisodeRow(
                            item = item,
                            showPodcast = true,
                            isCurrent = now.episodeId == e.id,
                            isPlaying = now.isPlaying,
                            onOpen = { openId = e.id },
                            onPlay = { if (now.episodeId == e.id) vm.player.togglePlay() else vm.play(item) },
                            onDownload = { vm.download(item) },
                            onOpenPodcast = { vm.openPodcastPage(e.podcastId) },
                        )
                        Row(Modifier.fillMaxWidth().padding(start = 66.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                com.earshot.app.ui.formatDuration(e.durationMs - e.positionMs) + " left",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = { vm.play(item) }) { Text("Finish") }
                            TextButton(onClick = { vm.setPlayed(item, true) }) { Text("Mark played") }
                            TextButton(onClick = { vm.letGo(item) }) { Text("Let go") }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
                    }
                }
            }
            items(if (showAllContinue) otherContinuing else otherContinuing.take(3), key = { "c:" + it.episode.id }) { item ->
                val isCurrent = now.episodeId == item.episode.id
                EpisodeRow(
                    item = item,
                    showPodcast = true,
                    isCurrent = isCurrent,
                    isPlaying = now.isPlaying,
                    onOpen = { openId = item.episode.id },
                    onPlay = { if (isCurrent) vm.player.togglePlay() else vm.play(item) },
                    onDownload = { vm.download(item) },
                    onOpenPodcast = { vm.openPodcastPage(item.episode.podcastId) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
            }
            item(key = "queue-header") {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (local.isEmpty()) "Queue is empty" else "Queue · ${local.size}" + if (timeLabel.isNotEmpty()) " · $timeLabel" else "",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f).padding(top = 12.dp, bottom = 4.dp),
                    )
                    SortButton()
                }
            }
        }
        items(local, key = { it.episode.id }) { item ->
            ReorderableItem(reorderState, key = item.episode.id) { isDragging ->
                val isCurrent = now.episodeId == item.episode.id
                Column(Modifier.background(if (isDragging) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)) {
                    val index = local.indexOf(item)
                    SwipeRow(
                        startToEnd = null,
                        endToStart = SwipeAction(Icons.Filled.PlaylistRemove, "Remove", MaterialTheme.colorScheme.errorContainer) {
                            vm.removeFromQueue(item)
                        },
                        // Phase 22: reorder without dragging (TalkBack's Actions menu).
                        extra = listOfNotNull(
                            if (index > 0) "Move up" to { vm.reorderQueue(local.map { it.episode.id }.toMutableList().apply { add(index - 1, removeAt(index)) }) } else null,
                            if (index in 0 until local.size - 1) "Move down" to { vm.reorderQueue(local.map { it.episode.id }.toMutableList().apply { add(index + 1, removeAt(index)) }) } else null,
                        ),
                    ) {
                        EpisodeRow(
                            item = item,
                            showPodcast = true,
                            isCurrent = isCurrent,
                            isPlaying = now.isPlaying,
                            onOpen = { openId = item.episode.id },
                            onPlay = { if (isCurrent) vm.player.togglePlay() else vm.play(item) },
                            onDownload = { vm.download(item) },
                            onOpenPodcast = { vm.openPodcastPage(item.episode.podcastId) },
                            leading = {
                                Box(
                                    Modifier
                                        .size(40.dp, 48.dp)
                                        .draggableHandle(
                                            onDragStarted = { dragging = true },
                                            onDragStopped = {
                                                dragging = false
                                                vm.reorderQueue(local.map { it.episode.id })
                                            },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Filled.DragHandle,
                                        contentDescription = "Drag to reorder",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
                }
            }
        }
    }
    EpisodeSheetFor(vm, openId?.let { id -> local.firstOrNull { it.episode.id == id } ?: continuing.firstOrNull { it.episode.id == id } }) { openId = null }
    if (sortOpen) {
        // Keep what's playing at the top in place by default.
        val playingOnTop = local.firstOrNull()?.episode?.id == now.episodeId && now.episodeId != null
        QueueSortDialog(defaultKeepTop = if (playingOnTop) 1 else 0, onDismiss = { sortOpen = false }) { sort, keep ->
            sortOpen = false
            vm.sortQueue(sort, keep)
        }
    }
}

/** Row 36 (D5): pick a one-shot order for the queue; Undo puts the old one back. */
@Composable
private fun QueueSortDialog(defaultKeepTop: Int, onDismiss: () -> Unit, onSort: (Triage.QueueSort, Int) -> Unit) {
    var keep by remember { mutableStateOf(defaultKeepTop) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sort the queue") },
        text = {
            Column {
                Text(
                    "Sorts once; new episodes still join where they always do. Undo puts the old order back.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text("Keep the top in place", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (n in listOf(0, 1, 3, 5)) {
                        FilterChip(selected = keep == n, onClick = { keep = n }, label = { Text(if (n == 0) "None" else "Top $n") })
                    }
                }
                Spacer(Modifier.height(4.dp))
                for (sort in Triage.QueueSort.entries) {
                    TextButton(onClick = { onSort(sort, keep) }, modifier = Modifier.fillMaxWidth()) {
                        Text(sort.label, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

class SwipeAction(val icon: ImageVector, val label: String, val color: Color, val onSwipe: () -> Unit)

/** A row that can be swiped away left and/or right; the action runs once the swipe completes. */
@Composable
private fun SwipeRow(
    startToEnd: SwipeAction?,
    endToStart: SwipeAction?,
    extra: List<Pair<String, () -> Unit>> = emptyList(),
    content: @Composable () -> Unit,
) {
    // Not saved with the list (PR D, test B3): the list keeps each row's saved state by its key, so after
    // a swipe and Undo the episode came back already "swiped" and was removed again, over and over.
    // (The box keeps the state if Compose skips the inner block on a later pass; the first pass always runs it.)
    val box = remember { arrayOfNulls<androidx.compose.material3.SwipeToDismissBoxState>(1) }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.runtime.saveable.LocalSaveableStateRegistry provides null) {
        box[0] = rememberSwipeToDismissBoxState()
    }
    val state = box[0]!!
    val scope = rememberCoroutineScope()
    // Phase 22: the swipes (and any extra actions) as TalkBack actions, so they work without swiping.
    val actions = listOfNotNull(startToEnd, endToStart).map { a -> CustomAccessibilityAction(a.label) { a.onSwipe(); true } } +
        extra.map { (label, run) -> CustomAccessibilityAction(label) { run(); true } }
    SwipeToDismissBox(
        modifier = Modifier.semantics { customActions = actions },
        state = state,
        enableDismissFromStartToEnd = startToEnd != null,
        enableDismissFromEndToStart = endToStart != null,
        backgroundContent = {
            val action = when (state.dismissDirection) {
                SwipeToDismissBoxValue.StartToEnd -> startToEnd
                SwipeToDismissBoxValue.EndToStart -> endToStart
                SwipeToDismissBoxValue.Settled -> null
            }
            if (action != null) {
                Row(
                    Modifier.fillMaxSize().background(action.color).padding(horizontal = 20.dp),
                    horizontalArrangement = if (state.dismissDirection == SwipeToDismissBoxValue.StartToEnd) Arrangement.Start else Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(action.icon, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text(action.label, style = MaterialTheme.typography.labelLarge)
                }
            }
        },
        onDismiss = { direction ->
            when (direction) {
                SwipeToDismissBoxValue.StartToEnd -> startToEnd?.onSwipe?.invoke()
                SwipeToDismissBoxValue.EndToStart -> endToStart?.onSwipe?.invoke()
                SwipeToDismissBoxValue.Settled -> Unit
            }
            // The row normally disappears from the list; if it doesn't, slide it back.
            scope.launch { state.reset() }
        },
    ) {
        content()
    }
}

@Composable
private fun EmptyMessage(title: String, body: String, modifier: Modifier) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
