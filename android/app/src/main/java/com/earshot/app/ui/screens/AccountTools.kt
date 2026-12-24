package com.earshot.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earshot.app.data.export.Exports
import com.earshot.app.data.sync.AccountRules
import com.earshot.app.ui.AppViewModel

/** Row 30 (I1): "What Earshot stores about you", on the web player (web/src/screens/Privacy.tsx). */
internal const val PRIVACY_URL = "https://jpollack40.github.io/earshot/#privacy"

/**
 * Row 30, under Settings > Sync: export subscriptions (OPML) and listening history (CSV), which work
 * signed in or not (they read this phone's copy), then Change password and Delete my account when signed in.
 */
@Composable
fun AccountTools(vm: AppViewModel, divider: @Composable () -> Unit) {
    val session by vm.session.collectAsStateWithLifecycle()
    val saveOpml = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { uri ->
        if (uri != null) vm.exportOpml(uri)
    }
    val saveCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) vm.exportListensCsv(uri)
    }
    var changing by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }

    divider()
    SettingRow(
        title = "Export subscriptions",
        subtitle = "An OPML file any podcast app can import.",
        onClick = { saveOpml.launch(Exports.opmlFileName()) },
    ) {}
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
    SettingRow(
        title = "Export listening history",
        subtitle = "A CSV file for any spreadsheet: when, what, how long, at what speed.",
        onClick = { saveCsv.launch(Exports.csvFileName()) },
    ) {}
    if (session != null) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
        SettingRow(
            title = "Change password",
            subtitle = "Forgot it? Ask Serena to set a temporary one.",
            onClick = { vm.clearAccountError(); changing = true },
        ) {}
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
        SettingRow(
            title = "Delete my account",
            subtitle = "Removes your account and everything in it from the server.",
            onClick = { vm.clearAccountError(); deleting = true },
        ) {
            Text("Delete", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
        }
    }
    if (changing) ChangePasswordDialog(vm, onDismiss = { changing = false })
    if (deleting) DeleteAccountDialog(vm, onDismiss = { deleting = false })
}

@Composable
private fun ChangePasswordDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val current = rememberTextFieldState()
    val next = rememberTextFieldState()
    val again = rememberTextFieldState()
    var show by rememberSaveable { mutableStateOf(false) }
    val mode = if (show) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped
    val keyboard = KeyboardOptions(keyboardType = KeyboardType.Password)
    AlertDialog(
        onDismissRequest = { if (!vm.accountBusy) onDismiss() },
        title = { Text("Change password") },
        text = {
            Column {
                OutlinedSecureTextField(state = current, label = { Text("Current password") }, textObfuscationMode = mode, keyboardOptions = keyboard, modifier = Modifier.fillMaxWidth())
                OutlinedSecureTextField(state = next, label = { Text("New password (8 or more)") }, textObfuscationMode = mode, keyboardOptions = keyboard, modifier = Modifier.fillMaxWidth())
                OutlinedSecureTextField(state = again, label = { Text("New password again") }, textObfuscationMode = mode, keyboardOptions = keyboard, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { show = !show }) {
                    Checkbox(checked = show, onCheckedChange = { show = it })
                    Text("Show passwords", style = MaterialTheme.typography.bodySmall)
                }
                vm.accountError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (vm.accountBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                TextButton(
                    onClick = { vm.changePassword(current.text.toString(), next.text.toString(), again.text.toString(), onDone = onDismiss) },
                    enabled = !vm.accountBusy && current.text.isNotEmpty() && next.text.isNotEmpty() && again.text.isNotEmpty(),
                ) { Text("Change") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !vm.accountBusy) { Text("Cancel") } },
    )
}

@Composable
private fun DeleteAccountDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    var typed by rememberSaveable { mutableStateOf("") }
    var clearPhone by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!vm.accountBusy) onDismiss() },
        title = { Text("Delete my account?") },
        text = {
            Column {
                Text(
                    "This deletes your account and everything in it from the server: subscriptions, positions, listening history, bookmarks, " +
                        "playlists, transcripts and settings. It can't be undone. Weekly backups keep a copy for up to 90 days. " +
                        "Export first if you want to keep your subscriptions or history.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { clearPhone = !clearPhone }) {
                    Checkbox(checked = clearPhone, onCheckedChange = { clearPhone = it })
                    Column {
                        Text("Also clear this phone", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (clearPhone) "Downloads, library and settings on this phone go too, and Earshot restarts empty."
                            else "Off: this phone keeps its library and downloads, signed out.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    label = { Text("Type ${AccountRules.DELETE_WORD} to confirm") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                vm.accountError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (vm.accountBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                TextButton(
                    onClick = { vm.deleteAccount(typed, clearPhone, onDone = onDismiss) },
                    enabled = !vm.accountBusy && AccountRules.deleteConfirmed(typed),
                ) { Text("Delete everything", color = if (AccountRules.deleteConfirmed(typed)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !vm.accountBusy) { Text("Cancel") } },
    )
}
