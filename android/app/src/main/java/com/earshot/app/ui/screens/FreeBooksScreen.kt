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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.earshot.app.data.books.FreeBook
import com.earshot.app.data.books.LibriVox
import com.earshot.app.ui.AppViewModel
import com.earshot.app.ui.formatDuration
import kotlinx.coroutines.CancellationException

/** Books tab > Add book > Free books: search LibriVox; a book opens like any podcast, to preview and follow. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FreeBooksScreen(vm: AppViewModel) {
    var query by rememberSaveable { mutableStateOf("") }
    /** What was last searched for; kept, so coming back from a book shows the list again. */
    var asked by rememberSaveable { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) } // searching again for the same words tries again
    var results by remember { mutableStateOf<List<FreeBook>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current

    LaunchedEffect(asked, attempt) {
        if (asked.isBlank()) return@LaunchedEffect
        searching = true
        error = null
        try {
            results = LibriVox.search(asked)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            results = null
            error = "Couldn't reach LibriVox: ${e.message}"
        } finally {
            searching = false
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("Free books") },
                navigationIcon = {
                    IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                placeholder = { Text("Title or author") },
                singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = {
                    if (searching || vm.openingUrl != null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { asked = query.trim(); attempt++; focus.clearFocus() }),
            )
            val list = results
            val note = when {
                error != null -> error
                list == null -> "Older books in the public domain, read by LibriVox volunteers. A book opens like a podcast, one episode per " +
                    "section. Subscribe to keep it with your podcasts, on the web and in the car."
                list.isEmpty() -> "Nothing found for \u201C$asked\u201D. LibriVox only has books that are out of copyright."
                else -> null
            }
            note?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(list.orEmpty(), key = { it.id }) { b -> FreeBookRow(b) { vm.openPodcast(b.feedUrl) } }
            }
        }
    }
}

@Composable
private fun FreeBookRow(b: FreeBook, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(b.coverUrl, 56)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(b.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            if (b.author.isNotBlank()) Text(b.author, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val facts = listOfNotNull(
                formatDuration(b.totalMs).takeIf { b.totalMs > 0 },
                "${b.sections} section${if (b.sections == 1) "" else "s"}".takeIf { b.sections > 0 },
                b.language.ifBlank { null },
            )
            Text(facts.joinToString(" \u00B7 "), style = MaterialTheme.typography.labelSmall, color = muted)
        }
    }
}
