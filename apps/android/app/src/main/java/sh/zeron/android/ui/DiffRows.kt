package sh.zeron.android.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.zeron.android.design.GeistMono
import sh.zeron.android.design.LocalDarkTheme
import sh.zeron.android.design.TranscriptPalette
import sh.zeron.android.design.ZIcon
import sh.zeron.android.design.ZIcons
import uniffi.zeron_core.ColorRole
import uniffi.zeron_core.DiffBody
import uniffi.zeron_core.DiffLine
import uniffi.zeron_core.DiffLineKind
import uniffi.zeron_core.GitFileKind

internal sealed interface DiffRow {
    val key: String

    data class Folder(val path: String, val count: Int, val folded: Boolean) : DiffRow {
        override val key get() = "d:$path"
    }

    data class File(val file: ChangedFile, val open: Boolean) : DiffRow {
        override val key get() = "f:${file.path}"
    }

    data class Line(val path: String, val at: Int, val line: DiffLine) : DiffRow {
        override val key get() = "l:$path:$at"
    }

    data class Note(val path: String, val at: Int, val line: DiffLine) : DiffRow {
        override val key get() = "n:$path:$at"
    }

    /** [text] is null while the lines are being read. */
    data class Foot(val path: String, val text: String?) : DiffRow {
        override val key get() = "e:$path"
    }
}

/** The line of a file a note is being written for. */
data class NotedLine(val path: String, val at: Int)

/** Folders in order with their files, and under an open file its lines. */
internal fun diffRows(
    files: List<ChangedFile>,
    open: Set<String>,
    folded: Set<String>,
    bodies: Map<String, DiffBody>,
    note: NotedLine? = null,
): List<DiffRow> = buildList {
    for ((folder, inside) in files.groupBy { it.folder }.toSortedMap()) {
        val closed = folder in folded
        add(DiffRow.Folder(folder, inside.size, closed))
        if (closed) continue
        for (file in inside.sortedBy { it.name.lowercase() }) {
            val shown = file.path in open
            add(DiffRow.File(file, shown))
            if (!shown) continue
            val body = bodies[file.path]
            when {
                file.binary -> add(DiffRow.Foot(file.path, "A binary file: no lines to show."))
                body == null -> add(DiffRow.Foot(file.path, null))
                else -> {
                    body.lines.forEachIndexed { at, line ->
                        add(DiffRow.Line(file.path, at, line))
                        if (note?.path == file.path && note.at == at) add(DiffRow.Note(file.path, at, line))
                    }
                    when {
                        body.cut -> add(DiffRow.Foot(file.path, "This diff is long: the rest isn't shown."))
                        body.lines.isEmpty() -> add(DiffRow.Foot(file.path, if (file.oldPath != null) "Moved, with every line as it was." else "No lines changed."))
                    }
                }
            }
        }
    }
}

internal fun LazyListScope.diffItems(
    rows: List<DiffRow>,
    diff: DiffFiles,
    lead: @Composable ((ChangedFile) -> Unit)? = null,
    menu: ((ChangedFile) -> List<MenuAction>)? = null,
    onLine: ((NotedLine?) -> Unit)? = null,
    onNote: (DiffRow.Note, String) -> Unit = { _, _ -> },
) {
    items(rows, key = { it.key }, contentType = { it::class }) { row ->
        when (row) {
            is DiffRow.Folder -> FolderRow(row) { diff.fold(row.path) }
            is DiffRow.File -> FileRow(row, lead, menu?.invoke(row.file).orEmpty()) { diff.toggle(row.file.path) }
            is DiffRow.Line -> LineRow(row.line, onLine?.let { { it(NotedLine(row.path, row.at)) } })
            is DiffRow.Note -> NoteRow(row, onCancel = { onLine?.invoke(null) }) { onNote(row, it) }
            is DiffRow.Foot -> Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (row.text == null) Spinner(12.dp, Desk.quiet) else Text(row.text, style = Desk.detail, color = Desk.quiet)
            }
        }
    }
}

@Composable
private fun FolderRow(row: DiffRow.Folder, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(36.dp).clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZIcon(ZIcons.ChevronRight, if (row.folded) "Expand" else "Collapse", Modifier.size(12.dp).rotate(if (row.folded) 0f else 90f), tint = Desk.quiet)
        Spacer(Modifier.width(7.dp))
        Text(
            row.path.ifEmpty { "Top folder" },
            style = Desk.detail.copy(fontWeight = FontWeight.Medium),
            color = Desk.quiet,
            maxLines = 1,
            overflow = TextOverflow.StartEllipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text("${row.count}", style = Desk.detail, color = Desk.quiet)
    }
}

@Composable
private fun statusTone(kind: GitFileKind): Pair<String, Color> = when (kind) {
    GitFileKind.ADDED -> "A" to successColor()
    GitFileKind.MODIFIED -> "M" to warningColor()
    GitFileKind.DELETED -> "D" to MaterialTheme.colorScheme.error
    GitFileKind.RENAMED -> "R" to MaterialTheme.colorScheme.primary
    GitFileKind.CONFLICT -> "!" to MaterialTheme.colorScheme.error
}

