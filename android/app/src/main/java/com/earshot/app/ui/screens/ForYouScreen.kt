@file:OptIn(ExperimentalMaterial3Api::class)

package com.earshot.app.ui.screens

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.social.Friend
import com.earshot.app.data.social.Share
import com.earshot.app.ui.AppViewModel
import com.earshot.app.ui.TakeAction
import com.earshot.app.ui.formatClock

/**
 * Row 33b: Friends and alerts. Sent to you, Sent, Topic alerts, People you follow, and your Send to a friend
 * settings, each a section under its header, collapsed until tapped (Serena's rule for long lists).
 */
@Composable
fun ForYouScreen(vm: AppViewModel) {
    val m = vm.forYou
    LaunchedEffect(Unit) { m.load(force = true) }
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("Friends and alerts") },
                navigationIcon = {
                    IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    IconButton(onClick = { m.load(force = true) }) { Icon(Icons.Filled.Refresh, contentDescription = "Refresh") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            m.loadError?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp))
            }
            if (m.loading && m.profile == null) {
                Text("Loading…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp))
            }
            m.openedLink?.let { link -> LinkCard(vm, link) }

            val unopened = m.received.count { it.openedAt == 0L }
            Section("Sent to you", if (unopened > 0) "$unopened new" else "${m.received.size}") {
                if (m.received.isEmpty()) Hint("When a friend sends you an episode or a moment, it shows up here (with a notification).")
                m.received.forEach { sh -> ShareRow(vm, sh, incoming = true) }
            }
            Section("Sent", "${m.sent.size}") {
                if (m.sent.isEmpty()) Hint("Send an episode from its sheet (Send to a friend), or a moment from the player.")
                m.sent.forEach { sh -> ShareRow(vm, sh, incoming = false) }
            }
            val unseen = m.hits.count { !it.seen }
            Section("Topic alerts", if (unseen > 0) "$unseen new" else "${m.alerts.size} saved") { TopicAlertsSection(vm) }
            Section("People you follow", if (m.personEpisodes.isNotEmpty()) "${m.personEpisodes.size} new" else "${m.people.size}") { PeopleSection(vm) }
            Section("Send to a friend settings", if (m.profile?.on == true) "on" else "off") { ProfileSection(vm) }
        }
    }
}

@Composable
private fun Section(title: String, summary: String, content: @Composable () -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Collapse" else "Expand") { open = !open }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Text(summary, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null)
    }
    if (open) Column(Modifier.padding(start = 16.dp, end = 8.dp, bottom = 8.dp)) { content() }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
}

private fun momentLabel(sh: Share): String = when {
    sh.endMs != null -> "${formatClock(sh.startMs)} to ${formatClock(sh.endMs)}"
    sh.startMs > 0 -> "from ${formatClock(sh.startMs)}"
    else -> "whole episode"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShareRow(vm: AppViewModel, sh: Share, incoming: Boolean) {
    val m = vm.forYou
    val context = LocalContext.current
    val who = when {
        incoming -> "From ${sh.senderName.ifBlank { "a friend" }}"
        sh.isLink -> "Link"
        else -> "To ${m.friends.firstOrNull { it.id == sh.recipientId }?.name ?: "a friend"}"
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Artwork(sh.episode.imageUrl, 40)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    sh.episode.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (incoming && sh.openedAt == 0L) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    // Row 39 (I7): a quiet tick once the friend finished it (they opted in).
                    (if (!incoming && sh.finishedAt > 0) "✓ Listened · " else "") + "$who · ${sh.episode.podcastTitle} · ${momentLabel(sh)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (sh.note.isNotBlank()) Text("“${sh.note}”", style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = { m.hideShare(sh) }) { Icon(Icons.Filled.Close, contentDescription = "Hide") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { m.takeShare(sh, TakeAction.PLAY) }) { Text(if (sh.startMs > 0) "Play at ${formatClock(sh.startMs)}" else "Play") }
            TextButton(onClick = { m.takeShare(sh, TakeAction.NEXT) }) { Text("Play next") }
            TextButton(onClick = { m.takeShare(sh, TakeAction.LAST) }) { Text("Play last") }
            if (!incoming && sh.isLink) {
                TextButton(onClick = { shareLink(context, sh.episode.title, com.earshot.app.data.social.Friends.link(sh.id)) }) { Text("Share link") }
            }
        }
    }
}

