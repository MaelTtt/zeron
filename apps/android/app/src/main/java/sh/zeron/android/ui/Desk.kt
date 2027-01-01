package sh.zeron.android.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.zeron.android.design.ZIcon
import sh.zeron.android.design.ZIcons

/** The desktop app's small parts, with room for a finger. */
object Desk {
    val control = RoundedCornerShape(10.dp)
    val card = RoundedCornerShape(12.dp)
    val small = RoundedCornerShape(6.dp)

    val rule: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    val quiet: Color @Composable get() = MaterialTheme.colorScheme.outline
    val soft: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
    val selected: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainerHighest

    val title: TextStyle @Composable get() = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp, lineHeight = 20.sp)
    val detail: TextStyle @Composable get() = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp)
}

@Composable
fun DeskRule(modifier: Modifier = Modifier) = HorizontalDivider(modifier, 1.dp, Desk.rule)

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, color = Desk.quiet, style = Desk.detail.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)

@Composable
fun FlatIconButton(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    glyph: Dp = 20.dp,
    tint: Color = Desk.soft,
    fill: Color = Color.Transparent,
    enabled: Boolean = true,
) {
    Box(
        modifier
            .size(size)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(Desk.control)
            .background(fill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { ZIcon(icon, label, Modifier.size(glyph), tint = tint) }
}

/** A page's top line: back, what it is, and what can be done with it. */
@Composable
fun DeskHeader(title: String, detail: String?, onBack: () -> Unit, modifier: Modifier = Modifier, below: @Composable () -> Unit = {}, onTitle: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        FlatIconButton(ZIcons.Back, "Back", onBack)
        Box(Modifier.weight(1f)) {
            Column(
                Modifier
                    .clip(Desk.control)
                    .then(if (onTitle != null) Modifier.clickable(role = Role.Button, onClick = onTitle) else Modifier)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = Desk.title.copy(fontWeight = FontWeight.SemiBold))
                    if (onTitle != null) ZIcon(ZIcons.ChevronDown, null, Modifier.padding(start = 4.dp).size(12.dp), tint = Desk.quiet)
                }
                detail?.takeIf { it.isNotEmpty() }?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = Desk.detail, color = Desk.quiet) }
            }
            below()
        }
        actions()
    }
}

enum class DeskTone { Primary, Secondary, Quiet, Danger }

@Composable
fun DeskButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: DeskTone = DeskTone.Secondary,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    shape: RoundedCornerShape = Desk.control,
) {
    val scheme = MaterialTheme.colorScheme
    val (fill, ink) = when (tone) {
        DeskTone.Primary -> scheme.onSurface to scheme.surface
        DeskTone.Secondary -> scheme.surfaceContainerHigh to scheme.onSurface
        DeskTone.Quiet -> Color.Transparent to scheme.onSurfaceVariant
        DeskTone.Danger -> scheme.errorContainer to scheme.error
    }
    Row(
        modifier
            .heightIn(min = 36.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .background(fill)
            .clickable(enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        if (busy) Spinner(14.dp, ink) else icon?.let { ZIcon(it, null, Modifier.size(16.dp), tint = ink) }
        Text(label, color = ink, style = Desk.title.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun Spinner(size: Dp = 14.dp, color: Color = MaterialTheme.colorScheme.primary) =
    CircularProgressIndicator(Modifier.size(size), color, strokeWidth = 1.75.dp, trackColor = color.copy(alpha = 0.18f))

/** [alert] is said aloud and colours the count; [busy] spins beside the name; the higher [keep], the longer it keeps its name on a narrow screen. */
class DeskTabItem(
    val label: String,
    @DrawableRes val icon: Int,
    val selected: Boolean,
    val count: Int = 0,
    val alert: String? = null,
    val busy: Boolean = false,
    val keep: Int = 0,
    val onClick: () -> Unit,
)

private val ROOM_FOR_ICONS = 640.dp
private val TAB_FADE = 28.dp
private val TAB_SIDE = 9.dp
private val TAB_GAP = 5.dp
private val TAB_ICON = 16.dp

/** The desktop's tab strip: flat labels, the chosen one on a soft fill. Every tab stays in sight; with large text it may scroll. */
@Composable
fun DeskTabs(tabs: List<DeskTabItem>, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val icons = maxWidth >= ROOM_FOR_ICONS
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val name = tabStyle
        val small = Desk.detail
        val brief = if (icons) emptySet() else with(density) {
            fun wide(text: String, style: TextStyle) = measurer.measure(text, style, softWrap = false, maxLines = 1).size.width.toDp().value
            val sides = TAB_SIDE.value * 2
            val rest = tabs.map { if (it.alert != null) TAB_GAP.value + 22f else if (it.count > 0) TAB_GAP.value + wide("${it.count}", small) else 0f }
            briefTabs(
                named = tabs.mapIndexed { i, it -> sides + rest[i] + wide(it.label, name) + if (it.busy && it.alert == null) 12f + TAB_GAP.value else 0f },
                brief = rest.map { it + sides + TAB_ICON.value },
                keep = tabs.map { if (it.selected) Int.MAX_VALUE else it.keep },
                room = maxWidth.value - 2f * (tabs.size - 1),
            )
        }
        val scroll = rememberScrollState()
        Row(
            Modifier
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val fade = TAB_FADE.toPx()
                    if (scroll.canScrollForward) drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - fade, size.width), blendMode = BlendMode.DstIn)
                    if (scroll.canScrollBackward) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), 0f, fade), blendMode = BlendMode.DstIn)
                }
                .horizontalScroll(scroll)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEachIndexed { i, tab -> key(tab.label) { DeskTab(tab, icon = icons || i in brief, named = i !in brief) } }
        }
    }
}

