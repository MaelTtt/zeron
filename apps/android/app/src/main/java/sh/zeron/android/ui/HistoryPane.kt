package sh.zeron.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import sh.zeron.android.core.AppModel
import sh.zeron.android.design.GeistMono
import sh.zeron.android.design.LocalDarkTheme
import sh.zeron.android.design.ZIcon
import sh.zeron.android.design.ZIcons
import uniffi.zeron_core.GitAction
import uniffi.zeron_core.GitHistoryItem
import uniffi.zeron_core.GitRef
import uniffi.zeron_core.GitRefKind
import uniffi.zeron_core.GraphRow
import uniffi.zeron_core.relativeTimeLabel
import java.text.DateFormat
import java.util.Date

private const val LOOK_AGAIN_MS = 15_000L
private const val MAX_LANES = 8
private val ROW = 52.dp
private val LANE = 12.dp

@Composable
fun HistoryPane(model: AppModel, git: GitModel, device: String, modifier: Modifier = Modifier) {
    val history = git.history
    val list = rememberLazyListState()
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(git) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                // Older pages stay as they are while someone reads them.
                if (!history.opened || history.commits.size <= 50 && history.chosen == null && !list.isScrollInProgress) history.load()
                delay(LOOK_AGAIN_MS)
            }
        }
    }
    val chosen = history.chosen
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (chosen != null) {
            BackHandler { history.choose(null) }
            CommitDetail(git, chosen, device)
            return@Column
        }
        HistoryHead(git)
        DeskRule()
        val remote = git.status?.remote ?: "origin"
        git.actProblem?.takeIf { it.first == GitWork.Fetch || it.first == GitWork.Branch }?.let { (_, problem) ->
            val said = gitSaid(problem, device, remote)
            Callout(said.title, said.body, Modifier.padding(12.dp), onDismiss = { git.actProblem = null })
        }
        val problem = history.problem
        when {
            !history.opened && problem != null -> {
                val said = gitSaid(problem, device, remote)
                EmptyPage(ZIcons.Warning, said.title, said.body) { DeskButton("Try again", history::reload) }
            }
            !history.opened -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Spinner(18.dp, Desk.quiet) }
            history.commits.isEmpty() && history.query.isNotBlank() -> EmptyPage(ZIcons.Search, "No commits found", "No commit's message says “${history.query.trim()}”.")
            history.commits.isEmpty() -> EmptyPage(ZIcons.Commit, "No commits yet", "This branch's first commit will show here.")
            else -> CommitList(git, list, problem?.let { gitSaid(it, device, remote) })
        }
    }
}

@Composable
private fun HistoryHead(git: GitModel) {
    val history = git.history
    val status = git.status
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                val where = if (history.everyBranch) "every branch" else status?.branch ?: "this commit"
                val n = history.commits.size
                val title = when {
                    !history.opened -> "History"
                    history.query.isNotBlank() -> "${counted(n, "commit")} found"
                    history.next != null -> "$n latest commits on $where"
                    else -> "${counted(n, "commit")} on $where"
                }
                Text(title, style = Desk.title.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                val base = status?.base
                if (base != null && (status.baseAhead > 0u || status.baseBehind > 0u)) {
                    Text("${status.baseAhead} ahead of $base, ${status.baseBehind} behind", style = Desk.detail, color = Desk.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            FlatIconButton(
                ZIcons.Worktree,
                if (history.everyBranch) "Show this branch only" else "Show every branch",
                history::toggleEveryBranch,
                size = 36.dp,
                glyph = 17.dp,
                tint = if (history.everyBranch) MaterialTheme.colorScheme.primary else Desk.soft,
                fill = if (history.everyBranch) Desk.selected else Color.Transparent,
            )
            if (git.acting == GitWork.Fetch) {
                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) { Spinner() }
            } else {
                FlatIconButton(ZIcons.Refresh, "Fetch", { git.act(GitWork.Fetch, GitAction.Fetch) }, size = 36.dp, glyph = 17.dp, enabled = git.acting == null)
            }
        }
        Spacer(Modifier.height(6.dp))
        DeskField(
            history.query,
            history::search,
            "Search commits",
            Modifier.fillMaxWidth().padding(end = 4.dp),
            icon = ZIcons.Search,
            trailing = if (history.query.isEmpty()) null else ({ FlatIconButton(ZIcons.Close, "Clear", { history.search("") }, size = 36.dp, glyph = 14.dp) }),
        )
    }
}

@Composable
private fun laneColor(hue: Int): Color {
    val dark = LocalDarkTheme.current
    val lanes = if (dark) listOf(0xFF2DD4BF, 0xFFA78BFA, 0xFFFBBF24, 0xFFFB7185, 0xFF38BDF8) else listOf(0xFF0D9488, 0xFF7C3AED, 0xFFB45309, 0xFFBE123C, 0xFF0369A1)
    val at = hue % (lanes.size + 1)
    return if (at == 0) MaterialTheme.colorScheme.primary else Color(lanes[at - 1])
}

