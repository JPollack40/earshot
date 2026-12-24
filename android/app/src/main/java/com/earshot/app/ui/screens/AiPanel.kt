package com.earshot.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import com.earshot.app.data.ai.AnswerQuote
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.draw.alpha
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earshot.app.data.ai.AdSkip
import com.earshot.app.data.ai.AiKinds
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.ui.AppViewModel
import com.earshot.app.ui.formatClock

/**
 * "Skip ad" (phase 11): shown while a found ad plays, when ads are set to show a button. Phase 19: also "Skip intro"
 * for the show's usual intro, "Skip topic" for a muted topic, and the controls of a highlights preview.
 */
@Composable
fun SkipAdChip(vm: AppViewModel, modifier: Modifier = Modifier) {
    HighlightsChip(vm, modifier)
    val ad by vm.currentAd.collectAsStateWithLifecycle()
    val a = ad ?: return
    val to = if (a.endMs >= AdSkip.TO_END) "the end" else formatClock(a.endMs)
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        AssistChip(
            onClick = vm::skipAd,
            label = { Text(if (a.type == com.earshot.app.data.ai.AdSpan.INTRO) "${a.action} (to $to)" else "${a.action}: ${a.label} (to $to)") },
            leadingIcon = { Icon(Icons.Filled.FastForward, null, Modifier.size(18.dp)) },
            colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
            modifier = Modifier.padding(vertical = 2.dp),
        )
    }
}

/** Phase 19 (A7): "Highlight 2 of 6", with Keep playing from here and Stop, while a preview plays. */
@Composable
private fun HighlightsChip(vm: AppViewModel, modifier: Modifier) {
    val preview by vm.player.highlights.collectAsStateWithLifecycle()
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val h = preview?.takeIf { it.episodeId == now.episodeId } ?: return
    val i = com.earshot.app.data.ai.HighlightsPlan.index(h.ranges, now.positionMs)
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            "Highlight ${i + 1} of ${h.ranges.size}" + h.ranges.getOrNull(i)?.label?.takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 2,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(onClick = vm.player::keepFromHighlights, label = { Text("Keep playing from here") })
            AssistChip(onClick = vm.player::stopHighlights, label = { Text("Stop") })
        }
    }
}

/** Phase 19 (A7): the highlights played to the end: play the episode, queue it, or leave it. */
@Composable
fun HighlightsDoneDialog(vm: AppViewModel) {
    val done by vm.player.highlightsDone.collectAsStateWithLifecycle()
    val d = done ?: return
    AlertDialog(
        onDismissRequest = vm.player::clearHighlightsDone,
        title = { Text("That was the highlights") },
        text = { Text("Do you want the whole of \u201C${d.title}\u201D? Your place in it hasn't moved.") },
        confirmButton = { TextButton(onClick = { vm.afterHighlights(d.episodeId, play = true) }) { Text("Play it") } },
        dismissButton = {
            Row {
                TextButton(onClick = vm.player::clearHighlightsDone) { Text("No thanks") }
                TextButton(onClick = { vm.afterHighlights(d.episodeId, play = false) }) { Text("Add to queue") }
            }
        },
    )
}

/**
 * The "AI" dialog in the player (phase 11): a summary with key moments, chapters and ads, each
 * made from the playing episode's transcript on request. Times are tappable.
 */