/** Which tabs go by their icon alone so that all of them fit in [room]: the least worth keeping first. */
internal fun briefTabs(named: List<Float>, brief: List<Float>, keep: List<Int>, room: Float): Set<Int> {
    val out = mutableSetOf<Int>()
    var total = named.sum()
    for (i in named.indices.sortedBy { keep[it] }) {
        if (total <= room) break
        if (keep[i] == Int.MAX_VALUE) continue
        total += brief[i] - named[i]
        out += i
    }
    return out
}

private val tabStyle: TextStyle @Composable get() = Desk.title.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium)

@Composable
private fun DeskTab(tab: DeskTabItem, icon: Boolean, named: Boolean) {
    val fill by animateColorAsState(if (tab.selected) Desk.selected else Color.Transparent, label = "tab")
    val ink = if (tab.selected) MaterialTheme.colorScheme.onSurface else Desk.quiet
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(tab.selected) { if (tab.selected) view.bringIntoView() }
    Row(
        Modifier
            .bringIntoViewRequester(view)
            .height(36.dp)
            .clip(Desk.control)
            .background(fill)
            .clickable(role = Role.Tab, onClick = tab.onClick)
            .semantics {
                selected = tab.selected
                tab.alert?.let { stateDescription = it }
            }
            .padding(horizontal = TAB_SIDE),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TAB_GAP),
    ) {
        when {
            !named -> ZIcon(tab.icon, tab.label, Modifier.size(TAB_ICON), tint = if (tab.busy) MaterialTheme.colorScheme.primary else ink)
            tab.busy && tab.alert == null -> Spinner(12.dp)
            icon -> ZIcon(tab.icon, null, Modifier.size(TAB_ICON), tint = ink)
        }
        if (named) Text(tab.label, color = ink, style = tabStyle, maxLines = 1, softWrap = false)
        if (tab.alert != null) {
            val tone = warningColor()
            Box(Modifier.heightIn(min = 18.dp).widthIn(min = 18.dp).clip(Desk.small).background(tone.copy(alpha = 0.18f)).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
                Text("${tab.count}", color = tone, style = Desk.detail.copy(fontWeight = FontWeight.SemiBold))
            }
        } else if (tab.count > 0) {
            Text("${tab.count}", color = Desk.quiet, style = Desk.detail)
        }
    }
}

@Composable
fun CheckSquare(state: ToggleableState, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val on = state != ToggleableState.Off
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(36.dp)
            .clip(Desk.control)
            .triStateToggleable(state, enabled, Role.Checkbox, onClick = onClick)
            .semantics { contentDescription = label }
            .alpha(if (enabled) 1f else 0.4f),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(17.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(if (on) scheme.primary else Color.Transparent)
                .border(1.25.dp, if (on) scheme.primary else scheme.outline.copy(alpha = 0.7f), RoundedCornerShape(5.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (on) ZIcon(if (state == ToggleableState.On) ZIcons.Check else ZIcons.Minus, null, Modifier.size(13.dp), tint = scheme.onPrimary)
        }
    }
}

@Composable
fun DeskField(
    value: String,
    onValue: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else 6,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    actions: KeyboardActions = KeyboardActions.Default,
    trailing: @Composable (() -> Unit)? = null,
) {
    val style = Desk.title.copy(color = MaterialTheme.colorScheme.onSurface)
    Row(
        modifier
            .heightIn(min = 40.dp)
            .clip(Desk.control)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, Desk.rule, Desk.control)
            .padding(start = 11.dp, end = if (trailing == null) 11.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        icon?.let { ZIcon(it, null, Modifier.size(16.dp), tint = Desk.quiet) }
        Box(Modifier.weight(1f).padding(vertical = 9.dp)) {
            if (value.isEmpty()) Text(placeholder, color = Desk.quiet, style = style.copy(color = Desk.quiet), maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                value,
                onValue,
                Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
                singleLine = singleLine,
                maxLines = maxLines,
                textStyle = style,
                keyboardOptions = keyboard,
                keyboardActions = actions,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            )
        }
        trailing?.invoke()
    }
}

@Composable
fun EmptyPage(@DrawableRes icon: Int, title: String, body: String, modifier: Modifier = Modifier, action: @Composable ColumnScope.() -> Unit = {}) {
    Column(
        modifier.fillMaxSize().padding(horizontal = 40.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ZIcon(icon, null, Modifier.size(26.dp), tint = Desk.quiet)
        Spacer(Modifier.height(12.dp))
        Text(title, style = Desk.title.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(body, style = Desk.title.copy(fontSize = 13.5.sp), color = Desk.quiet, textAlign = TextAlign.Center)
        Spacer(Modifier.height(14.dp))
        action()
    }
}

@Composable
fun Callout(title: String, body: String, modifier: Modifier = Modifier, danger: Boolean = true, onDismiss: (() -> Unit)? = null, actions: @Composable (() -> Unit)? = null) {
    val tone = if (danger) MaterialTheme.colorScheme.error else warningColor()
    Column(
        modifier
            .fillMaxWidth()
            .clip(Desk.card)
            .background(tone.copy(alpha = 0.09f))
            .border(1.dp, tone.copy(alpha = 0.22f), Desk.card)
            .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
    ) {
        Row {
            ZIcon(ZIcons.Warning, null, Modifier.padding(top = 2.dp).size(16.dp), tint = tone)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f).padding(end = 6.dp)) {
                Text(title, style = Desk.title.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium))
                Text(body, style = Desk.title.copy(fontSize = 13.sp, lineHeight = 18.sp), color = Desk.soft)
            }
            onDismiss?.let { FlatIconButton(ZIcons.Close, "Dismiss", it, size = 32.dp, glyph = 15.dp) }
        }
        actions?.let {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.padding(start = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { it() }
        }
    }
}
