package sh.zeron.android.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import sh.zeron.android.design.ZIcon
import sh.zeron.android.design.ZIcons

/** Every drawer in the app: a small title, a close button and a hairline over the content. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeskSheet(
    title: String,
    onDismiss: () -> Unit,
    detail: String? = null,
    sheet: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        dragHandle = {
            Box(Modifier.padding(top = 8.dp, bottom = 2.dp).size(28.dp, 3.dp).clip(RoundedCornerShape(2.dp)).background(Desk.quiet.copy(alpha = 0.45f)))
        },
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = Desk.title.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                detail?.let { Text(it, style = Desk.detail, color = Desk.quiet, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
            FlatIconButton(ZIcons.Close, "Close", { scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() } }, glyph = 17.dp)
        }
        DeskRule()
        content()
    }
}

/** One thing in a list or a drawer: a small mark, a name, a quiet second line. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DeskItem(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    detailLines: Int = 1,
    chosen: Boolean? = null,
    strong: Boolean = false,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    label: String? = null,
    trailing: @Composable (RowScope.() -> Unit)? = null,
    leading: @Composable (() -> Unit)? = null,
) {
    val spoken = Modifier.semantics {
        chosen?.let { selected = it }
        label?.let { contentDescription = it }
    }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(Desk.control)
            .background(if (chosen == true) Desk.selected else Color.Transparent)
            .combinedClickable(enabled = enabled, role = if (chosen != null) Role.RadioButton else Role.Button, onLongClick = onLongClick, onClick = onClick)
            .then(spoken)
            .padding(start = 10.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.let {
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) { it() }
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = Desk.title.copy(fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            detail?.takeIf { it.isNotEmpty() }?.let {
                Spacer(Modifier.height(1.dp))
                Text(it, style = Desk.detail, color = Desk.quiet, maxLines = detailLines, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing?.let {
            Spacer(Modifier.width(10.dp))
            it()
        }
        if (chosen != null) {
            Spacer(Modifier.width(10.dp))
            ZIcon(ZIcons.Check, null, Modifier.size(16.dp).alpha(if (chosen) 1f else 0f), tint = MaterialTheme.colorScheme.primary)
        }
    }
}