@Composable
fun AiDialog(vm: AppViewModel, item: EpisodeWithPodcast, onDismiss: () -> Unit) {
    if (com.earshot.app.data.books.Books.isBook(item.episode.id)) {
        BookAiDialog(vm, item, onDismiss)
        return
    }
    val ai by vm.ai.collectAsStateWithLifecycle()
    val running by vm.aiRunning.collectAsStateWithLifecycle()
    val adSkip by vm.adSkip.collectAsStateWithLifecycle()
    val chapters by vm.chapters.collectAsStateWithLifecycle()
    val id = item.episode.id
    fun busy(kind: String) = "$id|$kind" in running
    // Own transcript: a feed transcript can leave out the ads, so offer one made by Deepgram.
    val transcript by remember(id) { vm.transcript(id) }.collectAsStateWithLifecycle(null)
    val transcribing by vm.transcribing.collectAsStateWithLifecycle()
    val jump: (Long) -> Unit = { ms -> vm.player.seekTo(ms, com.earshot.app.data.history.JumpCause.AI) }
    // Row 28 (A18): the copy being played vs. the audio the transcript was made from.
    val now by vm.player.state.collectAsStateWithLifecycle()
    val timingsOff = transcript?.let { t ->
        now.episodeId == id && com.earshot.app.data.transcript.TranscriptMatch.timingsOff(
            t.audioDurationMs, if (t.timed) t.segments.maxOfOrNull { it.endMs } ?: 0L else 0L, now.durationMs,
        )
    } == true

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("From the transcript") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "Made by Gemini from this episode's transcript (needs a timed transcript). It can make mistakes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // ---- Catch me up (phase 19, A2) ----
                Section("Catch me up")
                Text("A recap of only what you've heard so far, with no spoilers.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MakeButton(label = "Recap so far", busy = vm.recapping) { vm.catchMeUp(item) }
                    MakeButton(label = "Last 5 minutes", busy = vm.recapping) { vm.catchMeUp(item, lastMinutes = 5) }
                }
                vm.recapError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                vm.recapFor(id)?.let { (_, last, r) ->
                    Spacer(Modifier.height(6.dp))
                    Text(if (last > 0) "The last $last minutes" else "So far", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    r.text.split("\n").filter { it.isNotBlank() }.forEach {
                        Text(it.trim(), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 6.dp))
                    }
                    r.points.forEach { p -> TimeRow(p.atMs, p.text, jump) }
                }

                // ---- Ask about this episode (phase 13) ----
                Section("Ask about this episode")
                androidx.compose.material3.OutlinedTextField(
                    value = vm.askQuestion,
                    onValueChange = { vm.askQuestion = it },
                    placeholder = { Text("e.g. What did they say about sleep?") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = false,
                    maxLines = 3,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { vm.ask(item) }),
                )
                MakeButton(label = "Ask", busy = vm.asking) { vm.ask(item) }
                vm.askError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                vm.answerFor(id)?.let { a ->
                    Spacer(Modifier.height(6.dp))
                    Text(a.question, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    a.answer.split("\n").filter { it.isNotBlank() }.forEach {
                        Text(it.trim(), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 6.dp))
                    }
                    a.quotes.forEach { q -> QuoteRow(q, jump) }
                }

                // ---- Summary ----
                Section("Summary")
                val summary = ai.summary
                if (summary != null) {
                    summary.text.split("\n").filter { it.isNotBlank() }.forEach {
                        Text(it.trim(), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 6.dp))
                    }
                    summary.points.forEach { p -> TimeRow(p.atMs, p.text, jump) }
                }
                MakeButton(
                    label = if (summary == null) "Summarise this episode" else "Summarise again",
                    busy = busy(AiKinds.SUMMARY),
                ) { vm.generateAi(item, AiKinds.SUMMARY) }
                vm.aiErrors["$id|${AiKinds.SUMMARY}"]?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }

                // ---- Mentioned in this episode (phase 19, A4) ----
                Section("Mentioned in this episode")
                val mentions = ai.mentions
                when {
                    mentions == null -> Text("Books, films, people, places and podcasts they talk about, with the times.", style = MaterialTheme.typography.bodySmall)
                    mentions.isEmpty() -> Text("Nothing to look up was found in this episode.", style = MaterialTheme.typography.bodySmall)
                    else -> mentions.forEach { m ->
                        TimeRow(m.atMs, "${m.name} (${m.type})" + if (m.note.isNotEmpty()) ": ${m.note}" else "", jump)
                        if (m.type == "podcast") {
                            TextButton(onClick = { onDismiss(); vm.findShow(m.name) }, modifier = Modifier.padding(start = 44.dp)) { Text("Find this podcast") }
                        }
                    }
                }
                MakeButton(
                    label = if (mentions == null) "Find mentions" else "Find mentions again",
                    busy = busy(AiKinds.MENTIONS),
                ) { vm.generateAi(item, AiKinds.MENTIONS) }
                vm.aiErrors["$id|${AiKinds.MENTIONS}"]?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }

                // ---- Highlights (phase 19, A7) ----
                Section("Highlights")
                Text(
                    when {
                        ai.highlights == null -> "Plays only the key passages, about 5 minutes in all. Your place in the episode doesn't move."
                        ai.highlightsFromFeed -> "The show's own clips from this episode."
                        else -> "The key passages, back to back. Your place in the episode doesn't move."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                ai.highlights.orEmpty().forEach { h -> TimeRow(h.startMs, "${h.label.ifEmpty { "Highlight" }} (${formatClock(h.endMs - h.startMs)})", jump) }
                MakeButton(label = "Play the highlights", busy = vm.makingHighlights == id) { vm.playHighlights(item, onStarted = onDismiss) }
                if (ai.highlights != null) {
                    MakeButton(
                        label = if (ai.highlightsFromFeed) "Pick them from the transcript instead" else "Pick them again",
                        busy = vm.makingHighlights == id,
                    ) { vm.playHighlights(item, again = true, onStarted = onDismiss) }
                }
                vm.highlightsError?.takeIf { it.first == id }?.let { Text(it.second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }

                // ---- Usual intro (phase 19, A5) ----
                val intro by vm.intro.collectAsStateWithLifecycle()
                if (intro.isNotEmpty()) {
                    Section("Usual intro")
                    Text("Words this show repeats at the start of its episodes. A Skip intro button shows there.", style = MaterialTheme.typography.bodySmall)
                    intro.forEach { s -> TimeRow(s.startMs, "To ${formatClock(s.endMs)}", jump) }
                }

                // ---- Muted topics (phase 19, A6) ----
                val muted by vm.mutedTopics.collectAsStateWithLifecycle()
                Section("Muted topics")
                if (muted.isEmpty()) {
                    Text("Name topics in Settings > AI from transcripts, and a Skip topic button shows where they come up.", style = MaterialTheme.typography.bodySmall)
                } else {
                    val checked = ai.topics
                    val found = com.earshot.app.data.ai.MutedTopics.active(checked, muted)
                    val left = com.earshot.app.data.ai.MutedTopics.unchecked(muted, checked?.asked.orEmpty())
                    Text(
                        when {
                            checked == null -> "Not checked yet for: ${muted.joinToString()}."
                            left.isNotEmpty() -> "Not checked yet for: ${left.joinToString()}."
                            found.isEmpty() -> "None of your muted topics came up."
                            else -> "A Skip topic button shows at these places."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    found.forEach { s -> TimeRow(s.startMs, "${s.label} (${formatClock(s.endMs - s.startMs)})", jump) }
                    MakeButton(
                        label = if (checked == null) "Look for muted topics" else "Look again",
                        busy = busy(AiKinds.TOPICS),
                    ) { vm.generateAi(item, AiKinds.TOPICS) }
                    vm.aiErrors["$id|${AiKinds.TOPICS}"]?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }

                // ---- Chapters ----
                Section("Chapters")
                val generated = ai.chapters
                val hasOwn = chapters.isNotEmpty() && chapters.none { it.generated }
                Text(
                    when {
                        hasOwn -> "This episode has its own chapters (${chapters.size}), so generated ones aren't used."
                        generated != null -> "${generated.size} chapters made from the transcript. They're in the chapter list below the player."
                        else -> "This episode has no chapters. Make some from the transcript to navigate it and skip parts."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!hasOwn) {
                    MakeButton(
                        label = if (generated == null) "Make chapters" else "Make chapters again",
                        busy = busy(AiKinds.CHAPTERS),
                    ) { vm.generateAi(item, AiKinds.CHAPTERS) }
                    vm.aiErrors["$id|${AiKinds.CHAPTERS}"]?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }

                // ---- Ads ----
                Section("Ads")
                val ads = ai.ads
                when {
                    ads == null -> Text("Find ad reads and breaks so they can be skipped.", style = MaterialTheme.typography.bodySmall)
                    ads.isEmpty() -> Text("No ads were found in this episode.", style = MaterialTheme.typography.bodySmall)
                    else -> ads.forEach { a -> TimeRow(a.startMs, "${a.label} (${if (a.endMs >= AdSkip.TO_END) "to the end" else formatClock(a.endMs - a.startMs)})", jump) }
                }
                MakeButton(
                    label = if (ads == null) "Find ads" else "Find ads again",
                    busy = busy(AiKinds.ADS),
                ) { vm.generateAi(item, AiKinds.ADS) }
                vm.aiErrors["$id|${AiKinds.ADS}"]?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                if (timingsOff) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        com.earshot.app.data.transcript.TranscriptMatch.NOTE + " Redo the transcript from this copy's audio to line them up again " +
                            "(Deepgram, about 40 cents an hour; the ads are found again when it's done).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    MakeButton(label = "Redo the transcript", busy = transcribing[id] != null) { vm.transcribeWithGemini(id) }
                } else if (transcript?.source == com.earshot.app.data.transcript.Transcripts.SOURCE_FEED) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "This transcript came from the podcast's feed, which can leave out the ads. Make your own from the audio with Deepgram " +
                            "(about 40 cents an hour of audio from your credit); the ads are found again when it's done.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MakeButton(label = "Make my own transcript", busy = transcribing[id] != null) { vm.transcribeWithGemini(id) }
                }
                Spacer(Modifier.height(8.dp))
                Text("Found ads (all episodes)", style = MaterialTheme.typography.labelMedium)
                listOf(AdSkip.AUTO, AdSkip.BUTTON, AdSkip.OFF).forEach { mode ->
                    ChoiceLine(AdSkip.label(mode), selected = adSkip == mode) { vm.updateAdSkip(mode) }
                }
            }
        },
    )
}

