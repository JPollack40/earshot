package com.earshot.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earshot.app.BuildConfig
import com.earshot.app.data.labs.AdQuestions
import com.earshot.app.data.labs.Labs
import com.earshot.app.data.labs.LevelMemory
import com.earshot.app.ui.AppViewModel

/**
 * Row 39: Settings > Labs. Only on debug builds and for an owner account (see [Labs]); both trials are off until
 * turned on here. J2 asks about a skip after an episode; J5 learns levels and suggests, at most once a month.
 */
@Composable
fun LabsSettings(vm: AppViewModel, divider: @Composable () -> Unit) {
    val context = LocalContext.current
    val owner by vm.labsOwner.collectAsStateWithLifecycle()
    if (!Labs.visible(BuildConfig.DEBUG, owner)) return
    SectionHeader("Labs")
    Text(
        "Trials for you only. Friends' phones don't show this section.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )

    // J2
    val adOn by Labs.switch(context, Labs.AD_QUESTIONS).collectAsStateWithLifecycle()
    SettingRow(
        title = "Your skips teach the ad finder",
        subtitle = "After an episode ends (never during), one question at most: “You skipped 12:10 to 14:05. Was that an ad?” " +
            "Only for forward skips of 15 s to 4 min that found ads don't already cover. Yes adds it to that episode's found ads and the show's hint.",
        onClick = { Labs.set(context, Labs.AD_QUESTIONS, !adOn) },
    ) { Switch(checked = adOn, onCheckedChange = { Labs.set(context, Labs.AD_QUESTIONS, it) }) }
    val marked by vm.markedAds.collectAsStateWithLifecycle()
    if (marked.isNotEmpty()) {
        var open by remember { mutableStateOf(false) }
        TextButton(onClick = { open = !open }, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text("${marked.size} ${if (marked.size == 1) "ad" else "ads"} you marked ${if (open) "▴" else "▾"}")
        }
        if (open) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                val hints = AdQuestions.hints(marked)
                if (hints.isEmpty()) Text("No show has a hint yet (it takes two marked ads near the same time).", style = MaterialTheme.typography.bodySmall)
                hints.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            TextButton(onClick = vm::forgetMarkedAds, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Forget the ads I marked") }
        }
    }
    divider()

    // J5
    val levelOn by Labs.switch(context, Labs.LEVEL_MEMORY).collectAsStateWithLifecycle()
    SettingRow(
        title = "Level memory",
        subtitle = "Learns the speed, Smart Speed and Voice Boost you pick in the car, on earbuds and for each show, and the phone volume. " +
            "After a few weeks (10 sessions over 14 days, mostly the same) it suggests a Car profile or a show's own setting. " +
            "Nothing changes unless you say Yes; one suggestion a month at most. Kept on this phone.",
        onClick = { Labs.set(context, Labs.LEVEL_MEMORY, !levelOn) },
    ) { Switch(checked = levelOn, onCheckedChange = { Labs.set(context, Labs.LEVEL_MEMORY, it) }) }
    var version by remember { mutableIntStateOf(0) }
    val count = remember(version, levelOn) { LevelMemory.samples(context).size }
    if (levelOn || count > 0) {
        Text(
            "$count ${if (count == 1) "session" else "sessions"} remembered.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        if (count > 0) {
            TextButton(onClick = { LevelMemory.forget(context); version++ }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Forget level history") }
        }
    }
    if (BuildConfig.DEBUG && levelOn) {
        // Debug builds only: try the suggestions without weeks of listening.
        TextButton(onClick = { vm.fakeLevelHistory(); version++ }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Debug: add 3 weeks of made-up history") }
        TextButton(onClick = { LevelMemory.clearWait(context); vm.checkLevelMemory() }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Debug: suggest now (skip the monthly wait)") }
    }
    divider()
}