/** A link opened in Earshot. */
@Composable
private fun LinkCard(vm: AppViewModel, sh: Share) {
    val m = vm.forYou
    Card(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("Earshot link${if (sh.senderName.isNotBlank()) " from ${sh.senderName}" else ""}", style = MaterialTheme.typography.labelMedium)
            Text(sh.episode.title, style = MaterialTheme.typography.titleSmall)
            Text("${sh.episode.podcastTitle} · ${momentLabel(sh)}", style = MaterialTheme.typography.labelSmall)
            if (sh.note.isNotBlank()) Text("“${sh.note}”", style = MaterialTheme.typography.bodySmall)
            Row {
                TextButton(onClick = { m.takeShare(sh, TakeAction.PLAY); m.openedLink = null }) { Text("Play") }
                TextButton(onClick = { m.takeShare(sh, TakeAction.NEXT); m.openedLink = null }) { Text("Play next") }
                TextButton(onClick = { m.openedLink = null }) { Text("Close") }
            }
        }
    }
}

@Composable
private fun TopicAlertsSection(vm: AppViewModel) {
    val m = vm.forYou
    var query by remember { mutableStateOf("") }
    Hint("Saved transcript searches. When one of your new transcripts mentions one, your phone gets a notification that plays from that moment. Words and \"quoted phrases\", as in Search transcripts.")
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(query, { query = it.take(80) }, label = { Text("Topic") }, singleLine = true, modifier = Modifier.weight(1f))
        TextButton(enabled = query.trim().length >= 2, onClick = { m.addAlert(query); query = "" }) { Text("Save") }
    }
    m.alerts.forEach { a ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(a.query, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text("Push", style = MaterialTheme.typography.labelSmall)
            Switch(checked = a.push, onCheckedChange = { m.setAlertPush(a, it) }, modifier = Modifier.padding(horizontal = 4.dp))
            IconButton(onClick = { m.deleteAlert(a) }) { Icon(Icons.Filled.Close, contentDescription = "Delete ${a.query}") }
        }
    }
    if (m.hits.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Matches", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f).padding(top = 8.dp))
            if (m.hits.any { !it.seen }) TextButton(onClick = m::markAllHitsSeen) { Text("Mark all seen") }
        }
        m.hits.forEach { h ->
            Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Play from ${formatClock(h.startMs)}") { m.playHit(h) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${h.query} · ${formatClock(h.startMs)}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (h.seen) FontWeight.Normal else FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(m.hitTitles[h.episodeId] ?: "Episode not on this phone", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(h.snippet, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { m.deleteHit(h) }) { Icon(Icons.Filled.Close, contentDescription = "Remove") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PeopleSection(vm: AppViewModel) {
    val m = vm.forYou
    var name by remember { mutableStateOf("") }
    Hint("Hosts and guests. Their new episodes on shows you don't follow show up here (checked every few hours, last 14 days). Tap a name in an episode's sheet to follow it too.")
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(name, { name = it.take(60) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.weight(1f))
        TextButton(enabled = name.trim().length >= 3, onClick = { m.follow(name.trim()); name = "" }) { Text("Follow") }
    }
    m.people.forEach { p ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text("Push", style = MaterialTheme.typography.labelSmall)
            Switch(checked = p.push, onCheckedChange = { m.setPersonPush(p, it) }, modifier = Modifier.padding(horizontal = 4.dp))
            IconButton(onClick = { m.unfollow(p) }) { Icon(Icons.Filled.Close, contentDescription = "Unfollow ${p.name}") }
        }
    }
    if (m.personEpisodes.isNotEmpty()) Text("New with them", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
    m.personEpisodes.forEach { pe ->
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Artwork(pe.episode.imageUrl, 40)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(pe.episode.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${pe.person} · ${pe.episode.podcastTitle}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { m.dismissPersonEpisode(pe) }) { Icon(Icons.Filled.Close, contentDescription = "Dismiss") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { m.takePersonEpisode(pe, TakeAction.PLAY) }) { Text("Play") }
                TextButton(onClick = { m.takePersonEpisode(pe, TakeAction.NEXT) }) { Text("Play next") }
                TextButton(onClick = { m.takePersonEpisode(pe, TakeAction.LAST) }) { Text("Play last") }
            }
        }
    }
}