@Composable
internal fun Section(title: String) {
    Spacer(Modifier.height(14.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Spacer(Modifier.height(8.dp))
    Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 4.dp))
}

@Composable
internal fun TimeRow(atMs: Long, text: String, onJump: (Long) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onJump(atMs) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(formatClock(atMs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(56.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    }
}

/**
 * Row 27 (A12): a quote from an answer, with a tick when the "ai" function found its words in the transcript near
 * its time, or greyed with "not found in the transcript" when it didn't. No mark from a function older than row 27.
 */
@Composable
internal fun QuoteRow(q: AnswerQuote, onJump: (Long) -> Unit) {
    val missing = q.found == false
    Row(
        Modifier.fillMaxWidth().clickable { onJump(q.atMs) }.padding(vertical = 4.dp).alpha(if (missing) 0.5f else 1f),
        verticalAlignment = Alignment.Top,
    ) {
        Text(formatClock(q.atMs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(56.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Top) {
                if (q.found == true) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = "Found in the transcript",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp).padding(end = 4.dp),
                    )
                }
                Text("\u201C${q.text}\u201D", style = MaterialTheme.typography.bodySmall)
            }
            if (missing) {
                Text(
                    "Not found in the transcript",
                    style = MaterialTheme.typography.labelSmall,
                    fontStyle = FontStyle.Italic,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun MakeButton(label: String, busy: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = !busy, modifier = Modifier.padding(top = 6.dp)) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text("Working…")
        } else {
            Text(label)
        }
    }
}

@Composable
private fun ChoiceLine(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        androidx.compose.material3.RadioButton(selected = selected, onClick = onClick)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}
