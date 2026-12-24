package com.earshot.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earshot.app.data.notes.NotesFolder
import com.earshot.app.ui.AppViewModel
import com.earshot.app.ui.formatDuration
import com.earshot.app.ui.LinkModel.Mode
import com.earshot.app.ui.LinkModel.Prompt
import java.text.DateFormat
import java.util.Date

/**
 * Row 38: the confirm sheet for links coming in (Add by link, subscribe links, OPML files,
 * earshot://add and earshot://queue). Nothing changes until she taps a button; Cancel leaves all as it was.
 */
@Composable
fun LinkSheet(vm: AppViewModel) {
    val links = vm.links
    val p = links.prompt ?: return
    AlertDialog(
        onDismissRequest = links::dismiss,
        title = {
            Text(
                when (p) {
                    is Prompt.Working -> "Add by link"
                    is Prompt.Show -> if (p.episode != null) "Episode from a link" else if (p.podcast.subscribed) "Already in your library" else "Add this podcast?"
                    is Prompt.Search -> "Search for it?"
                    is Prompt.Opml -> "Import podcasts?"
                    is Prompt.QueueEpisode -> "Add to the queue?"
                    is Prompt.Failed -> "Couldn't use that link"
                },
            )
        },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                when (p) {
                    is Prompt.Working -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(p.what, style = MaterialTheme.typography.bodyMedium)
                    }
                    is Prompt.Show -> ShowBody(vm, p)
                    is Prompt.Search -> {
                        Text(p.note, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(8.dp))
                        Text("Search for: ${p.query}", style = MaterialTheme.typography.bodyMedium)
                        p.episodeTitle?.let {
                            Spacer(Modifier.height(4.dp))
                            Text("Episode: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    is Prompt.Opml -> {
                        Text(
                            "${p.fileName} lists ${p.feeds.size} podcast${if (p.feeds.size == 1) "" else "s"}. " +
                                "Ones already in your library are skipped.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(8.dp))
                        val shown = p.feeds.take(8)
                        for (f in shown) {
                            Text("• ${f.title.ifBlank { f.url }}", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (p.feeds.size > shown.size) {
                            Text("and ${p.feeds.size - shown.size} more", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    is Prompt.QueueEpisode -> EpisodeLine(p.episode.podcastTitle, p.episode.episode.title, p.episode.podcastImageUrl ?: p.episode.episode.imageUrl)
                    is Prompt.Failed -> Text(p.message, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            when (p) {
                is Prompt.Working, is Prompt.Failed -> Unit
                is Prompt.Show -> Unit // buttons are in the body (there can be four)
                is Prompt.Search -> Button(onClick = links::search) { Text("Search") }
                is Prompt.Opml -> Button(onClick = links::importOpml) { Text("Import ${p.feeds.size}") }
                is Prompt.QueueEpisode -> Button(onClick = links::queueEpisode) { Text("Add to queue") }
            }
        },
        dismissButton = {
            TextButton(onClick = links::dismiss) { Text(if (p is Prompt.Failed) "Close" else "Cancel") }
        },
    )
}

@Composable
private fun ShowBody(vm: AppViewModel, p: Prompt.Show) {
    val links = vm.links
    val podcast = p.podcast
    val ep = p.episode
    if (ep != null) {
        EpisodeLine(podcast.title, ep.episode.title, podcast.imageUrl ?: ep.episode.imageUrl)
        val date = ep.episode.pubDate.takeIf { it > 0 }?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) }
        val length = ep.episode.durationMs.takeIf { it > 0 }?.let { formatDuration(it) }
        listOfNotNull(date, length).joinToString(" • ").takeIf { it.isNotEmpty() }?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 60.dp))
        }
    } else {
        EpisodeLine(podcast.author.ifBlank { "Podcast" }, podcast.title, podcast.imageUrl)
    }
    p.note?.let {
        Spacer(Modifier.height(8.dp))
        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(12.dp))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        if (ep != null) {
            val queueFirst = p.mode == Mode.QUEUE
            if (queueFirst) {
                Button(onClick = links::queueEpisode, modifier = Modifier.fillMaxWidth()) { Text("Add to queue") }
                FilledTonalButton(onClick = links::playEpisode, modifier = Modifier.fillMaxWidth()) { Text("Play now") }
            } else {
                Button(onClick = links::playEpisode, modifier = Modifier.fillMaxWidth()) { Text("Play now") }
                FilledTonalButton(onClick = links::queueEpisode, modifier = Modifier.fillMaxWidth()) { Text("Add to queue") }
            }
        }
        if (!podcast.subscribed) {
            if (ep == null) {
                Button(onClick = links::subscribe, modifier = Modifier.fillMaxWidth()) { Text("Subscribe") }
            } else {
                OutlinedButton(onClick = links::subscribe, modifier = Modifier.fillMaxWidth()) { Text("Subscribe to ${podcast.title}", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            OutlinedButton(onClick = links::openShow, modifier = Modifier.fillMaxWidth()) { Text("Look at the show first") }
        } else {
            OutlinedButton(onClick = links::openShow, modifier = Modifier.fillMaxWidth()) { Text("Open the show") }
        }
    }
}

@Composable
private fun EpisodeLine(over: String, title: String, art: String?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Artwork(art, 48)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(over, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Row 38 (H6): Settings > Notes folder. Pick a folder once; every episode with bookmarks is kept there
 * as "<Podcast> - <Episode>.md". Shows the folder's name, with Change and Turn off.
 */
@Composable
fun NotesFolderSettings(divider: @Composable () -> Unit) {
    val context = LocalContext.current
    val state by NotesFolder.state(context).collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { NotesFolder.choose(context, uri) }.onFailure {
                android.widget.Toast.makeText(context, "Couldn't use that folder: ${it.message}", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
    SectionHeader("Notes folder")
    val subtitle = when {
        !state.on -> "Off. Pick a folder (one Obsidian, Logseq or Drive syncs) and every episode with bookmarks is kept there as a Markdown file: \"<Podcast> - <Episode>.md\", with times and notes."
        state.lost -> "${state.name}: Earshot can't reach this folder any more (moved or deleted?). Pick it again."
        else -> buildString {
            append(state.name).append(". Each episode with bookmarks is a \"<Podcast> - <Episode>.md\" file here, rewritten when you add or edit a bookmark.")
            if (state.lastWrittenAt > 0) {
                append(" Last written ").append(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(state.lastWrittenAt))).append('.')
            }
        }
    }
    SettingRow(
        title = if (state.on) "Keep bookmarks in a folder: on" else "Keep bookmarks in a folder",
        subtitle = subtitle,
        onClick = { runCatching { picker.launch(null) } },
    ) {}
    if (state.on) {
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton(onClick = { runCatching { picker.launch(null) } }) { Text(if (state.lost) "Pick it again" else "Change") }
            TextButton(onClick = { NotesFolder.turnOff(context) }) { Text("Turn off") }
        }
    }
    divider()
}