@Composable
private fun ProfileSection(vm: AppViewModel) {
    val m = vm.forYou
    val p = m.profile
    var name by remember(p) { mutableStateOf(p?.name.orEmpty()) }
    var on by remember(p) { mutableStateOf(p?.on ?: false) }
    Hint("Off until you turn it on. When on, friends who also turned it on can send you episodes and moments, and you can send to them. They see the name below. Nothing else about your library is shared.")
    OutlinedTextField(name, { name = it.take(40) }, label = { Text("Your name for friends") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Let friends send to me", modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = { on = it })
    }
    TextButton(enabled = !on || name.isNotBlank(), onClick = { m.saveProfile(name, on) }) { Text("Save") }
    // Row 39 (I7)
    val tell = p?.tellFinished == true
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Let senders see when I finish")
            Text(
                "A quiet tick in their Sent list once you finish an episode they sent. No message, no time. Off takes the ticks back.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = tell, onCheckedChange = { m.setTellFinished(it) })
    }
}

/** Hands an Earshot link to the share sheet (it opens only for signed-in Earshot accounts). */
fun shareLink(context: android.content.Context, title: String, url: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, "$title\n$url")
    }
    context.startActivity(Intent.createChooser(send, "Share Earshot link"))
}

/**
 * Row 33b: send an episode (or a moment in it, from [startMs] to [endMs]) to a friend, or make a link that opens
 * only for signed-in Earshot accounts.
 */
@Composable
fun SendDialog(vm: AppViewModel, item: EpisodeWithPodcast, startMs: Long, endMs: Long?, onDismiss: () -> Unit) {
    val m = vm.forYou
    val context = LocalContext.current
    LaunchedEffect(Unit) { m.load() }
    var to by remember { mutableStateOf<Friend?>(null) }
    var link by remember { mutableStateOf(false) }
    var atMoment by remember { mutableStateOf(startMs > 0) }
    var note by remember { mutableStateOf("") }
    var myName by remember(m.profile) { mutableStateOf(m.profile?.name.orEmpty()) }
    val on = m.profile?.on == true
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send to a friend") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(item.episode.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!on) {
                    Hint("To send to friends, turn on Send to a friend with the name they'll see. Or just make a link.")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(myName, { myName = it.take(40) }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.weight(1f))
                        TextButton(enabled = myName.isNotBlank(), onClick = { m.saveProfile(myName, true) }) { Text("Turn on") }
                    }
                } else if (m.friends.isEmpty()) {
                    Hint(if (m.loading) "Loading friends…" else "No friends have turned on Send to a friend yet. You can still make a link.")
                }
                if (on) {
                    m.friends.forEach { f ->
                        Row(Modifier.fillMaxWidth().selectable(selected = !link && to == f, onClick = { to = f; link = false }), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = !link && to == f, onClick = { to = f; link = false })
                            Text(f.name)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().selectable(selected = link, onClick = { link = true; to = null }), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = link, onClick = { link = true; to = null })
                    Text("A link instead (opens only for Earshot accounts)")
                }
                if (startMs > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = atMoment, onCheckedChange = { atMoment = it })
                        Text(if (endMs != null) "This moment (${formatClock(startMs)} to ${formatClock(endMs)})" else "Start at ${formatClock(startMs)}")
                    }
                }
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(note, { note = it.take(500) }, label = { Text("Note (optional)") }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(
                enabled = link || to != null,
                onClick = {
                    val s = if (atMoment) startMs else 0L
                    val e = if (atMoment) endMs else null
                    m.send(item, if (link) null else to, s, e, note) { url -> shareLink(context, item.episode.title, url) }
                    onDismiss()
                },
            ) { Text(if (link) "Make link" else "Send") }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
