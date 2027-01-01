package sh.zeron.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import sh.zeron.android.design.ZIcon
import sh.zeron.android.design.ZIcons

/** The desktop's menu: one flat card with a hairline around it. */
@Composable
internal fun DeskMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    DropdownMenu(
        expanded,
        onDismiss,
        modifier = Modifier.widthIn(min = 200.dp, max = 300.dp),
        shape = Desk.card,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        content = content,
    )

@Composable
internal fun DeskMenuLabel(text: String) = SectionLabel(text, Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 4.dp))

@Composable
internal fun DeskMenuRule() = DeskRule(Modifier.padding(vertical = 4.dp))

@Composable
internal fun DeskMenuRow(
    label: String,
    onClick: () -> Unit,
    supporting: String? = null,
    chosen: Boolean = false,
    ticked: Boolean = chosen,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    leading: @Composable (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .clip(RowShape)
            .background(if (chosen) Desk.selected else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { if (ticked) selected = true }
            .heightIn(min = 42.dp)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.let {
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) { it() }
            Spacer(Modifier.width(11.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = Desk.title, color = tint, maxLines = 2, overflow = TextOverflow.Ellipsis)
            supporting?.let { Text(it, style = Desk.detail, color = Desk.quiet, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        if (ticked) {
            Spacer(Modifier.width(10.dp))
            ZIcon(ZIcons.Check, null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

private val RowShape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
