@file:OptIn(ExperimentalMaterial3Api::class)

package com.earshot.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earshot.app.data.db.Bookmark
import com.earshot.app.data.transcript.TranscribeState
import com.earshot.app.data.transcript.SpeakerNames
import com.earshot.app.data.transcript.Spelling
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.withStyle
import com.earshot.app.data.transcript.TranscriptFormat
import com.earshot.app.data.transcript.Transcripts
import com.earshot.app.ui.AppViewModel
import com.earshot.app.ui.formatClock
import kotlinx.coroutines.flow.map

/**
 * An episode's transcript. While the episode plays, the line being spoken is highlighted and kept in
 * view (until you scroll; "Follow" brings it back). Tap a line to play from there. Bookmarks show as
 * a bookmark icon on their line; tap it to edit the bookmark.
 */
@Composable
fun TranscriptScreen(vm: AppViewModel, episodeId: String, focusMs: Long?) {
    val item by remember(episodeId) { vm.episode(episodeId) }.collectAsStateWithLifecycle(null)
    // (read, transcript): read is false until the database has answered, so nothing flashes.
    val stored by remember(episodeId) { vm.transcript(episodeId).map { true to it } }.collectAsStateWithLifecycle(false to null)
    val transcript = stored.second
    val bookmarks by remember(episodeId) { vm.bookmarksFor(episodeId) }.collectAsStateWithLifecycle(emptyList())
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val transcribing by vm.transcribing.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var speakerLab by remember { mutableStateOf(false) } // phase 24
    var editing by remember { mutableStateOf<Bookmark?>(null) }
    var loaded by remember { mutableStateOf(false) }
    // Phase 18: speaker names (yours, else a guess from the episode's podcast:person list).
    val context = androidx.compose.ui.platform.LocalContext.current
    val namesVersion by SpeakerNames.version.collectAsStateWithLifecycle()
    val speakerNames = remember(episodeId, namesVersion) { SpeakerNames.names(context, episodeId) }
    val people = remember(item?.episode?.personsJson) { com.earshot.app.data.feed.Persons.parse(item?.episode?.personsJson) }
    val guessedNames = remember(transcript, people) {
        transcript?.let { SpeakerNames.guess(SpeakerNames.speakers(it.segments), people) }.orEmpty()
    }
    var renaming by remember { mutableStateOf<String?>(null) }
    // Row 33 (E2): the show's word fixes, shown in place of the transcript's words.
    val podcastId = item?.episode?.podcastId
    val podcastRow by remember(podcastId) { if (podcastId != null) vm.podcast(podcastId) else kotlinx.coroutines.flow.flowOf(null) }
        .collectAsStateWithLifecycle(null)
    val feedUrl = podcastRow?.feedUrl ?: bookmarks.firstOrNull()?.feedUrl.orEmpty()
    val termsRow by remember(feedUrl) { if (feedUrl.isBlank()) kotlinx.coroutines.flow.flowOf(null) else vm.podcastTermsRow(feedUrl) }
        .collectAsStateWithLifecycle(null)
    val fixes = remember(termsRow?.fixesJson) { Spelling.fixesFromJson(termsRow?.fixesJson) }
    var correcting by remember { mutableStateOf<String?>(null) }
    var fixedWord by remember { mutableStateOf<Pair<String, String>?>(null) } // original to shown

    val isLoaded = now.episodeId == episodeId
    val title = item?.episode?.title ?: bookmarks.firstOrNull()?.episodeTitle ?: "Transcript"
    val podcastTitle = item?.podcastTitle ?: bookmarks.firstOrNull()?.podcastTitle.orEmpty()
    val state = transcribing[episodeId]
    val book = com.earshot.app.data.books.Books.isBook(episodeId) // B4: text by the chapter

    // A feed transcript that isn't saved yet: fetch it now.
    LaunchedEffect(episodeId, item?.episode?.transcriptUrl) {
        if (item?.episode?.transcriptUrl != null) vm.fetchFeedTranscript(episodeId)
        loaded = true
    }

    if (speakerLab && transcript != null) {
        val speakers = remember(transcript) { SpeakerNames.speakers(transcript.segments) }
        SpeakerLabDialog(episodeId, speakers, { SpeakerNames.label(it, speakerNames, guessedNames) }) { speakerLab = false }
    }
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val feed = bookmarks.firstOrNull()?.feedUrl.orEmpty()
                        val podcastId = item?.episode?.podcastId
                        PodcastLink(
                            podcastTitle,
                            when {
                                podcastId != null -> ({ vm.openPodcastPage(podcastId) })
                                feed.isNotBlank() -> ({ vm.openPodcastByFeed(feed) })
                                else -> null
                            },
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { vm.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (isLoaded) {
                        IconButton(onClick = vm::bookmarkNow) {
                            Icon(Icons.Outlined.BookmarkAdd, contentDescription = "Bookmark this moment")
                        }
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            if (transcript != null) {
                                DropdownMenuItem(text = { Text("Export transcript (Markdown)") }, onClick = { menu = false; vm.exportTranscript(episodeId) })
                            }
                            if (bookmarks.isNotEmpty()) {
                                DropdownMenuItem(text = { Text("Export bookmarks (Markdown)") }, onClick = { menu = false; vm.exportEpisodeBookmarks(episodeId) })
                            }
                            if (transcript == null && item != null && state == null) {
                                DropdownMenuItem(text = { Text(if (book) "Choose chapters to transcribe" else "Transcribe") }, onClick = { menu = false; vm.transcribeWithGemini(episodeId) })
                            }
                            // Own transcript: the feed's can leave out the ads (Behind the Bastards), so make one
                            // with Deepgram from the real audio. It replaces the feed one; ads are found again.
                            if (transcript != null && item != null && (state == null || state is TranscribeState.Failed)) {
                                DropdownMenuItem(
                                    text = { Text(if (book) "Chapters, summaries and more" else if (transcript.source == Transcripts.SOURCE_DEEPGRAM) "Transcribe again with Deepgram" else "Make my own transcript (Deepgram)") },
                                    onClick = { menu = false; vm.transcribeWithGemini(episodeId) },
                                )
                            }
                            // Phase 24 (lab): only when switched on in Settings.
                            if (transcript != null && com.earshot.app.playback.SpeakerLab.enabled(context)) {
                                DropdownMenuItem(text = { Text("Speaker levels (lab)") }, onClick = { menu = false; speakerLab = true })
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            val t = transcript
            if (!stored.first) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
                return@Box
            }
            if (t == null) {
                NoTranscript(
                    book = book,
                    hasFeedTranscript = item?.episode?.transcriptUrl != null,
                    fetching = vm.fetchingTranscript || !loaded,
                    feedError = vm.feedTranscriptError,
                    inLibrary = item != null,
                    state = state,
                    onRetryFeed = { vm.fetchFeedTranscript(episodeId) },
                    onTranscribe = { vm.transcribeWithGemini(episodeId) },
                    onCancel = { vm.cancelTranscription(episodeId) },
                )
                return@Box
            }
            val segments = t.segments
            val current = if (isLoaded && t.timed) TranscriptFormat.indexAt(segments, now.positionMs) else -1
            val focusIndex = remember(t, focusMs) { if (focusMs != null && t.timed) TranscriptFormat.indexAt(segments, focusMs).coerceAtLeast(0) else -1 }
            val bookmarkAt = remember(bookmarks, segments) {
                if (!t.timed) emptyMap() else bookmarks.groupBy { TranscriptFormat.indexAt(segments, it.positionMs).coerceAtLeast(0) }
            }
            val list = rememberLazyListState(initialFirstVisibleItemIndex = (if (focusIndex >= 0) focusIndex else current).coerceAtLeast(0).let { (it - 2).coerceAtLeast(0) })
            var follow by remember { mutableStateOf(focusMs == null) }

            // Scrolling by hand stops following along.
            LaunchedEffect(list) {
                list.interactionSource.interactions.collect { if (it is DragInteraction.Start) follow = false }
            }
            LaunchedEffect(current, follow) {
                if (follow && current >= 0) list.animateScrollToItem((current + 1 - 2).coerceAtLeast(0))
            }

            LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                item(key = "source") {
                    Text(
                        Transcripts.sourceLabel(t.source) +
                            (if (book) " · only the chapters you picked" else "") +
                            (if (!t.timed) " · no timings, so lines can't be played or followed" else " · tap a line to play from there") +
                            (if (podcastId != null) " · long-press a word to correct it" else ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                // Own transcript: progress while Deepgram replaces the transcript shown here.
                if (state != null) {
                    item(key = "own") {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                when (state) {
                                    is TranscribeState.Failed -> "Making your own transcript failed: ${state.message}"
                                    is TranscribeState.Running -> "Making your own transcript with Deepgram…"
                                    TranscribeState.Waiting -> "Your own transcript is waiting to start…"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state is TranscribeState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            if (state is TranscribeState.Failed) {
                                TextButton(onClick = { vm.transcribeWithGemini(episodeId) }) { Text("Try again") }
                            } else {
                                TextButton(onClick = { vm.cancelTranscription(episodeId) }) { Text("Cancel") }
                            }
                        }
                    }
                }
                itemsIndexed(segments, key = { i, _ -> i }) { i, seg ->
                    val active = i == current
                    val focused = i == focusIndex
                    val prevSpeaker = segments.getOrNull(i - 1)?.speaker
                    val marks = bookmarkAt[i].orEmpty()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(
                                when {
                                    active -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                    focused -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f)
                                    else -> MaterialTheme.colorScheme.surface
                                },
                            )
                            .then(if (t.timed) Modifier.clickable { follow = true; vm.playAt(episodeId, seg.startMs, com.earshot.app.data.history.JumpCause.TRANSCRIPT) } else Modifier)
                            .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        if (t.timed) {
                            Text(
                                formatClock(seg.startMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(52.dp).padding(top = 2.dp),
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            if (seg.speaker != null && seg.speaker != prevSpeaker) {
                                // Phase 18: tap a speaker's name to rename them (in this episode).
                                Text(
                                    SpeakerNames.label(seg.speaker, speakerNames, guessedNames),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clickable(onClickLabel = "Rename speaker") { renaming = seg.speaker },
                                )
                            }
                            // Row 33 (E2): long-press a word for "Correct to…"; fixed words are underlined,
                            // with what the transcript said listed underneath.
                            FixedText(
                                text = seg.text,
                                fixes = fixes,
                                color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.87f),
                                onTap = if (t.timed) ({ follow = true; vm.playAt(episodeId, seg.startMs, com.earshot.app.data.history.JumpCause.TRANSCRIPT) }) else null,
                                onLongPressWord = if (podcastId != null) ({ w -> correcting = w }) else null,
                                onLongPressFixed = { original, shown -> fixedWord = original to shown },
                            )
                        }
                        if (marks.isNotEmpty()) {
                            IconButton(onClick = { editing = marks.first() }, modifier = Modifier.size(48.dp)) {
                                Icon(
                                    Icons.Filled.Bookmark,
                                    contentDescription = "Bookmark at ${formatClock(marks.first().positionMs)}",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
                item(key = "end") { Spacer(Modifier.height(80.dp)) }
            }

            if (isLoaded && t.timed && !follow) {
                ExtendedFloatingActionButton(
                    onClick = { follow = true },
                    icon = { Icon(Icons.Outlined.MyLocation, null) },
                    text = { Text("Follow") },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                )
            }
        }
    }

    renaming?.let { sp ->
        RenameSpeakerDialog(
            current = speakerNames[sp] ?: guessedNames[sp].orEmpty(),
            fallback = com.earshot.app.data.transcript.TranscriptFormat.speakerName(sp),
            people = people.map { it.name },
            onDismiss = { renaming = null },
            onSave = { name ->
                SpeakerNames.set(context, episodeId, sp, name)
                renaming = null
            },
        )
    }
    editing?.let { b ->
        BookmarkDialog(vm, b, transcript, onDismiss = { editing = null })
    }
    val pid = podcastId
    correcting?.let { w ->
        if (pid != null) {
            val text = remember(transcript) { transcript?.segments?.joinToString("\n") { it.text }.orEmpty() }
            CorrectWordDialog(vm, pid, podcastTitle, w, text, onDismiss = { correcting = null })
        }
    }
    fixedWord?.let { (original, shown) ->
        FixedWordDialog(
            original = original,
            shown = shown,
            podcastTitle = podcastTitle,
            onRemove = { if (pid != null) vm.removeWordFix(pid, original) },
            onDismiss = { fixedWord = null },
        )
    }
}

/**
 * Row 33 (E2): a transcript line with the show's word fixes applied. A fixed word is underlined in the
 * accent colour and what the transcript said is listed under the line. Long-press a word to correct it
 * (or, on a fixed word, to see the original); a tap plays from the line, as before.
 */
@Composable
private fun FixedText(
    text: String,
    fixes: List<Spelling.Fix>,
    color: androidx.compose.ui.graphics.Color,
    onTap: (() -> Unit)?,
    onLongPressWord: ((String) -> Unit)?,
    onLongPressFixed: (original: String, shown: String) -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    val pieces = remember(text, fixes) { Spelling.apply(text, fixes) }
    val shown = remember(pieces, accent) {
        androidx.compose.ui.text.buildAnnotatedString {
            for (p in pieces) {
                if (p.original == null) {
                    append(p.text)
                } else {
                    val start = length
                    withStyle(androidx.compose.ui.text.SpanStyle(color = accent, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)) {
                        append(p.text)
                    }
                    addStringAnnotation(FIXED_TAG, p.original, start, length)
                }
            }
        }
    }
    var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val currentTap by androidx.compose.runtime.rememberUpdatedState(onTap)
    val currentWord by androidx.compose.runtime.rememberUpdatedState(onLongPressWord)
    val currentFixed by androidx.compose.runtime.rememberUpdatedState(onLongPressFixed)
    Column {
        Text(
            shown,
            style = MaterialTheme.typography.bodyMedium,
            color = color,
            onTextLayout = { layout = it },
            modifier = Modifier.pointerInput(shown) {
                detectTapGestures(
                    onTap = { currentTap?.invoke() },
                    onLongPress = { pos ->
                        val l = layout ?: return@detectTapGestures
                        if (shown.isEmpty()) return@detectTapGestures
                        val offset = l.getOffsetForPosition(pos).coerceIn(0, shown.length - 1)
                        val fixed = shown.getStringAnnotations(FIXED_TAG, offset, offset + 1).firstOrNull()
                        if (fixed != null) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            currentFixed(fixed.item, shown.text.substring(fixed.start, fixed.end))
                            return@detectTapGestures
                        }
                        val onWord = currentWord ?: return@detectTapGestures
                        val range = l.getWordBoundary(offset)
                        val word = Spelling.cleanWord(shown.text.substring(range.start, range.end))
                        if (word.isNotEmpty()) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onWord(word)
                        }
                    },
                )
            },
        )
        val originals = remember(pieces) { pieces.mapNotNull { p -> p.original?.let { it to p.text } }.distinct() }
        if (originals.isNotEmpty()) {
            Text(
                originals.joinToString(" · ") { (o, n) -> "\u201c$o\u201d \u2192 $n" },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private const val FIXED_TAG = "fixed"

@Composable
private fun NoTranscript(
    book: Boolean,
    hasFeedTranscript: Boolean,
    fetching: Boolean,
    feedError: String?,
    inLibrary: Boolean,
    state: TranscribeState?,
    onRetryFeed: () -> Unit,
    onTranscribe: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        when {
            state is TranscribeState.Waiting || state is TranscribeState.Running -> {
                val running = state as? TranscribeState.Running
                Text("Transcribing with Deepgram", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                if (running != null && running.parts > 0) {
                    LinearProgressIndicator(progress = { running.part.toFloat() / running.parts }, modifier = Modifier.fillMaxWidth(0.7f))
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Part ${minOf(running.part + 1, running.parts)} of ${running.parts}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(0.7f))
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "You can leave this page or the app; it carries on and the transcript appears here when it's done.",
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = onCancel) { Text("Cancel") }
            }
            hasFeedTranscript && fetching -> {
                CircularProgressIndicator()
                Spacer(Modifier.height(8.dp))
                Text("Getting the podcast's transcript…", style = MaterialTheme.typography.bodyMedium)
            }
            hasFeedTranscript && feedError != null -> {
                Text("Couldn't get the podcast's transcript", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(feedError, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onRetryFeed) { Text("Try again") }
                    if (inLibrary) Button(onClick = onTranscribe) { Text("Transcribe") }
                }
            }
            else -> {
                if (state is TranscribeState.Failed) {
                    Text("Transcribing didn't work", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(state.message, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.error)
                } else {
                    Text(if (book) "No chapters transcribed yet" else "No transcript for this episode", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (book && inLibrary) "Pick chapters of this book for Deepgram to transcribe. You see what it costs first, and the text stays on this phone."
                        else if (inLibrary) "The podcast doesn't publish one. Deepgram can make one (uses your free credit; about a minute)."
                        else "This episode isn't in your library any more, so it can't be transcribed.",
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (inLibrary) {
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onTranscribe) {
                        Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (state is TranscribeState.Failed) "Try again" else if (book) "Choose chapters" else "Transcribe")
                    }
                }
            }
        }
    }
}

/** Phase 18: name a transcript speaker; the episode's people are offered as one-tap choices. */
@Composable
private fun RenameSpeakerDialog(current: String, fallback: String, people: List<String>, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename $fallback") },
        text = {
            Column {
                androidx.compose.material3.OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(60) },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (people.isNotEmpty()) {
                    Text("In this episode", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp))
                    people.forEach { p ->
                        androidx.compose.material3.TextButton(onClick = { name = p }) { Text(p) }
                    }
                }
                Text("Leave it empty to go back to \"$fallback\".", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { onSave(name) }) { Text("Save") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