@Composable
private fun Graph(row: GraphRow, lanes: Int, head: Boolean, merge: Boolean, modifier: Modifier = Modifier) {
    val strokes = row.strokes.map { it to laneColor(it.hue.toInt()) }
    val dot = laneColor(row.hue.toInt())
    val page = MaterialTheme.colorScheme.background
    Canvas(modifier.width(LANE * lanes + 6.dp).fillMaxHeight()) {
        val lane = LANE.toPx()
        fun x(at: UShort) = lane * (at.toInt().coerceAtMost(MAX_LANES - 1) + 0.5f) + 3.dp.toPx()
        fun y(half: UByte) = size.height * half.toInt() / 2f
        for ((stroke, color) in strokes) {
            val from = Offset(x(stroke.fromLane), y(stroke.top))
            val to = Offset(x(stroke.toLane), y(stroke.bottom))
            if (from.x == to.x) {
                drawLine(color, from, to, 1.5.dp.toPx())
            } else {
                val middle = (from.y + to.y) / 2
                val path = Path().apply {
                    moveTo(from.x, from.y)
                    cubicTo(from.x, middle, to.x, middle, to.x, to.y)
                }
                drawPath(path, color, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        val center = Offset(x(row.lane), size.height / 2)
        drawCircle(page, 6.dp.toPx(), center)
        when {
            head -> {
                drawCircle(dot, 5.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
                drawCircle(dot, 2.25.dp.toPx(), center)
            }
            merge -> drawCircle(dot, 3.25.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
            else -> drawCircle(dot, 3.5.dp.toPx(), center)
        }
    }
}

@Composable
private fun RefBadge(ref: GitRef, head: Boolean) {
    val tone = when (ref.kind) {
        GitRefKind.BRANCH -> if (head) MaterialTheme.colorScheme.primary else Desk.soft
        GitRefKind.TAG -> warningColor()
        GitRefKind.REMOTE -> if (LocalDarkTheme.current) Color(0xFF38BDF8) else Color(0xFF0369A1)
    }
    Row(
        Modifier.clip(Desk.small).background(tone.copy(alpha = 0.12f)).padding(horizontal = 5.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZIcon(if (ref.kind == GitRefKind.TAG) ZIcons.Tag else ZIcons.Branch, null, Modifier.size(10.dp), tint = tone)
        Spacer(Modifier.width(3.dp))
        Text(ref.label, style = Desk.detail.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium), color = tone, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
    }
}

@Composable
private fun CommitList(git: GitModel, list: androidx.compose.foundation.lazy.LazyListState, stale: GitSaid?) {
    val history = git.history
    val now = System.currentTimeMillis()
    val lanes = remember(history.graph) { (history.graph.maxOfOrNull { it.width.toInt() } ?: 0).coerceAtMost(MAX_LANES) }
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = 24.dp)) {
        stale?.let { item("stale") { Callout(it.title, it.body, Modifier.padding(12.dp), danger = false) } }
        itemsIndexed(history.commits, key = { _, c -> c.sha }) { i, commit ->
            CommitRow(git, commit, history.graph.getOrNull(i), lanes, commit.sha == history.head, relativeTimeLabel(commit.authoredAtMs, now))
        }
        if (history.next != null) {
            item("older") {
                Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), contentAlignment = Alignment.Center) {
                    DeskButton("Show older commits", history::more, tone = DeskTone.Quiet, busy = history.loadingMore)
                }
            }
        } else {
            item("end") { Spacer(Modifier.navigationBarsPadding()) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CommitRow(git: GitModel, commit: GitHistoryItem, graph: GraphRow?, lanes: Int, head: Boolean, time: String) {
    val clipboard = LocalClipboardManager.current
    var menu by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .height(ROW)
                .combinedClickable(onClick = { git.history.choose(commit) }, onLongClick = { menu = true })
                .padding(start = 10.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (graph != null) Graph(graph, lanes, head, commit.parents.size > 1, Modifier.padding(end = 6.dp)) else Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    commit.subject.ifEmpty { "(no subject)" },
                    style = Desk.title.copy(fontSize = 14.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    val shown = commit.refs.sortedBy { if (it.kind == GitRefKind.BRANCH && it.label == git.status?.branch) 0 else 1 }
                    for (ref in shown.take(2)) Box(Modifier.weight(1f, fill = false)) { RefBadge(ref, head && ref.label == git.status?.branch) }
                    if (shown.size > 2) Text("+${shown.size - 2}", style = Desk.detail, color = Desk.quiet)
                    Text(commit.authorName, style = Desk.detail, color = Desk.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                }
            }
            Text(time, style = Desk.detail, color = Desk.quiet, modifier = Modifier.padding(start = 10.dp))
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(end = 16.dp)) {
            ActionMenu(
                menu,
                { menu = false },
                listOf(
                    MenuAction("Copy commit id", ZIcons.Copy) { clipboard.setText(AnnotatedString(commit.sha)) },
                    MenuAction("Copy subject", ZIcons.Copy) { clipboard.setText(AnnotatedString(commit.subject)) },
                    MenuAction("New branch from here", ZIcons.Branch) { naming = true },
                ),
            )
        }
    }
    if (naming) {
        TextPromptDialog("New branch from ${commit.sha.take(7)}", "", "Create and switch", ZIcons.Branch, onDismiss = { naming = false }) { name ->
            git.act(GitWork.Branch, GitAction.CreateBranch(name, commit.sha))
        }
    }
}

@Composable
private fun CommitDetail(git: GitModel, commit: GitHistoryItem, device: String) {
    val history = git.history
    val detail = history.detail
    val files = history.detailFiles
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        FlatIconButton(ZIcons.Back, "Back to history", { history.choose(null) }, size = 36.dp, glyph = 17.dp)
        Text("Commit ${commit.sha.take(7)}", style = Desk.title.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium), modifier = Modifier.padding(start = 4.dp).weight(1f))
        LineCounts(files.files.sumOf { it.additions }, files.files.sumOf { it.deletions }, Modifier.padding(end = 10.dp))
    }
    DeskRule()
    val problem = history.detailProblem
    if (problem != null) {
        val said = gitSaid(problem, device, git.status?.remote ?: "origin")
        EmptyPage(ZIcons.Warning, said.title, said.body) { DeskButton("Try again", { history.choose(commit) }) }
        return
    }
    val rows = remember(files.files, files.open, files.folded, files.bodies) { diffRows(files.files, files.open, files.folded, files.bodies) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item("about") { About(git, commit, detail?.subject, detail?.body, detail?.authorName, detail?.committerName, detail?.authoredAtMs, detail?.parents) }
        item("rule") { DeskRule() }
        when {
            !history.detailLoaded -> item("wait") { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { Spinner(16.dp, Desk.quiet) } }
            files.files.isEmpty() -> item("none") {
                Column(Modifier.padding(16.dp)) {
                    Text("No files changed", style = Desk.title.copy(fontWeight = FontWeight.Medium))
                    Text("This commit changes nothing its parent had.", style = Desk.title.copy(fontSize = 13.5.sp), color = Desk.quiet)
                }
            }
            else -> {
                item("count") { SectionLabel(counted(files.files.size, "file"), Modifier.padding(start = 16.dp, top = 12.dp, bottom = 2.dp)) }
                diffItems(rows, files)
            }
        }
        item("end") { Spacer(Modifier.navigationBarsPadding()) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun About(git: GitModel, commit: GitHistoryItem, subject: String?, body: String?, author: String?, committer: String?, at: Long?, parents: List<String>?) {
    val clipboard = LocalClipboardManager.current
    var whole by remember(commit.sha) { mutableStateOf(false) }
    var cut by remember(commit.sha) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text((subject ?: commit.subject).ifEmpty { "(no subject)" }, style = Desk.title.copy(fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold))
                if (!body.isNullOrBlank()) {
                    Text(
                        body,
                        style = Desk.title.copy(fontSize = 14.sp),
                        color = Desk.soft,
                        maxLines = if (whole) Int.MAX_VALUE else 8,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { if (!whole) cut = it.hasVisualOverflow },
                    )
                }
            }
        }
        if (cut || whole) Text(if (whole) "Show less" else "Show the whole message", style = Desk.detail, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { whole = !whole })
        val who = author ?: commit.authorName
        val date = (at ?: commit.authoredAtMs).takeIf { it > 0 }?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) }
        Text(
            listOfNotNull(who, date, committer?.takeIf { it != who }?.let { "committed by $it" }).joinToString("  ·  "),
            style = Desk.detail,
            color = Desk.quiet,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip(commit.sha.take(7), ZIcons.Copy, "Copy the commit's id") { clipboard.setText(AnnotatedString(commit.sha)) }
            for (parent in parents.orEmpty()) Chip("Parent ${parent.take(7)}", ZIcons.Commit, "Open parent") { git.history.openParent(parent) }
            for (ref in commit.refs) RefBadge(ref, ref.label == git.status?.branch)
        }
    }
}

@Composable
private fun Chip(text: String, icon: Int, action: String, height: Dp = 30.dp, onClick: () -> Unit) {
    Row(
        Modifier.height(height).clip(Desk.small).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClickLabel = action, onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Desk.detail.copy(fontFamily = GeistMono), color = Desk.soft)
        Spacer(Modifier.width(6.dp))
        ZIcon(icon, null, Modifier.size(12.dp), tint = Desk.quiet)
    }
}
