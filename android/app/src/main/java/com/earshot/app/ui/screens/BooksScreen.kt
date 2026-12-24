@file:OptIn(ExperimentalMaterial3Api::class)

package com.earshot.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earshot.app.data.db.BookRow
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.ui.AppViewModel
import com.earshot.app.ui.Screen
import com.earshot.app.ui.formatDuration

/*
 * Audiobooks phase 1: the Books tab (books from the watched Audiobooks folder, plus ones added by
 * hand) and a book's own page. Books are kept as shows with one "part" per audio file; see
 * data/books/Books.kt.
 */

/** Pickers for "Add book" (a folder, or one file) and for the watched folder. */
private class BookPickers(
    val folder: () -> Unit,
    val file: () -> Unit,
    val watch: () -> Unit,
)

@Composable
private fun rememberBookPickers(vm: AppViewModel): BookPickers {
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        uri?.let(vm::addBookFolder)
    }
    // Some phones call an .m4b "application/octet-stream"; the file is checked after it's picked.
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let(vm::addBookFile)
    }
    val watch = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        uri?.let(vm::setBooksFolder)
    }
    return remember(folder, file, watch) {
        BookPickers(
            folder = { folder.launch(null) },
            file = { file.launch(arrayOf("audio/*", "application/octet-stream")) },
            watch = { watch.launch(null) },
        )
    }
}

/** The Books tab. */
@Composable
fun BooksTab(vm: AppViewModel, modifier: Modifier = Modifier) {
    val books by vm.books.collectAsStateWithLifecycle()
    val scanning by vm.booksScanning.collectAsStateWithLifecycle()
    val problem by vm.booksProblem.collectAsStateWithLifecycle()
    val pickers = rememberBookPickers(vm)
    var addMenu by remember { mutableStateOf(false) }
    var folderMenu by remember { mutableStateOf(false) }
    // New files in the watched folder show up when the tab opens.
    LaunchedEffect(Unit) { vm.checkBooksFolder(quiet = true) }

    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box {
                OutlinedButton(onClick = { addMenu = true }, contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add book")
                }
                DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                    DropdownMenuItem(text = { Text("A book folder") }, onClick = { addMenu = false; pickers.folder() })
                    DropdownMenuItem(text = { Text("A single file (m4b, mp3)") }, onClick = { addMenu = false; pickers.file() })
                    DropdownMenuItem(text = { Text("Free books (LibriVox)") }, onClick = { addMenu = false; vm.navigate(Screen.FreeBooks) })
                }
            }
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { if (vm.booksFolder == null) pickers.watch() else folderMenu = true }) {
                    Icon(Icons.Filled.Folder, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        vm.booksFolder?.let { "Watching " + folderName(it) } ?: "Watch a folder",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DropdownMenu(expanded = folderMenu, onDismissRequest = { folderMenu = false }) {
                    DropdownMenuItem(text = { Text("Check for new books") }, onClick = { folderMenu = false; vm.checkBooksFolder(quiet = false) })
                    DropdownMenuItem(text = { Text("Choose another folder") }, onClick = { folderMenu = false; pickers.watch() })
                    DropdownMenuItem(text = { Text("Stop watching") }, onClick = { folderMenu = false; vm.setBooksFolder(null) })
                }
            }
            if (scanning) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            } else if (vm.booksFolder != null) {
                IconButton(onClick = { vm.checkBooksFolder(quiet = false) }) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Check the folder for new books")
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
        problem?.let { text ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::dismissBooksProblem) { Text("OK") }
            }
        }
        if (books.isEmpty()) {
            EmptyBooks(watching = vm.booksFolder != null, onWatch = pickers.watch, onAdd = pickers.file, onFree = { vm.navigate(Screen.FreeBooks) })
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(books, key = { it.podcast.id }) { b -> BookRowItem(b) { vm.openBook(b.podcast.id) } }
            }
        }
    }
}

