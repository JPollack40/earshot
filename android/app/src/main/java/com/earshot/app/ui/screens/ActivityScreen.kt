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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earshot.app.data.ActivityLog
import com.earshot.app.data.db.ActivityEntry
import com.earshot.app.ui.AppViewModel

/**
 * Row 35 (D1): Settings > Automation > Activity. Everything Earshot did without a tap, newest first,
 * grouped by day. Today is open; older days are collapsed under their header. Lines that can be undone
 * (for 30 days) have Undo, Download again or Try again.
 */
@Composable
fun ActivityScreen(vm: AppViewModel) {
    val entries by vm.activity.collectAsStateWithLifecycle()
    val now = remember(entries) { System.currentTimeMillis() }
    val days = remember(entries) { ActivityLog.byDay(entries, now) }
    // Open or closed per day; only today starts open.
    val open = remember { mutableStateMapOf<String, Boolean>() }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("Activity") },
                navigationIcon = {
                    IconButton(onClick = { vm.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item {
                Text(
                    "What Earshot did by itself: rules, tidy-up, download clean-up and failures, sync, the catch-up drip, " +
                        "\"Counts as finished\" and the volume guard. Undo works for ${ActivityLog.UNDO_DAYS} days; lines are kept ${ActivityLog.KEEP_DAYS}.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (days.isEmpty()) {
                item {
                    Text(
                        "Nothing yet. Lines appear here when a rule, the tidy-up or sync changes something.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            for (day in days) {
                val key = day.date.toString()
                val expanded = open[key] ?: (day.label == "Today")
                item(key = "h$key") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { open[key] = !expanded }
                            .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${day.label} (${day.entries.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                            contentDescription = if (expanded) "Collapse" else "Expand",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (expanded) {
                    items(day.entries, key = { it.id }) { e -> ActivityRow(e, now, onUndo = { vm.undoActivity(e) }) }
                }
                item(key = "d$key") { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp) }
            }
        }
    }
}

@Composable
private fun ActivityRow(e: ActivityEntry, now: Long, onUndo: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "${ActivityLog.timeOf(e.at)} · ${ActivityLog.Kind.of(e.kind)?.label ?: e.kind}" + if (e.undoneAt > 0) " · undone" else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(e.text, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            e.detail?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (ActivityLog.canUndo(e, now)) {
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = onUndo) { Text(ActivityLog.undoLabel(e)) }
        }
    }
}
