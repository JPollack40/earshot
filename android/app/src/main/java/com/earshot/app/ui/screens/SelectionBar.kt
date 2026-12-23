package com.earshot.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.earshot.app.data.db.DownloadState
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.ui.AppViewModel

/**
 * Shown above a list while episodes are selected (long-press one, then tap others). Each action works on
 * the [selected] episodes it applies to, offers Undo where the single action does, and ends the selection.
 */
@Composable
fun SelectionBar(
    vm: AppViewModel,
    /** Every episode on screen, for "Select all". */
    shown: List<EpisodeWithPodcast>,
    selected: List<EpisodeWithPodcast>,
    onSelect: (Set<String>) -> Unit,
) {
    val clear = { onSelect(emptySet()) }
    BackHandler(onBack = clear)
    val queueable = selected.filter { it.episode.queuePosition == null }
    val archivable = selected.filter { it.episode.inInbox }
    val unplayed = selected.filter { !it.episode.played }
    val downloadable = selected.filter { it.episode.downloadState == DownloadState.NONE || it.episode.downloadState == DownloadState.FAILED }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = clear) { Icon(Icons.Filled.Close, contentDescription = "Stop selecting") }
            Text("${selected.size} selected", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (selected.size < shown.size) {
                TextButton(onClick = { onSelect(shown.map { it.episode.id }.toSet()) }) { Text("Select all ${shown.size}") }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
            // Oldest first, so a show's episodes play in order.
            TextButton(
                onClick = { vm.queueAllLast(queueable.sortedBy { it.episode.pubDate }.map { it.episode.id }); clear() },
                enabled = queueable.isNotEmpty(),
            ) { Text("Queue") }
            if (archivable.isNotEmpty()) {
                TextButton(onClick = { vm.archiveMany(archivable.map { it.episode.id }); clear() }) { Text("Archive") }
            }
            TextButton(onClick = { vm.setManyPlayed(unplayed.map { it.episode.id }); clear() }, enabled = unplayed.isNotEmpty()) { Text("Mark played") }
            TextButton(onClick = { vm.downloadMany(downloadable); clear() }, enabled = downloadable.isNotEmpty()) { Text("Download") }
        }
    }
}

/** [selected] with [id] added, or taken out when it is there. */
fun toggled(selected: Set<String>, id: String): Set<String> = if (id in selected) selected - id else selected + id
