package sh.zeron.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import sh.zeron.android.core.AppModel
import sh.zeron.android.design.ZIcon
import sh.zeron.android.design.ZIcons
import uniffi.zeron_core.DiffLineKind
import uniffi.zeron_core.GitAction
import uniffi.zeron_core.GitFileKind
import uniffi.zeron_core.GitStage
import uniffi.zeron_core.GitStatus

private const val LOOK_AGAIN_MS = 5_000L

/** What changed in a chat's folder, and committing it. [onNoted] follows a note put in the chat's draft. */
@Composable
fun ChangesPane(model: AppModel, git: GitModel, device: String, turn: Any?, onNoted: () -> Unit, modifier: Modifier = Modifier) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(git, git.which, turn) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            git.load(force = true)
            while (true) {
                delay(LOOK_AGAIN_MS)
                git.load()
            }
        }
    }
    var discarding by remember { mutableStateOf<List<ChangedFile>?>(null) }
    var note by remember(git) { mutableStateOf<NotedLine?>(null) }
    val working = git.which == ChangesScope.Working
    val files = git.files
    val status = git.status
    val remote = status?.remote ?: "origin"

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ChangesHead(git, files, onDiscardAll = { discarding = files })
        DeskRule()
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val problem = git.loadProblem
            when {
                !git.loaded && problem != null -> {
                    val said = gitSaid(problem, device, remote)
                    EmptyPage(ZIcons.Warning, said.title, said.body) { DeskButton("Try again", git::reload) }
                }
                !git.loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Spinner(18.dp, Desk.quiet) }
                files.isEmpty() -> NothingChanged(git.which, status)
                else -> {
                    val diff = git.changes
                    val rows = remember(files, diff.open, diff.folded, diff.bodies, note) { diffRows(files, diff.open, diff.folded, diff.bodies, note) }
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                        if (problem != null) {
                            item("stale") {
                                val said = gitSaid(problem, device, remote)
                                Callout(said.title, said.body, Modifier.padding(12.dp), danger = false)
                            }
                        }
                        status?.let { Notices(it) }
                        if (working) item("all") { StageAll(git, files) }
                        diffItems(
                            rows,
                            diff,
                            lead = if (working) ({ file -> StageBox(git, file) }) else null,
                            menu = if (working) ({ file -> fileMenu(git, file) { discarding = listOf(file) } }) else null,
                            onLine = { note = it.takeIf { line -> line != note } },
                            onNote = { row, text ->
                                val old = row.line.kind == DiffLineKind.REMOVED
                                val path = files.firstOrNull { it.path == row.path }?.oldPath?.takeIf { old } ?: row.path
                                model.appendToComposer(git.chatId, lineNote(path, if (old) row.line.oldLine else row.line.newLine, old, text))
                                note = null
                                onNoted()
                            },
                        )
                        if (diff.diff?.truncated() == true) {
                            item("cut") { Text("There is more than this phone can be sent: some lines are missing.", style = Desk.detail, color = Desk.quiet, modifier = Modifier.padding(16.dp)) }
                        }
                    }
                }
            }
        }
        val bar = files.isNotEmpty() || git.actProblem != null || git.acting != null || status?.unfinished != null
        AnimatedVisibility(working && git.loaded && bar) { CommitBar(git, files, device, remote) }
    }

    discarding?.let { list ->
        AlertDialog(
            onDismissRequest = { discarding = null },
            title = { Text(list.singleOrNull()?.let { "Discard the changes to ${it.name}?" } ?: "Discard changes to ${counted(list.size, "file")}?") },
            text = { Text("They go back to the last commit, and a new file is deleted. This can't be undone.") },
            confirmButton = {
                TextButton({
                    discarding = null
                    git.discard(list.map { it.path })
                }) { Text("Discard", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ discarding = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun NothingChanged(which: ChangesScope, status: GitStatus?) {
    val branch = status?.branch ?: "This folder"
    when (which) {
        ChangesScope.Working -> {
            val ahead = status?.ahead?.toInt() ?: 0
            val pushed = if (ahead > 0) " ${counted(ahead, "commit hasn't", "commits haven't")} been pushed." else ""
            EmptyPage(ZIcons.Commit, "Nothing to commit", "Everything on $branch is committed.$pushed")
        }
        ChangesScope.Branch -> EmptyPage(ZIcons.Branch, "No changes on this branch", "It has nothing ${status?.base ?: "its base"} doesn't.")
        ChangesScope.Turn -> EmptyPage(ZIcons.Chat, "Nothing changed this turn", "The chat's last turn left every file as it was.")
    }
}

@Composable
private fun ChangesHead(git: GitModel, files: List<ChangedFile>, onDiscardAll: () -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            Row(
                Modifier.height(36.dp).clip(Desk.control).clickable(onClickLabel = "What changed") { choosing = true }.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(git.which.label, style = Desk.title.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium))
                Spacer(Modifier.width(4.dp))
                ZIcon(ZIcons.ChevronDown, null, Modifier.size(12.dp), tint = Desk.quiet)
            }
            ChoiceMenu(
                choosing,
                { choosing = false },
                listOf(MenuSection(null, ChangesScope.entries.map { MenuChoice(it.label, git.which == it, supporting = it.about) { git.choose(it) } })),
            )
        }
        LineCounts(files.sumOf { it.additions }, files.sumOf { it.deletions }, Modifier.padding(start = 2.dp))
        Spacer(Modifier.weight(1f))
        SyncButtons(git)
        var more by remember { mutableStateOf(false) }
        Box {
            FlatIconButton(ZIcons.More, "More", { more = true }, size = 36.dp, glyph = 18.dp)
            GroupedActionMenu(
                more,
                { more = false },
                listOf(
                    listOfNotNull(
                        MenuAction("Refresh", ZIcons.Refresh) { git.reload() },
                        MenuAction("Fetch", ZIcons.ArrowDown) { git.act(GitWork.Fetch, GitAction.Fetch) },
                        MenuAction("Pull", ZIcons.ArrowDown) { git.pull() },
                    ),
                    if (git.which == ChangesScope.Working && files.isNotEmpty()) {
                        listOf(MenuAction("Discard all changes", ZIcons.Delete, destructive = true, onClick = onDiscardAll))
                    } else {
                        emptyList()
                    },
                ),
            )
        }
    }
}

@Composable
private fun SyncButtons(git: GitModel) {
    val status = git.status ?: return
    val free = git.acting == null
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (git.acting == GitWork.Fetch) Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) { Spinner() }
        if (status.behind > 0u || git.acting == GitWork.Pull) {
            DeskButton("Pull ${status.behind}", { git.pull() }, icon = ZIcons.ArrowDown, enabled = free || git.acting == GitWork.Pull, busy = git.acting == GitWork.Pull)
        }
        val publish = status.upstream == null && status.branch != null && status.remote != null && status.headSha != null
        if (publish) {
            DeskButton("Publish branch", git::push, icon = ZIcons.Send, enabled = free || git.acting == GitWork.Push, busy = git.acting == GitWork.Push)
        } else if (status.ahead > 0u || git.acting == GitWork.Push) {
            DeskButton("Push ${status.ahead}", git::push, icon = ZIcons.Send, enabled = free || git.acting == GitWork.Push, busy = git.acting == GitWork.Push)
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.Notices(status: GitStatus) {
    val conflicts = status.files.count { it.kind == GitFileKind.CONFLICT }
    if (conflicts == 0 && status.unfinished == null) return
    item("notices") {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (conflicts > 0) {
                Callout(
                    counted(conflicts, "file has conflicts", "files have conflicts"),
                    "Resolve each in your editor, stage it, then commit.",
                )
            } else {
                status.unfinished?.let { Callout(unfinishedName(it), "Commit to finish it, once every file is as it should be.", danger = false) }
            }
        }
    }
}

private fun stagedCount(files: List<ChangedFile>) = files.count { it.stage != GitStage.UNSTAGED }

@Composable
private fun StageAll(git: GitModel, files: List<ChangedFile>) {
    val staged = stagedCount(files)
    val all = files.all { it.stage == GitStage.STAGED }
    val state = if (all) ToggleableState.On else if (staged > 0) ToggleableState.Indeterminate else ToggleableState.Off
    Row(
        Modifier.fillMaxWidth().height(44.dp).clickable { git.stageAll(!all) }.padding(start = 7.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CheckSquare(state, "Stage all") { git.stageAll(!all) }
        Text("Stage all", style = Desk.title, modifier = Modifier.weight(1f).padding(start = 3.dp))
        Text("$staged of ${files.size}", style = Desk.detail, color = Desk.quiet)
    }
}

@Composable
private fun StageBox(git: GitModel, file: ChangedFile) {
    val state = when (file.stage) {
        GitStage.STAGED -> ToggleableState.On
        GitStage.PARTIAL -> ToggleableState.Indeterminate
        else -> ToggleableState.Off
    }
    CheckSquare(state, "Stage ${file.name}") { git.stage(listOf(file.path), file.stage != GitStage.STAGED) }
}

private fun fileMenu(git: GitModel, file: ChangedFile, onDiscard: () -> Unit): List<MenuAction> {
    if (file.kind == GitFileKind.CONFLICT) return emptyList()
    val staged = file.stage != GitStage.UNSTAGED
    return listOf(
        MenuAction(if (staged) "Unstage" else "Stage", if (staged) ZIcons.Minus else ZIcons.Plus) { git.stage(listOf(file.path), !staged) },
        MenuAction("Discard changes", ZIcons.Delete, destructive = true, onClick = onDiscard),
    )
}

@Composable
private fun CommitBar(git: GitModel, files: List<ChangedFile>, device: String, remote: String) {
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        DeskRule()
        Column(
            Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            git.actProblem?.let { (work, problem) ->
                val said = gitSaid(problem, device, remote)
                Callout(said.title, said.body, onDismiss = { git.actProblem = null }) {
                    if (problem.code == "rejected") DeskButton("Pull, then push", { git.pull(thenPush = true) }, tone = DeskTone.Primary)
                    else if (said.retry && work == GitWork.Push) DeskButton("Try again", git::push)
                    else if (said.retry && work == GitWork.Pull) DeskButton("Try again", { git.pull() })
                }
            }
            val staged = stagedCount(files)
            val conflicts = files.any { it.kind == GitFileKind.CONFLICT }
            val finishing = git.status?.unfinished != null
            if (files.isEmpty() && !finishing) return@Column
            DeskField(git.message, { git.message = it }, "What changed, and why", Modifier.fillMaxWidth(), singleLine = false)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    git.status?.branch ?: "No branch",
                    style = Desk.detail,
                    color = Desk.quiet,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                    modifier = Modifier.weight(1f).padding(start = 4.dp, end = 8.dp),
                )
                val ready = git.acting == null && !conflicts && git.message.isNotBlank()
                fun commit(push: Boolean = false, amend: Boolean = false) {
                    focus.clearFocus()
                    git.commit(push, amend)
                }
                var more by remember { mutableStateOf(false) }
                Row(horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                    DeskButton(
                        if (staged == 0) "Commit" else "Commit ${counted(staged, "file")}",
                        { commit() },
                        tone = DeskTone.Primary,
                        enabled = ready && (staged > 0 || finishing) || git.acting == GitWork.Commit,
                        busy = git.acting == GitWork.Commit,
                        shape = RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp, topEnd = 2.dp, bottomEnd = 2.dp),
                    )
                    Box {
                        FlatIconButton(
                            ZIcons.ChevronDown,
                            "More ways to commit",
                            { more = true },
                            Modifier.clip(RoundedCornerShape(topStart = 2.dp, bottomStart = 2.dp, topEnd = 10.dp, bottomEnd = 10.dp)).heightIn(min = 36.dp),
                            size = 36.dp,
                            glyph = 14.dp,
                            tint = MaterialTheme.colorScheme.surface,
                            fill = MaterialTheme.colorScheme.onSurface,
                            enabled = ready,
                        )
                        ActionMenu(
                            more,
                            { more = false },
                            listOfNotNull(
                                if (staged > 0) MenuAction("Commit and push", ZIcons.Send) { commit(push = true) } else null,
                                MenuAction("Amend the last commit", ZIcons.Rename) { commit(amend = true) },
                            ),
                        )
                    }
                }
            }
        }
    }
}