@Composable
private fun EmptyBooks(watching: Boolean, onWatch: () -> Unit, onAdd: () -> Unit, onFree: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Text("No books yet", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            if (watching) {
                "Copy a book into your Audiobooks folder (one folder per book, or a single .m4b), or add one from anywhere on the phone."
            } else {
                "Pick a folder for audiobooks and every book you copy into it shows up here. Books must be DRM-free files (m4b or mp3), not Audible or Libby loans."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        if (!watching) Button(onClick = onWatch) { Text("Choose an Audiobooks folder") }
        TextButton(onClick = onAdd) { Text("Add one book file") }
        TextButton(onClick = onFree) { Text("Find a free book (LibriVox)") }
    }
}

@Composable
private fun BookRowItem(b: BookRow, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(b.podcast.imageUrl, 56)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(b.podcast.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (b.podcast.author.isNotBlank()) {
                Text(b.podcast.author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(progress = { b.fraction }, modifier = Modifier.fillMaxWidth().height(3.dp))
            Spacer(Modifier.height(2.dp))
            Text(progressLine(b), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun progressLine(b: BookRow): String = when {
    b.finished -> "Finished"
    b.totalMs <= 0 -> "${b.parts} part${if (b.parts == 1) "" else "s"}"
    b.doneMs <= 0 -> formatDuration(b.totalMs) + " · not started"
    else -> formatDuration(b.totalMs - b.doneMs) + " left · " + (b.fraction * 100).toInt() + "%"
}

/** The last part of a folder address, for "Watching Audiobooks". */
private fun folderName(uri: String): String =
    Uri.decode(uri).substringAfterLast(':').substringAfterLast('/').ifBlank { "folder" }

/** A book's page: cover, progress, Play / Add to queue, the queue switch and its parts. */
@Composable
fun BookScreen(vm: AppViewModel, podcastId: Long) {
    val books by vm.books.collectAsStateWithLifecycle()
    val book = books.firstOrNull { it.podcast.id == podcastId }
    val parts by remember(podcastId) { vm.bookParts(podcastId) }.collectAsStateWithLifecycle(emptyList())
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val defaults by vm.playbackDefaults.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var showPlayback by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(book?.podcast?.title ?: "Book", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Playback settings") }, onClick = { menu = false; showPlayback = true })
                            DropdownMenuItem(text = { Text("Remove from Earshot") }, onClick = { menu = false; confirmRemove = true })
                        }
                    }
                },
            )
        },
    ) { padding ->
        if (book == null) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        val playingHere = parts.any { it.episode.id == now.episodeId }
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
                    Artwork(book.podcast.imageUrl, 120, corner = 8)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(book.podcast.title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (book.podcast.author.isNotBlank()) {
                            Text(book.podcast.author, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { book.fraction }, modifier = Modifier.fillMaxWidth().height(4.dp))
                        Spacer(Modifier.height(4.dp))
                        Text(
                            progressLine(book) + if (book.totalMs > 0) " · ${formatDuration(book.totalMs)} in all" else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.playBook(podcastId) }) {
                        Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            when {
                                playingHere && now.isPlaying -> "Playing"
                                book.finished -> "Play again"
                                book.doneMs > 0 -> "Resume"
                                else -> "Play"
                            },
                        )
                    }
                    OutlinedButton(onClick = { vm.queueBook(podcastId) }) { Text("Add to queue") }
                }
            }
            item {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)) {
                    Text("In the queue", style = MaterialTheme.typography.titleSmall)
                    WholeChoice("One chapter at a time", "After each chapter, the next item in the queue plays", !book.podcast.bookWhole) {
                        vm.setBookWhole(podcastId, false)
                    }
                    WholeChoice("The whole book", "Plays to the end before anything else in the queue", book.podcast.bookWhole) {
                        vm.setBookWhole(podcastId, true)
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
            }
            item { BookChaptersLink(vm, podcastId) } // B4
            if (parts.size > 1) {
                item {
                    Text(
                        "${parts.size} parts",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                    )
                }
                items(parts, key = { it.episode.id }) { part -> PartRow(part, playing = part.episode.id == now.episodeId) { vm.play(part) } }
            }
        }
    }

    if (showPlayback) {
        book?.podcast?.let { pod ->
            PodcastPlaybackDialog(
                podcast = pod,
                defaults = defaults,
                onChange = { change -> vm.updatePodcastPlayback(podcastId, change) },
                onDismiss = { showPlayback = false },
            )
        }
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove this book?") },
            text = { Text("It leaves Earshot with your place in it. The files stay on your phone, and a book in the watched folder comes back the next time the folder is checked.") },
            confirmButton = { TextButton(onClick = { confirmRemove = false; vm.removeBook(podcastId) }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun WholeChoice(label: String, detail: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, onClick = onSelect, role = Role.RadioButton).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Column {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PartRow(part: EpisodeWithPodcast, playing: Boolean, onPlay: () -> Unit) {
    val e = part.episode
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onPlay).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                e.title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (playing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val left = (e.durationMs - e.positionMs).coerceAtLeast(0)
            Text(
                when {
                    e.played -> "Finished"
                    e.positionMs > 0 && e.durationMs > 0 -> formatDuration(left) + " left"
                    else -> formatDuration(e.durationMs)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (e.played) Icon(Icons.Filled.CheckCircle, contentDescription = "Finished", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
    }
}
