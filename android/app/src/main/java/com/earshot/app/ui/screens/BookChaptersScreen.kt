@file:OptIn(ExperimentalMaterial3Api::class)

package com.earshot.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earshot.app.data.ai.AiKinds
import com.earshot.app.data.books.BookChapter
import com.earshot.app.data.books.BookPlan
import com.earshot.app.data.books.BookTexts
import com.earshot.app.data.books.Stretch
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.ui.AppViewModel
import com.earshot.app.ui.Screen
import com.earshot.app.ui.formatClock
import com.earshot.app.ui.formatDuration

/** Audiobooks B4: everything a chapter row needs to know. */
private data class BookState(
    /** Null while the book's files are being read. */
    val chapters: List<BookChapter>?,
    val done: Map<String, List<Stretch>>,
    /** True when the book has Names and terms, which cost extra. */
    val keyterms: Boolean,
) {
    fun missingMs(c: BookChapter) = BookPlan.missing(done[c.episodeId].orEmpty(), c.startMs, c.endMs).sumOf { it.lengthMs }
    fun price(ms: Long) = BookPlan.price(ms, keyterms)
}

@Composable
private fun rememberBookState(vm: AppViewModel, podcastId: Long, parts: List<EpisodeWithPodcast>): BookState {
    val ids = parts.map { it.episode.id }
    val chapters by produceState<List<BookChapter>?>(null, podcastId, ids) {
        if (ids.isNotEmpty()) value = vm.bookText.texts.chapters(podcastId)
    }
    val keyterms by produceState(false, ids) { value = parts.firstOrNull()?.let { vm.bookText.texts.keyterms(it).isNotEmpty() } == true }
    val done by remember(podcastId) { vm.bookText.texts.observeDone(podcastId) }.collectAsStateWithLifecycle(emptyMap())
    return BookState(chapters, done, keyterms)
}