private fun spoken(kind: GitFileKind) = when (kind) {
    GitFileKind.ADDED -> "Added"
    GitFileKind.MODIFIED -> "Modified"
    GitFileKind.DELETED -> "Deleted"
    GitFileKind.RENAMED -> "Renamed"
    GitFileKind.CONFLICT -> "Has conflicts"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(row: DiffRow.File, lead: @Composable ((ChangedFile) -> Unit)?, menu: List<MenuAction>, onClick: () -> Unit) {
    val file = row.file
    var held by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .background(if (row.open) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent)
                .combinedClickable(onClick = onClick, onLongClick = { held = menu.isNotEmpty() })
                .padding(start = if (lead == null) 16.dp else 7.dp, end = if (menu.isEmpty()) 16.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            lead?.let {
                it(file)
                Spacer(Modifier.width(1.dp))
            }
            val (letter, tone) = statusTone(file.kind)
            Text(
                letter,
                style = Desk.detail.copy(fontFamily = GeistMono, fontWeight = FontWeight.SemiBold),
                color = tone,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(16.dp).semantics { contentDescription = spoken(file.kind) },
            )
            Spacer(Modifier.width(8.dp))
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    file.name,
                    style = Desk.title,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                file.oldPath?.let {
                    Text("  from ${it.substringAfterLast('/')}", style = Desk.detail, color = Desk.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(0.8f, fill = false))
                }
            }
            LineCounts(file.additions, file.deletions, Modifier.padding(start = 8.dp))
            if (menu.isNotEmpty()) FlatIconButton(ZIcons.More, "${file.name} options", { held = true }, size = 36.dp, glyph = 16.dp, tint = Desk.quiet)
        }
        if (menu.isNotEmpty()) Box(Modifier.align(Alignment.BottomEnd).padding(end = 12.dp)) { ActionMenu(held, { held = false }, menu) }
    }
}

@Composable
fun LineCounts(additions: Int, deletions: Int, modifier: Modifier = Modifier) {
    val style = Desk.detail.copy(fontFamily = GeistMono, fontSize = 11.5.sp)
    Row(modifier) {
        if (additions > 0) Text("+$additions", style = style, color = successColor())
        if (additions > 0 && deletions > 0) Spacer(Modifier.width(5.dp))
        if (deletions > 0) Text("−$deletions", style = style, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun rememberPalette(): TranscriptPalette {
    val dark = LocalDarkTheme.current
    val scheme = MaterialTheme.colorScheme
    return remember(dark, scheme) { TranscriptPalette(dark, scheme) }
}

private val CODE by lazy { TextStyle(fontFamily = GeistMono, fontSize = 12.sp, lineHeight = 18.sp, letterSpacing = 0.sp) }

@Composable
private fun LineRow(line: DiffLine, onClick: (() -> Unit)?) {
    val palette = rememberPalette()
    fun color(role: ColorRole) = Color(palette[role])
    if (line.kind == DiffLineKind.HUNK) {
        Text(
            "⋯  ${line.text}",
            style = CODE,
            color = color(ColorRole.TEXT_TERTIARY),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().background(color(ColorRole.DIFF_HUNK)).padding(start = 18.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        )
        return
    }
    val (wash, bar) = when (line.kind) {
        DiffLineKind.ADDED -> color(ColorRole.DIFF_ADD_WASH) to color(ColorRole.DIFF_ADD_BAR)
        DiffLineKind.REMOVED -> color(ColorRole.DIFF_DEL_WASH) to color(ColorRole.DIFF_DEL_BAR)
        else -> Color.Transparent to Color.Transparent
    }
    val text = remember(line, palette) {
        AnnotatedString(line.text, line.spans.map { AnnotatedString.Range(SpanStyle(Color(palette[it.color])), it.start.toInt(), it.end.toInt()) })
    }
    val number = line.newLine ?: line.oldLine
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRect(wash)
                drawRect(bar, Offset.Zero, Size(2.5.dp.toPx(), size.height))
            }
            .then(if (onClick != null) Modifier.clickable(onClickLabel = "Say what to change here", onClick = onClick) else Modifier),
    ) {
        Text(
            number?.toString().orEmpty(),
            style = CODE.copy(fontSize = 10.5.sp),
            color = color(ColorRole.TEXT_TERTIARY),
            textAlign = TextAlign.End,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.width(38.dp),
        )
        Text(
            when (line.kind) {
                DiffLineKind.ADDED -> "+"
                DiffLineKind.REMOVED -> "−"
                else -> ""
            },
            style = CODE,
            color = bar,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(18.dp),
        )
        Text(text, style = CODE, color = color(ColorRole.CODE_TEXT), modifier = Modifier.weight(1f).padding(end = 10.dp))
    }
}

@Composable
private fun NoteRow(row: DiffRow.Note, onCancel: () -> Unit, onAdd: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val old = row.line.kind == DiffLineKind.REMOVED
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(12.dp)) {
        Text(
            "${row.path.substringAfterLast('/')}:${row.line.newLine ?: row.line.oldLine}${if (old) " (old)" else ""}",
            style = Desk.detail.copy(fontFamily = GeistMono),
            color = Desk.quiet,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        DeskField(text, { text = it }, "Say what to change here…", Modifier.fillMaxWidth().focusRequester(focus), singleLine = false)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            DeskButton("Cancel", onCancel, tone = DeskTone.Quiet)
            Spacer(Modifier.width(6.dp))
            DeskButton("Add to chat", { onAdd(text) }, tone = DeskTone.Primary, enabled = text.isNotBlank())
        }
    }
}
