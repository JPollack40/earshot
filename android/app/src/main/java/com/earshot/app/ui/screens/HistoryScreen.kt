@file:OptIn(ExperimentalMaterial3Api::class)

package com.earshot.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.earshot.app.data.history.HistoryDay
import com.earshot.app.data.history.JumpCause
import com.earshot.app.data.history.PlayedEpisode
import com.earshot.app.data.history.RecentlyPlayed
import com.earshot.app.data.history.TrailPoint
import com.earshot.app.ui.AppViewModel
import com.earshot.app.ui.HistoryViewModel
import com.earshot.app.ui.formatClock
import com.earshot.app.ui.formatDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Row 34, "Where was I, first steps".
 *  - D2: Recently played, every episode touched (finished or not) by day, with how far and on which
 *    device, searchable. Today and yesterday are open; older days are collapsed under their header.
 *  - B1: the player's History chip, this episode's recent positions; tap one to go there.
 * Rules are in data/history/WhereWasI.kt.
 */

private val zone: ZoneId get() = ZoneId.systemDefault()
private val timeFormat = DateTimeFormatter.ofPattern("H:mm", Locale.getDefault())
private val dayFormat = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.getDefault())
private val shortDayFormat = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())

private fun clockTime(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(timeFormat)

private fun dayTitle(dayStart: Long): String {
    val d = Instant.ofEpochMilli(dayStart).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    return when (d) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> d.format(if (d.year == today.year) dayFormat else DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.getDefault()))
    }
}

/** "Today 21:40", "Yesterday 7:05", "Tue 24 Nov 18:30". */
private fun whenLabel(ms: Long): String {
    val d = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    val day = when (d) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> d.format(shortDayFormat)
    }
    return "$day ${clockTime(ms)}"
}

@Composable
fun RecentlyPlayedScreen(vm: AppViewModel) {
    val history: HistoryViewModel = viewModel()
    val listens by history.listens.collectAsStateWithLifecycle()
    val episodes by history.episodes.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { history.refreshEpisodes() }
    val query = history.query
    val days by produceState<List<HistoryDay>?>(null, listens, query) {
        value = listens?.let { l -> withContext(Dispatchers.Default) { RecentlyPlayed.group(l, query, zone) } }
    }
    // Which day headers she opened or closed (by day start); the rest follow openByDefault.
    val toggled = remember { mutableStateMapOf<Long, Boolean>() }
    val yesterdayStart = remember {
        val today = RecentlyPlayed.dayStart(System.currentTimeMillis(), zone)
        RecentlyPlayed.dayStart(today - 1, zone)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("Recently played") },
                navigationIcon = {
                    IconButton(onClick = { vm.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            TextField(
                value = query,
                onValueChange = { history.query = it },
                placeholder = { Text("Search episodes and podcasts") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { history.query = "" }) { Icon(Icons.Filled.Close, contentDescription = "Clear search") }
                    }
                },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            )
            val list = days
            when {
                list == null -> Unit
                list.isEmpty() -> Text(
                    if (query.isBlank()) "Nothing played yet. Episodes you listen to on the phone, in the car or on the web show up here."
                    else "Nothing played matches \"$query\".",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    list.forEachIndexed { index, day ->
                        // While searching every day is open, so each match shows.
                        val open = query.isNotBlank() || (toggled[day.dayStart] ?: RecentlyPlayed.openByDefault(index, day.dayStart, yesterdayStart))
                        item(key = "d-${day.dayStart}") {
                            DayHeader(day, open) { toggled[day.dayStart] = !open }
                        }
                        if (open) {
                            items(day.episodes, key = { "e-${day.dayStart}-${it.episodeId}" }) { e ->
                                val info = episodes[e.episodeId]
                                PlayedRow(e, info?.durationMs ?: 0L, info?.played == true, onPlay = { vm.playFromHistory(e.episodeId) }) {
                                    if (e.feedUrl.isNotBlank()) vm.openPodcastByFeed(e.feedUrl)
                                }
                            }
                        }
                        item(key = "s-${day.dayStart}") { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayHeader(day: HistoryDay, open: Boolean, onToggle: () -> Unit) {
    val n = day.episodes.size
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = if (open) "Hide this day" else "Show this day", onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(dayTitle(day.dayStart), style = MaterialTheme.typography.titleSmall)
            Text(
                "${if (n == 1) "1 episode" else "$n episodes"} · ${formatDuration(day.episodes.sumOf { it.listenedMs }).ifEmpty { "0s" }}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, modifier = Modifier.rotate(if (open) 90f else 0f))
    }
}

@Composable
private fun PlayedRow(e: PlayedEpisode, durationMs: Long, played: Boolean, onPlay: () -> Unit, onOpenPodcast: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Play", onClick = onPlay)
            .padding(start = 24.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Text(e.episodeTitle.ifBlank { "Episode" }, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        PodcastLink(e.podcastTitle, if (e.feedUrl.isNotBlank()) onOpenPodcast else null)
        Text(
            listOf(
                clockTime(e.lastAt),
                RecentlyPlayed.howFar(e.lastPositionMs, durationMs, played),
                e.devices.joinToString(", ") { RecentlyPlayed.deviceLabel(it) },
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---- B1: the player's History chip ----

/** "History" in the player's chip row; opens this episode's recent positions. */
@Composable
fun HistoryChip(vm: AppViewModel, episodeId: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    AssistChip(
        onClick = { open = true },
        label = { Text("History") },
        leadingIcon = { Icon(Icons.Outlined.History, null, Modifier.size(18.dp)) },
    )
    if (open) HistoryDialog(vm, episodeId) { open = false }
}

@Composable
private fun HistoryDialog(vm: AppViewModel, episodeId: String, onDismiss: () -> Unit) {
    val history: HistoryViewModel = viewModel()
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val position by rememberUpdatedState(now.positionMs.takeIf { now.episodeId == episodeId })
    // Follows the history as it's saved (each minute while playing); the place it's at now is left out.
    val points by produceState<List<TrailPoint>?>(null, episodeId) {
        history.trail(episodeId) { position }.collect { value = it }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Where was I") },
        text = {
            val list = points
            when {
                list == null -> Unit
                list.isEmpty() -> Text(
                    "No earlier places in this episode yet. Places where you stopped, started or jumped away show up here.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                else -> LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(list, key = { "${it.at}-${it.kind}-${it.positionMs}" }) { p ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(onClickLabel = "Go to ${formatClock(p.positionMs)}") {
                                    vm.player.seekTo(p.positionMs, JumpCause.HISTORY)
                                    onDismiss()
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                formatClock(p.positionMs),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.width(72.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(trailText(p), style = MaterialTheme.typography.bodyMedium)
                                Text(whenLabel(p.at), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

private fun trailText(p: TrailPoint): String = when (p.kind) {
    TrailPoint.Kind.STOPPED -> "Stopped here (${RecentlyPlayed.deviceLabel(p.detail).lowercase()})"
    TrailPoint.Kind.STARTED -> "Started here (${RecentlyPlayed.deviceLabel(p.detail).lowercase()})"
    TrailPoint.Kind.LEFT -> "Jumped to ${formatClock(p.toMs ?: 0)} (${JumpCause.label(p.detail)})"
}
