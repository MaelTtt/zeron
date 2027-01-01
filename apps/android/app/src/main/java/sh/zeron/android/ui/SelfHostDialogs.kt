package sh.zeron.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import sh.zeron.android.core.AppModel
import sh.zeron.android.design.ZIcon
import sh.zeron.android.design.ZIcons
import uniffi.zeron_core.parseSelfHostLink

@Composable
fun PasteLinkDialog(onLink: (String) -> Unit, onDismiss: () -> Unit) {
    // Holds the workspace secret, so it isn't saved with the instance state.
    var text by remember { mutableStateOf("") }
    val valid = remember(text) { parseSelfHostLink(text) != null }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { ZIcon(ZIcons.Server, null) },
        title = { Text("Use my own server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Run “zeron pair” on a computer that is already linked. Scan its QR code, or paste the link here.")
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Link") },
                    placeholder = { Text("zeron://link?…") },
                    singleLine = true,
                    isError = text.isNotBlank() && !valid,
                    supportingText = if (text.isNotBlank() && !valid) ({ Text("This isn't a Zeron link.") }) else null,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onLink(text) }, enabled = valid) { Text("Continue") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Any web page can open a zeron://link address, so nothing connects before this is accepted. */
@Composable
fun ConfirmLinkDialog(model: AppModel) {
    val link by model.pendingLink.collectAsState()
    val busy by model.linking.collectAsState()
    val error by model.linkError.collectAsState()
    val client by model.client.collectAsState()
    val pending = link ?: return
    RequestLocalNetworkOnce(model, wanted = true)
    AlertDialog(
        onDismissRequest = { if (!busy) model.dismissLink() },
        icon = { ZIcon(ZIcons.Server, null) },
        title = { Text("Connect to this server?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(pending.edgeUrl, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text("Only continue if this is your server. It will see the sessions and messages you open here.")
                if (client != null && !model.isDemo) {
                    Text("This replaces the workspace on this phone. Drafts and messages not sent yet are lost.")
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = { model.acceptLink() }, enabled = !busy) { Text(if (busy) "Connecting…" else "Connect") }
        },
        dismissButton = { TextButton(onClick = { model.dismissLink() }, enabled = !busy) { Text("Cancel") } },
    )
}
