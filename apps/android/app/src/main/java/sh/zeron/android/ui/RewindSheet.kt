package sh.zeron.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import sh.zeron.android.core.AppModel
import sh.zeron.android.design.GeistMono
import uniffi.zeron_core.CoreException
import uniffi.zeron_core.RewindFile
import uniffi.zeron_core.RewindPreview
import kotlin.coroutines.cancellation.CancellationException

internal fun rewindError(e: Exception): String {
    val said = e.message.orEmpty()
    return when {
        e is CoreException.Unsupported -> "Update Zeron on this chat's computer to go back to a message."
        e is CoreException.HostUnavailable || e is CoreException.Network -> "Can't reach this chat's computer. Nothing was done."
        "files changed since you looked" in said -> "Files changed while you were looking. Nothing was done; try again."
        "Stop this chat" in said -> "Stop this chat first, then go back."
        "no longer in this chat" in said -> "That message is no longer in this chat."
        "in the same folder" in said -> "Another chat is working in the same folder. Nothing was done."
        else -> "Couldn't go back to this message."
    }
}

internal fun rewindSays(messages: Int): String =
    (if (messages <= 1) "This message is" else "This message and everything after it, $messages messages in all, are") +
        " removed from the chat for good. Its text returns to the message box, for you to edit and send again."

private fun files(n: Int) = if (n == 1) "1 file" else "$n files"

internal fun changeName(change: String) = when (change) {
    "remove" -> "Removed"
    "bring" -> "Brought back"
    else -> "Changed back"
}

/** Says what going back to [messageId] removes, and offers to put the files back as they were. */
@Composable
fun RewindSheet(model: AppModel, chatId: String, messageId: String, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<RewindPreview?>(null) }
    var withFiles by remember { mutableStateOf(false) }
    var going by remember { mutableStateOf(false) }

    fun refused(e: Exception) {
        if (e is CancellationException) throw e
        model.toast(rewindError(e))
        onDismiss()
    }
    LaunchedEffect(messageId) {
        try {
            preview = (model.client.value ?: throw CoreException.Closed()).previewRewind(chatId, messageId)
        } catch (e: Exception) {
            refused(e)
        }
    }
    fun go() {
        val state = preview?.files?.state.takeIf { withFiles }
        going = true
        scope.launch {
            try {
                val done = (model.client.value ?: throw CoreException.Closed()).rewind(chatId, messageId, state)
                model.appendToComposer(chatId, done.text)
                val restored = done.restored?.toInt()
                if (done.left > 0u) model.toast("${files(done.left.toInt())} couldn't be put back")
                else if (restored != null) model.toast("${files(restored)} put back")
                onDismiss()
            } catch (e: Exception) {
                refused(e)
            }
        }
    }

    DeskSheet("Go back to this message?", { if (!going) onDismiss() }) {
        val shown = preview
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (shown == null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Spinner()
                    Quiet("Checking what would change…")
                }
            } else {
                Text(rewindSays(shown.messages.toInt()), style = Desk.title)
                FilesChoice(shown, withFiles, Modifier.weight(1f, fill = false)) { if (!going) withFiles = it }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                DeskButton("Cancel", onDismiss, tone = DeskTone.Quiet, enabled = !going)
                DeskButton("Go back", ::go, tone = DeskTone.Danger, enabled = shown != null, busy = going)
            }
        }
    }
}

@Composable
private fun FilesChoice(preview: RewindPreview, on: Boolean, modifier: Modifier, set: (Boolean) -> Unit) {
    val kept = preview.files ?: return Quiet("Files stay as they are: none were kept for this message. They are kept in git folders, for messages sent since this was added.")
    val total = kept.total.toInt()
    if (total == 0) return Quiet("No file changed since this message.")
    preview.workingBeside?.let { return Quiet("Files stay as they are: \u201C$it\u201D is working in the same folder.") }
    val label = if (total == 1) "Also put 1 file back as it was" else "Also put $total files back as they were"
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().clip(Desk.control).clickable { set(!on) }, verticalAlignment = Alignment.CenterVertically) {
            CheckSquare(if (on) ToggleableState.On else ToggleableState.Off, label) { set(!on) }
            Text(label, Modifier.weight(1f).clearAndSetSemantics {}, style = Desk.title)
        }
        Quiet("This undoes every change in the folder since you sent the message, including yours and other chats'. Commits stay.")
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            kept.files.forEach { FileLine(it) }
            val more = total - kept.files.size
            if (more > 0) Quiet("and ${if (more == 1) "1 more file" else "$more more files"}")
        }
    }
}

@Composable
private fun FileLine(file: RewindFile) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(file.path, Modifier.weight(1f), style = Desk.detail, fontFamily = GeistMono, maxLines = 1, overflow = TextOverflow.StartEllipsis)
        Quiet(changeName(file.change))
    }
}

@Composable
private fun Quiet(text: String) = Text(text, style = Desk.detail, color = Desk.quiet)
