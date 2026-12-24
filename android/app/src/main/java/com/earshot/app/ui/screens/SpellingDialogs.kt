package com.earshot.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earshot.app.data.db.Podcast
import com.earshot.app.data.transcript.Spelling
import com.earshot.app.ui.AppViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map

/**
 * Row 33 (E1): a show's "Names and terms", one per line. Sent to Deepgram as key terms when one of
 * its episodes is transcribed, so names come out spelt right. Until edited, it's the list suggested
 * from the show's title, author and hosts. Its word fixes (E2) are listed below, collapsed.
 */
@Composable
fun NamesAndTermsDialog(vm: AppViewModel, podcast: Podcast, onDismiss: () -> Unit) {
    val stored by remember(podcast.feedUrl) { vm.podcastTermsRow(podcast.feedUrl).map { true to it } }
        .collectAsStateWithLifecycle(false to null)
    if (!stored.first) return
    val show = remember(stored, podcast) { vm.podcastTerms.showTerms(podcast, stored.second) }
    var text by remember(stored.first) { mutableStateOf(show.terms.joinToString("\n")) }
    var fixesOpen by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Names and terms") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Deepgram uses these to spell names right in new transcripts of ${podcast.title}. " +
                        "Key terms cost a little more Deepgram credit per transcript; clear the list to send none.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(4000) },
                    label = { Text("One per line") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 120.dp, max = 260.dp),
                )
                Text(
                    if (show.edited) "Your list." else "Suggested from the show's title, author and hosts.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                if (show.edited || text != show.suggested.joinToString("\n")) {
                    TextButton(onClick = { text = show.suggested.joinToString("\n") }) { Text("Use the suggested list") }
                }
                if (show.fixes.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().clickable { fixesOpen = !fixesOpen }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Word fixes (${show.fixes.size}) ${if (fixesOpen) "▴" else "▾"}",
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    if (fixesOpen) {
                        Text(
                            "Shown in place of the transcript's word in every episode of this show. Long-press a word in a transcript to add one.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        show.fixes.forEach { f ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${f.from} → ${f.to}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { vm.removeWordFix(podcast.id, f.from) }) { Text("Remove") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val lines = text.split('\n')
                if (!show.edited && Spelling.mergeTerms(emptyList(), lines) == show.suggested) {
                    onDismiss() // unchanged suggestion: keep following the show's own details
                } else {
                    vm.saveTerms(podcast.id, lines)
                    onDismiss()
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * Row 33 (E2): "Correct to…" for a long-pressed transcript word, with a preview of how many places it
 * changes ("37 places in this episode, 212 in this show"). The fix is shown in place of the word in
 * every transcript of the show (the original kept underneath) and joins the show's Names and terms.
 */
@Composable
fun CorrectWordDialog(
    vm: AppViewModel,
    podcastId: Long,
    podcastTitle: String,
    word: String,
    episodeText: String,
    onDismiss: () -> Unit,
) {
    var from by remember(word) { mutableStateOf(Spelling.cleanWord(word)) }
    var to by remember(word) { mutableStateOf(Spelling.cleanWord(word)) }
    val inEpisode = remember(from, episodeText) { Spelling.count(episodeText, from) }
    val inShow by produceState<Int?>(null, from, podcastId) {
        value = null
        delay(250) // let typing settle
        value = vm.podcastTerms.countInShow(podcastId, from)
    }
    val ok = Spelling.normalize(from).isNotEmpty() && to.isNotBlank() && Spelling.normalize(from) != to.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Correct to…") },
        text = {
            Column {
                OutlinedTextField(
                    value = from,
                    onValueChange = { from = it.take(60) },
                    label = { Text("The transcript says") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = to,
                    onValueChange = { to = it.take(60) },
                    label = { Text("Correct to") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Text(
                    when {
                        Spelling.normalize(from).isEmpty() -> ""
                        else -> "${places(inEpisode)} in this episode, " +
                            (inShow?.let { "${places(it)} in this show" } ?: "counting the show…")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Text(
                    "Whole words only, any capitals. Shown in every transcript of $podcastTitle (the original stays " +
                        "underneath) and added to its Names and terms, so new transcripts spell it right.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = ok, onClick = { vm.addWordFix(podcastId, Spelling.normalize(from), to.trim()); onDismiss() }) { Text("Correct") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A long-pressed word that a fix replaced: what the transcript said, with Remove. */
@Composable
fun FixedWordDialog(original: String, shown: String, podcastTitle: String, onRemove: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(shown) },
        text = {
            Text(
                "The transcript said “$original”. Your fix shows “$shown” in every transcript of $podcastTitle.",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = { TextButton(onClick = { onRemove(); onDismiss() }) { Text("Remove this fix") } },
    )
}

private fun places(n: Int) = if (n == 1) "1 place" else "$n places"