/** On a book's page: how many chapters have text, and the way to the list. */
@Composable
internal fun BookChaptersLink(vm: AppViewModel, podcastId: Long) {
    val wanted by vm.bookText.texts.wanted.collectAsStateWithLifecycle()
    val done by remember(podcastId) { vm.bookText.texts.observeDone(podcastId) }.collectAsStateWithLifecycle(emptyMap())
    val doneMs = done.values.sumOf { list -> list.sumOf { it.lengthMs } }
    val waiting = wanted.count { it.podcastId == podcastId }
    Column(
        Modifier.fillMaxWidth().clickable { vm.navigate(Screen.BookChapters(podcastId)) }.padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text("Chapter transcripts and AI", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Text(
            when {
                waiting > 0 -> "Transcribing, $waiting chapter${if (waiting == 1) "" else "s"} to go"
                doneMs > 0 -> "${formatDuration(doneMs)} transcribed. Summaries, who's who, the story so far"
                else -> "Read, search and summarise the chapters you pick"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
}

/**
 * A book's chapters. Tick the ones to transcribe: the bar below adds up what they cost before anything is
 * sent. A transcribed chapter opens its summary, who's who and text.
 */
@Composable
fun BookChaptersScreen(vm: AppViewModel, podcastId: Long) {
    val model = vm.bookText
    val books by vm.books.collectAsStateWithLifecycle()
    val title = books.firstOrNull { it.podcast.id == podcastId }?.podcast?.title.orEmpty()
    val parts by remember(podcastId) { vm.bookParts(podcastId) }.collectAsStateWithLifecycle(emptyList())
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val state = rememberBookState(vm, podcastId, parts)
    val wanted by model.texts.wanted.collectAsStateWithLifecycle()
    val problem by model.texts.problem.collectAsStateWithLifecycle()
    var picked by rememberSaveable(podcastId) { mutableStateOf(emptyList<String>()) }
    var confirm by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<BookChapter?>(null) }

    val waiting = remember(wanted) { wanted.map { it.chapter.key }.toSet() }
    val chapters = state.chapters.orEmpty()
    val todo = chapters.filter { state.missingMs(it) > 0 && it.key !in waiting }
    val chosen = todo.filter { it.key in picked }
    val chosenMs = chosen.sumOf(state::missingMs)
    /** The first chapter she hasn't finished: "from here on" starts with it. */
    val hereIndex = remember(chapters, parts, now.episodeId) {
        val at = parts.firstOrNull { it.episode.id == now.episodeId } ?: parts.firstOrNull { !it.episode.played }
        val ms = if (at?.episode?.id == now.episodeId) now.positionMs else at?.episode?.positionMs ?: 0L
        chapters.indexOfFirst { it.episodeId == at?.episode?.id && ms < it.endMs }.coerceAtLeast(0)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Chapters", style = MaterialTheme.typography.titleSmall)
                        Text(title, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
        bottomBar = {
            if (chosen.isNotEmpty()) {
                Surface(tonalElevation = 3.dp) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${chosen.size} chapter${if (chosen.size == 1) "" else "s"}, ${formatDuration(chosenMs)}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(state.price(chosenMs), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Button(onClick = { confirm = true }) { Text("Transcribe") }
                    }
                }
            }
        },
    ) { padding ->
        if (state.chapters == null) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(
                        "Tick chapters to transcribe with Deepgram (${state.price(3_600_000)} an hour from your credit). Only their sound " +
                            "is sent, and the text stays on this phone. Tap a finished chapter for its summary, who's who and text.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp)) }
                    if (wanted.any { it.podcastId == podcastId }) {
                        TextButton(onClick = { model.texts.cancel(podcastId) }) { Text("Stop transcribing") }
                    }
                    if (todo.isNotEmpty()) {
                        val ahead = todo.filter { chapters.indexOf(it) >= hereIndex }.take(3)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (ahead.isNotEmpty()) {
                                AssistChip(onClick = { picked = ahead.map { it.key } }, label = { Text(if (ahead.size == 1) "Next one" else "Next ${ahead.size}") })
                            }
                            AssistChip(onClick = { picked = todo.map { it.key } }, label = { Text("All ${todo.size} left") })
                            if (chosen.isNotEmpty()) AssistChip(onClick = { picked = emptyList() }, label = { Text("None") })
                        }
                    }
                }
            }
            if (chapters.isEmpty()) {
                item { Text("Earshot couldn't read this book's length, so there are no chapters to show.", Modifier.padding(16.dp)) }
            }
            itemsIndexed(chapters, key = { _, c -> c.key }) { i, c ->
                if (c.part != null && chapters.getOrNull(i - 1)?.part != c.part) {
                    Text(c.part, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
                }
                val missing = state.missingMs(c)
                ChapterRow(
                    chapter = c,
                    detail = when {
                        c.key in waiting -> if (wanted.firstOrNull()?.chapter?.key == c.key) "Transcribing now" else "Waiting"
                        missing == 0L -> "Transcribed"
                        missing < c.lengthMs -> "Partly done, ${state.price(missing)} for the rest"
                        else -> state.price(missing)
                    },
                    here = i == hereIndex,
                    done = missing == 0L,
                    busy = c.key in waiting,
                    ticked = c.key in picked,
                    onClick = {
                        when {
                            missing == 0L -> open = c
                            c.key !in waiting -> picked = if (c.key in picked) picked - c.key else picked + c.key
                        }
                    },
                )
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (confirm && chosen.isNotEmpty()) {
        // What goes up is about the same share of the files as of the time.
        val bytes = chosen.sumOf { c ->
            val e = parts.firstOrNull { it.episode.id == c.episodeId }?.episode
            if (e == null || e.durationMs <= 0) 0L else (e.enclosureBytes.toDouble() * state.missingMs(c) / e.durationMs).toLong()
        }
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(if (chosen.size == 1) "Transcribe this chapter?" else "Transcribe ${chosen.size} chapters?") },
            text = {
                Text(
                    "${formatDuration(chosenMs)} of audio costs ${state.price(chosenMs)} of your Deepgram credit" +
                        (if (state.keyterms) ", with this book's Names and terms" else "") + "." +
                        (if (bytes >= 1_000_000) " It sends about ${bytes / 1_000_000} MB from this phone" else "") +
                        (if (bytes >= 1_000_000) (if (vm.downloadWifiOnly) ", over Wi-Fi only." else ", over any network.") else "") +
                        " You can stop at any time and keep what's done.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    model.transcribe(podcastId, chosen)
                    picked = emptyList()
                }) { Text("Transcribe") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
    open?.let { c ->
        val e = parts.firstOrNull { it.episode.id == c.episodeId }?.episode
        val heard = when {
            e == null -> false
            now.episodeId == c.episodeId -> now.positionMs >= c.endMs - END_SLACK_MS
            else -> e.played || e.positionMs >= c.endMs - END_SLACK_MS
        }
        AlertDialog(
            onDismissRequest = { open = null },
            confirmButton = { TextButton(onClick = { open = null }) { Text("Close") } },
            title = { Text(c.title) },
            text = {
                Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                    ChapterAi(vm, c, title, heard, onLeave = { open = null })
                }
            },
        )
    }
}

/** A chapter counts as heard a little before its end (closing music, a pause). */
private const val END_SLACK_MS = 20_000L

@Composable
private fun ChapterRow(chapter: BookChapter, detail: String, here: Boolean, done: Boolean, busy: Boolean, ticked: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = done || !busy, onClick = onClick).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                chapter.title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (here) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                formatDuration(chapter.lengthMs) + " · " + detail + if (here) " · you're here" else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            when {
                busy -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                done -> Icon(Icons.Filled.CheckCircle, contentDescription = "Transcribed", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                else -> Checkbox(checked = ticked, onCheckedChange = { onClick() })
            }
        }
    }
}

/** A transcribed chapter's summary and who's who, made on request and kept on this phone. */
@Composable
private fun ChapterAi(vm: AppViewModel, chapter: BookChapter, bookTitle: String, heard: Boolean, onLeave: () -> Unit) {
    val model = vm.bookText
    val made by remember(chapter.key) { model.texts.observeAi(chapter) }.collectAsStateWithLifecycle(BookTexts.ChapterAi())
    val jump: (Long) -> Unit = { ms -> model.play(chapter.episodeId, ms) }
    fun busy(kind: String) = "${chapter.key}|$kind" in model.making
    // Not finished yet: what gives the chapter away waits for a tap.
    var reveal by remember(chapter.key, heard) { mutableStateOf(heard) }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { onLeave(); vm.navigate(Screen.TranscriptView(chapter.episodeId, focusMs = chapter.startMs)) }) { Text("Read the text") }
        TextButton(onClick = { jump(chapter.startMs) }) { Text("Play it") }
    }
    if (!reveal) {
        Text(
            "You haven't finished this chapter. Its summary and who's who cover all of it, so they give away what happens.",
            style = MaterialTheme.typography.bodySmall,
        )
        TextButton(onClick = { reveal = true }) { Text("Show them anyway") }
        return
    }
    Section("Summary")
    made.summary?.let { s ->
        Paragraphs(s.text)
        s.points.forEach { TimeRow(it.atMs, it.text, jump) }
    }
    MakeButton(if (made.summary == null) "Summarise this chapter" else "Summarise again", busy(AiKinds.SUMMARY)) { model.make(chapter, bookTitle, AiKinds.SUMMARY) }
    ErrorLine(model.makeErrors["${chapter.key}|${AiKinds.SUMMARY}"])

    Section("Who's who")
    val people = made.people
    when {
        people == null -> Text("The people and places in this chapter, going only by what it says.", style = MaterialTheme.typography.bodySmall)
        people.isEmpty() -> Text("No names were found in this chapter.", style = MaterialTheme.typography.bodySmall)
        else -> people.forEach { m -> TimeRow(m.atMs, m.name + if (m.note.isNotEmpty()) ": ${m.note}" else "", jump) }
    }
    MakeButton(if (people == null) "Find who's who" else "Find who's who again", busy(AiKinds.MENTIONS)) { model.make(chapter, bookTitle, AiKinds.MENTIONS) }
    ErrorLine(model.makeErrors["${chapter.key}|${AiKinds.MENTIONS}"])
    Text(
        "Made by Gemini from the transcript. Names may be spelt wrong, and it can make mistakes.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 10.dp),
    )
}

