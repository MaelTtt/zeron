package sh.zeron.android.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.zeron.android.design.HarnessMark
import sh.zeron.android.design.ZIcon
import sh.zeron.android.design.ZIcons
import uniffi.zeron_core.ChatIndicator
import uniffi.zeron_core.SessionRow

/** Where a chat lives, as the desktop's second line says it. */
internal fun whereabouts(row: SessionRow): String =
    listOfNotNull(row.project?.name, row.deviceName, row.branch?.takeIf { it.isNotEmpty() }).joinToString(" · ").ifEmpty { "No project" }

/** One chat in a list, as in the desktop's sidebar. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DeskSessionRow(row: SessionRow, selected: Boolean, belled: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier) {
    val settled = !row.unseen && (row.indicator == ChatIndicator.IDLE || row.indicator == ChatIndicator.COMPLETED)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(Desk.control)
            .background(if (selected) Desk.selected else Color.Transparent)
            .combinedClickable(role = Role.Button, onLongClick = onLongClick, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        HarnessMark(row.harness, 16.dp, Modifier.padding(top = 2.dp).alpha(if (settled) 0.55f else 0.95f), tint = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.title,
                    Modifier.weight(1f),
                    style = Desk.title.copy(fontWeight = if (row.unseen) FontWeight.SemiBold else FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(10.dp))
                if (belled) {
                    ZIcon(ZIcons.Bell, "Notifying you", Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(7.dp))
                }
                StatusLabel(row)
            }
            Spacer(Modifier.height(2.dp))
            Row(Modifier.heightIn(min = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                val waiting = waitingParts(row)
                Row(Modifier.weight(1f)) {
                    Text(waiting?.first ?: whereabouts(row), Modifier.weight(1f, fill = false), style = Desk.detail, color = Desk.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    waiting?.second?.takeIf { it.isNotEmpty() }?.let { Text(it, style = Desk.detail, color = Desk.quiet, maxLines = 1, softWrap = false) }
                }
                row.pullRequest?.let {
                    Spacer(Modifier.width(8.dp))
                    PrBadge(it.number, it.state)
                }
            }
        }
    }
}

/** A group's name over its rows; tapping it folds them away. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DeskGroupHeader(title: String, count: Int, collapsed: Boolean, onToggle: (() -> Unit)?, menu: List<MenuAction>, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier.padding(start = 8.dp, end = 8.dp, top = 12.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clip(Desk.control)
                .combinedClickable(
                    onClickLabel = if (collapsed) "Expand" else "Collapse",
                    onClick = { onToggle?.invoke() },
                    onLongClick = if (menu.isNotEmpty()) ({ open = true }) else null,
                )
                .padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionLabel(title, Modifier.widthIn(max = 260.dp))
            if (collapsed) {
                Spacer(Modifier.width(6.dp))
                Text("$count", style = Desk.detail, color = Desk.quiet.copy(alpha = 0.7f))
            }
            if (onToggle != null) {
                Spacer(Modifier.width(4.dp))
                ZIcon(if (collapsed) ZIcons.ChevronRight else ZIcons.ChevronDown, null, Modifier.size(13.dp), tint = Desk.quiet.copy(alpha = 0.8f))
            }
            Spacer(Modifier.weight(1f))
            if (menu.isNotEmpty()) FlatIconButton(ZIcons.More, "$title options", { open = true }, size = 36.dp, glyph = 16.dp, tint = Desk.quiet)
        }
        Box(Modifier.align(Alignment.TopEnd)) { ActionMenu(open, { open = false }, menu) }
    }
}

/** Search on the left, the two places everything else hides in on the right. */
@Composable
fun DeskTopBar(
    fill: Color,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    account: String,
    actions: @Composable RowScope.() -> Unit,
    menu: @Composable (open: Boolean, dismiss: () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .background(fill)
            .statusBarsPadding()
            .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .height(40.dp)
                .clip(Desk.control)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .border(1.dp, Desk.rule, Desk.control)
                .clickable(role = Role.Button, onClick = onSearch)
                .semantics { contentDescription = "Search sessions" }
                .padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            ZIcon(ZIcons.Search, null, Modifier.size(16.dp), tint = Desk.quiet)
            Text("Search", style = Desk.title, color = Desk.quiet, maxLines = 1)
        }
        Spacer(Modifier.width(4.dp))
        actions()
        Box {
            FlatIconButton(ZIcons.More, "Session options", { open = true })
            menu(open) { open = false }
        }
        FlatIconButton(ZIcons.Settings, "Settings, $account", onSettings)
    }
}

@Composable
fun NewSessionButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .height(48.dp)
            .clip(Desk.card)
            .background(scheme.primary)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 14.dp, end = 17.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        ZIcon(ZIcons.NewSession, null, Modifier.size(18.dp), tint = scheme.onPrimary)
        Text("New session", style = Desk.title.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold), color = scheme.onPrimary)
    }
}
