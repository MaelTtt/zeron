package sh.zeron.android.ui

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import sh.zeron.android.design.ZIcon
import sh.zeron.android.design.ZIcons
import uniffi.zeron_core.TodoItem
import uniffi.zeron_core.TodoStatus

internal data class TodoProgress(val done: Int, val total: Int, val currentIndex: Int, val current: String) {
    val allDone get() = done == total

    companion object {
        fun of(items: List<TodoItem>): TodoProgress {
            val at = items.indexOfFirst { it.status == TodoStatus.IN_PROGRESS }.takeIf { it >= 0 }
                ?: items.indexOfFirst { it.status == TodoStatus.PENDING }
            return TodoProgress(items.count { it.status == TodoStatus.COMPLETED }, items.size, at, items.getOrNull(at)?.text ?: "All done")
        }
    }
}

internal fun todosShown(items: List<TodoItem>, live: Boolean, dismissed: Int?): Boolean = when {
    items.isEmpty() -> false
    live -> true
    TodoProgress.of(items).allDone -> false
    else -> items.hashCode() != dismissed
}

/** The agent's to-do list, one line above the message box until it's tapped. */
@Composable
fun TodoStrip(chatId: String, items: List<TodoItem>, live: Boolean) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("dismissed_todos", Context.MODE_PRIVATE) }
    var dismissed by remember(chatId) { mutableStateOf(if (prefs.contains(chatId)) prefs.getInt(chatId, 0) else null) }
    var open by rememberSaveable(chatId) { mutableStateOf(false) }
    if (!todosShown(items, live, dismissed)) return
    val progress = TodoProgress.of(items)

    Surface(
        shape = Desk.card,
        color = composerContainer(),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 6.dp),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clickable(onClickLabel = if (open) "Hide the to-do list" else "Show the to-do list") { open = !open }
                    .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (progress.allDone) ZIcon(ZIcons.CheckCircle, null, Modifier.size(16.dp), tint = successColor())
                else ZIcon(ZIcons.Checklist, null, Modifier.size(16.dp), tint = Desk.soft)
                Text(
                    if (open) "To-dos" else progress.current,
                    Modifier.weight(1f),
                    style = Desk.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${progress.done}/${progress.total}",
                    Modifier.semantics { contentDescription = "${progress.done} of ${progress.total} done" },
                    style = Desk.detail,
                    color = Desk.quiet,
                )
                ZIcon(if (open) ZIcons.ChevronDown else ZIcons.ChevronUp, null, Modifier.size(16.dp), tint = Desk.quiet)
                if (live) {
                    Box(Modifier.size(2.dp))
                } else {
                    FlatIconButton(ZIcons.Close, "Dismiss the to-do list", {
                        dismissed = items.hashCode()
                        prefs.edit().putInt(chatId, items.hashCode()).apply()
                    }, size = 40.dp, glyph = 16.dp, tint = Desk.quiet)
                }
            }
            AnimatedVisibility(open) {
                val list = rememberLazyListState(initialFirstVisibleItemIndex = maxOf(0, progress.currentIndex - 1))
                Column {
                    DeskRule()
                    LazyColumn(Modifier.heightIn(max = 220.dp).padding(vertical = 4.dp), list) {
                        itemsIndexed(items) { _, item -> TodoRow(item, live) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TodoRow(item: TodoItem, live: Boolean) {
    val status = item.status
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                stateDescription = when (status) {
                    TodoStatus.COMPLETED -> "Done"
                    TodoStatus.IN_PROGRESS -> "In progress"
                    TodoStatus.PENDING -> "To do"
                }
            }
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(width = 16.dp, height = 20.dp), contentAlignment = Alignment.Center) {
            when {
                status == TodoStatus.COMPLETED -> ZIcon(ZIcons.CheckCircle, null, Modifier.size(15.dp), tint = successColor())
                status == TodoStatus.IN_PROGRESS && live -> Spinner(13.dp)
                status == TodoStatus.IN_PROGRESS -> Ring(13)
                else -> Ring(11)
            }
        }
        Text(
            item.text,
            Modifier.weight(1f),
            style = Desk.title.copy(fontWeight = if (status == TodoStatus.IN_PROGRESS) FontWeight.Medium else FontWeight.Normal),
            color = when (status) {
                TodoStatus.COMPLETED -> Desk.quiet
                TodoStatus.IN_PROGRESS -> MaterialTheme.colorScheme.onSurface
                TodoStatus.PENDING -> Desk.soft
            },
        )
    }
}

@Composable
private fun Ring(size: Int) = Box(Modifier.size(size.dp).border(1.5.dp, if (size > 11) Desk.soft else Desk.quiet, CircleShape))