@Composable
private fun Paragraphs(text: String) {
    text.split("\n").filter { it.isNotBlank() }.forEach {
        Text(it.trim(), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 6.dp))
    }
}

@Composable
private fun ErrorLine(message: String?) {
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
}

/**
 * The player's AI dialog for an audiobook (B4): the story so far and questions, from only the transcribed
 * chapters she has heard, and the chapter that's playing.
 */
@Composable
internal fun BookAiDialog(vm: AppViewModel, item: EpisodeWithPodcast, onDismiss: () -> Unit) {
    val model = vm.bookText
    val podcastId = item.episode.podcastId
    val parts by remember(podcastId) { vm.bookParts(podcastId) }.collectAsStateWithLifecycle(emptyList())
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val state = rememberBookState(vm, podcastId, parts)
    val wanted by model.texts.wanted.collectAsStateWithLifecycle()
    val problem by model.texts.problem.collectAsStateWithLifecycle()
    val position = if (now.episodeId == item.episode.id) now.positionMs else item.episode.positionMs
    val chapter = state.chapters?.lastOrNull { it.episodeId == item.episode.id && it.startMs <= position }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("From the book") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "Made by Gemini from the chapters you had transcribed. It can make mistakes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Section("The story so far")
                Text("Only what you've heard and had transcribed, so nothing is given away.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MakeButton("Recap so far", model.recapping) { model.recap(item) }
                    MakeButton("Last 10 minutes", model.recapping) { model.recap(item, lastMinutes = 10) }
                }
                ErrorLine(model.recapError)
                model.recap?.takeIf { it.podcastId == podcastId }?.let { r ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (r.lastMinutes > 0) "The last ${r.lastMinutes} minutes"
                        else if (r.cutAtMs != null) "From ${formatClock(r.cutAtMs)} to ${formatClock(r.upToMs)} (about 4 hours of talk is the most it can read)"
                        else "Up to ${formatClock(r.upToMs)}" + if (r.upToMs - r.coveredMs > 60_000) ", from the ${formatDuration(r.coveredMs)} that's transcribed" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Paragraphs(r.text.text)
                    r.text.points.forEach { TimeRow(it.atMs, it.text) { ms -> model.playBookTime(r.parts, ms) } }
                }

                Section("Ask about the book")
                OutlinedTextField(
                    value = model.question,
                    onValueChange = { model.question = it },
                    placeholder = { Text("e.g. Who is this again?") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3,
                )
                MakeButton("Ask", model.asking) { model.ask(item) }
                ErrorLine(model.askError)
                model.answer?.takeIf { it.podcastId == podcastId }?.let { a ->
                    Spacer(Modifier.height(6.dp))
                    Text(a.text.question, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Paragraphs(a.text.answer)
                    a.cutAtMs?.let { Text("It only looked back as far as ${formatClock(it)}.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    a.text.quotes.forEach { q -> QuoteRow(q) { ms -> model.playBookTime(a.parts, ms) } }
                }

                Section("This chapter")
                if (chapter == null) {
                    Text(if (state.chapters == null) "Reading the book's chapters…" else "No chapter here.", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(chapter.title, style = MaterialTheme.typography.bodyMedium)
                    val missing = state.missingMs(chapter)
                    when {
                        wanted.any { it.chapter.key == chapter.key } -> Text("Being transcribed. You can close this.", style = MaterialTheme.typography.bodySmall)
                        missing > 0 -> {
                            MakeButton("Transcribe it (${formatDuration(missing)}, ${state.price(missing)})", busy = false) { model.transcribe(podcastId, listOf(chapter)) }
                            ErrorLine(problem)
                        }
                        else -> ChapterAi(vm, chapter, item.podcastTitle, heard = position >= chapter.endMs - END_SLACK_MS, onLeave = onDismiss)
                    }
                }
                TextButton(onClick = { onDismiss(); vm.navigate(Screen.BookChapters(podcastId)) }, modifier = Modifier.padding(top = 8.dp)) {
                    Text("All chapters")
                }
            }
        },
    )
}
