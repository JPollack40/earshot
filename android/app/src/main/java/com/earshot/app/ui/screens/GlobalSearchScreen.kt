@file:OptIn(ExperimentalMaterial3Api::class)

package com.earshot.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earshot.app.data.GlobalSearch
import com.earshot.app.data.db.Bookmark
import com.earshot.app.ui.AppViewModel
import com.earshot.app.ui.Screen
import com.earshot.app.ui.formatClock
import com.earshot.app.ui.formatDate
import com.earshot.app.ui.formatDuration

/**
 * Row 32 (D3/D4): one search field for everything: her podcasts, episodes (titles and show notes),
 * transcripts, bookmarks, settings, and the directory. Each section shows a few results and "Show all N".
 * Before typing: the last 8 searches, with Clear. The separate searches (transcripts, Add podcast,
 * Settings) stay where they were.
 */
@Composable
fun GlobalSearchScreen(vm: AppViewModel) {
    val m = vm.globalSearch
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val transcriptIds by vm.transcriptIds.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Bookmark?>(null) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    TextField(
                        value = m.query,
                        onValueChange = m::onQuery,
                        placeholder = { Text("Search everything") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { m.keepRecent() }),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    if (m.query.isNotEmpty()) {
                        IconButton(onClick = { m.onQuery("") }) { Icon(Icons.Filled.Close, contentDescription = "Clear") }
                    }
                },
            )
        },
    ) { padding ->
        // Opening a result keeps the query among the recent searches.
        val open = { action: () -> Unit -> m.keepRecent(); action() }
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            if (m.query.isBlank()) {
                recentSearches(vm)
                return@LazyColumn
            }
            val r = m.results
            val terms = GlobalSearch.terms(m.query)
            if (m.searching || r.query != m.query) {
                item(key = "busy") { StatusLine(if (m.searching) "Searching…" else "", busy = m.searching) }
            } else if (r.isEmpty) {
                item(key = "none") { StatusLine("Nothing in your library matches \"${m.query.trim()}\". Try the directory below.") }
            }

            section(vm, "Podcasts", r.podcasts.size) { i ->
                val p = r.podcasts[i]
                ResultRow(
                    art = p.imageUrl,
                    title = p.title,
                    subtitle = listOf(p.author, if (p.pinned) "Pinned" else "").filter { it.isNotBlank() }.joinToString(" · "),
                    onClick = { open { vm.navigate(Screen.PodcastDetail(p.id)) } },
                )
            }
            section(vm, "Episodes", r.episodes.size) { i ->
                val e = r.episodes[i]
                ResultRow(
                    art = e.artworkUrl,
                    title = e.episode.title,
                    subtitle = listOf(e.podcastTitle, formatDate(e.episode.pubDate), formatDuration(e.episode.durationMs))
                        .filter { it.isNotBlank() }.joinToString(" · "),
                    snippet = r.snippets[e.episode.id],
                    onClick = { open { vm.sheetEpisodeId = e.episode.id } },
                )
            }
            section(vm, "Transcripts", r.transcripts.size) { i ->
                val h = r.transcripts[i]
                Column {
                    ResultRow(
                        art = h.artworkUrl,
                        title = h.title,
                        subtitle = h.podcastTitle,
                        onClick = { open { vm.navigate(Screen.TranscriptView(h.episodeId)) } },
                    )
                    h.matches.take(2).forEach { seg ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { open { vm.navigate(Screen.TranscriptView(h.episodeId, focusMs = seg.startMs)) } }
                                .padding(start = 58.dp, end = 12.dp, top = 2.dp, bottom = 4.dp),
                        ) {
                            Text(
                                formatClock(seg.startMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.width(52.dp).padding(top = 2.dp),
                            )
                            Text(seg.text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            section(vm, "Bookmarks", r.bookmarks.size) { i ->
                val b = r.bookmarks[i]
                val title = b.title?.takeIf { it.isNotBlank() } ?: b.episodeTitle
                ResultRow(
                    art = b.imageUrl,
                    title = title,
                    subtitle = listOf(formatClock(b.positionMs), if (title == b.episodeTitle) b.podcastTitle else b.episodeTitle)
                        .filter { it.isNotBlank() }.joinToString(" · "),
                    snippet = b.note.ifBlank { b.quote.orEmpty() }.ifBlank { null },
                    icon = Icons.Filled.Bookmark,
                    onClick = {
                        open {
                            // The moment in its transcript, or the bookmark itself (play, edit) when there's no transcript.
                            if (b.episodeId in transcriptIds) vm.navigate(Screen.TranscriptView(b.episodeId, focusMs = b.positionMs))
                            else editing = b
                        }
                    },
                )
            }
            section(vm, "Settings", r.settings.size) { i ->
                val s = r.settings[i]
                ResultRow(art = null, title = s.label, subtitle = s.where, icon = Icons.Outlined.Settings, onClick = { open { vm.openSetting(s) } })
            }
            directorySection(vm, terms.isNotEmpty())
        }
    }

    editing?.let { b -> BookmarkDialog(vm, b, null) { editing = null } }
}

/** Before typing: the last searches, newest first, with Clear. */
private fun LazyListScope.recentSearches(vm: AppViewModel) {
    val m = vm.globalSearch
    item(key = "recent-h") {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Recent searches", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (m.recent.isNotEmpty()) TextButton(onClick = m::clearRecent) { Text("Clear") }
        }
    }
    if (m.recent.isEmpty()) {
        item(key = "recent-none") {
            StatusLine("Search your podcasts, episodes and show notes, transcripts, bookmarks and settings, or the podcast directory.")
        }
    }
    m.recent.forEach { q ->
        item(key = "recent-$q") {
            Row(
                Modifier.fillMaxWidth().clickable { m.onQuery(q) }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.History, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                Text(q, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * A section: its header with the count, the first few results, and "Show all N" / "Show fewer".
 * Nothing at all when there are no results.
 */
private fun LazyListScope.section(vm: AppViewModel, name: String, count: Int, row: @Composable (Int) -> Unit) {
    if (count == 0) return
    val m = vm.globalSearch
    val expanded = m.expanded[name] == true
    item(key = "h-$name") { SectionTitle(name, count) }
    for (i in 0 until GlobalSearch.shown(count, expanded)) {
        item(key = "r-$name-$i") { row(i) }
    }
    val label = GlobalSearch.showAllLabel(count, expanded)
    if (label != null || (expanded && count > GlobalSearch.PREVIEW)) {
        item(key = "more-$name") {
            TextButton(onClick = { m.expanded[name] = !expanded }, modifier = Modifier.padding(start = 8.dp)) {
                Text(label ?: "Show fewer")
            }
        }
    }
    item(key = "d-$name") { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp) }
}

/** "Search the directory for…", then shows and single episodes of shows she doesn't follow (D4). */
private fun LazyListScope.directorySection(vm: AppViewModel, hasTerms: Boolean) {
    val m = vm.globalSearch
    if (!hasTerms) return
    val d = m.directory
    item(key = "dir-go") {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = d?.loading != true) { m.searchDirectory() }.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (d?.loading == true) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(Icons.Filled.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Text(
                "Search the directory for \"${m.query.trim()}\"",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (d == null || d.loading) return
    d.error?.let { item(key = "dir-err") { StatusLine(it) } }
    d.note?.let { item(key = "dir-note") { StatusLine(it) } }
    if (d.shows.isEmpty() && d.episodes.isEmpty() && d.error == null) {
        item(key = "dir-none") { StatusLine("Nothing found in the directory.") }
    }
    section(vm, "Shows in the directory", d.shows.size) { i ->
        val s = d.shows[i]
        ResultRow(
            art = s.artworkUrl,
            title = s.title,
            subtitle = listOfNotNull(s.author.takeIf { it.isNotBlank() }, s.episodeCount?.let { "$it episodes" }).joinToString(" · "),
            onClick = { vm.openPodcastByFeed(s.feedUrl) },
        )
    }
    section(vm, "Episodes of other shows", d.episodes.size) { i ->
        val e = d.episodes[i]
        ResultRow(
            art = e.artworkUrl,
            title = e.title,
            subtitle = listOf(e.podcastTitle, if (e.pubDateMs > 0) formatDate(e.pubDateMs) else "", formatDuration(e.durationMs))
                .filter { it.isNotBlank() }.joinToString(" · "),
            busy = vm.openingUrl == e.feedUrl,
            onClick = { vm.openDirectoryEpisode(e) },
        )
    }
}

@Composable
private fun SectionTitle(name: String, count: Int) {
    Text(
        "$name · $count",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp),
    )
}

@Composable
private fun StatusLine(text: String, busy: Boolean = false) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ResultRow(
    art: String?,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    snippet: String? = null,
    icon: ImageVector? = null,
    busy: Boolean = false,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (art == null && icon != null) {
            Icon(icon, null, Modifier.size(36.dp).padding(8.dp), tint = MaterialTheme.colorScheme.primary)
        } else {
            Artwork(art, 36)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) {
                Text(subtitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            snippet?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (busy) {
            Spacer(Modifier.width(8.dp))
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        }
    }
}
