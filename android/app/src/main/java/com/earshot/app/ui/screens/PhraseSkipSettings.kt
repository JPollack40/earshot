package com.earshot.app.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earshot.app.data.ai.MutedTopics
import com.earshot.app.ui.AppViewModel

/** Phase 19: Settings > AI from transcripts: the Skip intro button (A5) and the muted topics (A6). Both sync. */
@Composable
fun PhraseSkipSettings(vm: AppViewModel, divider: @Composable () -> Unit) {
    val introOn by vm.skipIntro.collectAsStateWithLifecycle()
    SettingRow(
        title = "Skip intro button",
        subtitle = "Learns the opening words a show repeats, from the transcripts of at least three of its episodes, and shows a " +
            "Skip intro button there. Nothing is skipped by itself.",
        onClick = { vm.updateSkipIntro(!introOn) },
        checked = introOn,
    ) { Switch(checked = introOn, onCheckedChange = null) }
    divider()

    val topics by vm.mutedTopics.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(false) }
    SettingRow(
        title = "Muted topics",
        subtitle = if (topics.isEmpty()) {
            "Name topics you'd rather not hear, such as \u201Cspoilers for Severance\u201D. Find ads then also looks for them, and a Skip topic button shows there."
        } else {
            topics.joinToString()
        },
        onClick = { editing = true },
    ) { Text(if (topics.isEmpty()) "Add" else "Edit") }
    divider()

    if (editing) {
        var text by remember { mutableStateOf(topics.joinToString("\n")) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Muted topics") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    label = { Text("One per line, up to ${MutedTopics.MAX}") },
                    supportingText = { Text("Sent to Google Gemini with the transcript when you tap Find ads or Look for muted topics.") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.updateMutedTopics(MutedTopics.parse(text))
                    editing = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
        )
    }
}
