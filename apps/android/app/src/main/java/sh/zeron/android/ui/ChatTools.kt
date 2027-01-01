package sh.zeron.android.ui

import android.view.HapticFeedbackConstants
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import sh.zeron.android.core.AppModel
import sh.zeron.android.core.TerminalTab
import sh.zeron.android.design.GeistMono
import sh.zeron.android.design.HarnessMark
import sh.zeron.android.design.ZIcon
import sh.zeron.android.design.ZIcons
import uniffi.zeron_core.SubagentRow
import uniffi.zeron_core.SubagentState
import uniffi.zeron_core.TerminalPhase

/** Everything a chat has beside its messages, each a tab of the same strip. */
enum class ChatTab { Chat, Changes, History, Agents, SideChats, Terminals }

internal fun chatTabs(git: Boolean, agents: Boolean, sideChats: Boolean): List<ChatTab> = ChatTab.entries.filter {
    when (it) {
        ChatTab.Changes, ChatTab.History -> git
        ChatTab.Agents -> agents
        ChatTab.SideChats -> sideChats
        else -> true
    }
}

@Composable
fun ChatTabStrip(shown: List<ChatTab>, current: ChatTab, changed: Int, companions: Companions, onTab: (ChatTab) -> Unit, modifier: Modifier = Modifier) {
    DeskTabs(
        shown.map { tab ->
            val select = { onTab(tab) }
            when (tab) {
                ChatTab.Chat -> DeskTabItem("Chat", ZIcons.Chat, tab == current, keep = 5, onClick = select)
                ChatTab.Changes -> DeskTabItem("Changes", ZIcons.Diff, tab == current, changed, keep = 3, onClick = select)
                ChatTab.History -> DeskTabItem("History", ZIcons.Commit, tab == current, keep = 2, onClick = select)
                ChatTab.Agents -> {
                    val asking = companions.askingAgents
                    DeskTabItem(
                        "Agents", ZIcons.Bot, tab == current,
                        if (asking > 0) asking else companions.agents.size,
                        alert = when (asking) {
                            0 -> null
                            1 -> "A subagent needs you"
                            else -> "$asking subagents need you"
                        },
                        busy = companions.runningAgents > 0,
                        keep = 4,
                        onClick = select,
                    )
                }
                ChatTab.SideChats -> DeskTabItem("Side chats", ZIcons.SideChats, tab == current, companions.sideChats.size, keep = 1, onClick = select)
                ChatTab.Terminals -> DeskTabItem("Terminal", ZIcons.Terminal, tab == current, companions.terminals.size, onClick = select)
            }
        },
        modifier,
    )
}

@Composable
fun AgentsPane(model: AppModel, companions: Companions, onOpenSubagent: (SubagentRow) -> Unit, onOpenChat: (String) -> Unit, modifier: Modifier = Modifier) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    val agents = remember(companions.agents) { orderedAgents(companions.agents) }
    val asks = rememberChildAsks(model, remember(companions.agents) { companions.agents.filter { it.asks }.mapNotNull { it.chatId } })
    fun open(a: SubagentRow) {
        val chat = a.chatId
        if (chat != null) onOpenChat(chat) else if (a.docId != null) onOpenSubagent(a)
    }
    val running = companions.runningAgents
    ToolPane(if (running > 0) "$running working" else counted(agents.size, "agent"), modifier = modifier) {
        items(agents, key = { it.id }) { a ->
            val chat = a.chatId
            val ask = chat?.let { asks[it] }
            Column(Modifier.animateItem()) {
                AgentItem(a, now, approval = ask?.input?.isApproval == true, onStop = chat?.let { id -> { model.interruptChat(id) } }) { open(a) }
                ask?.let { AskCard(it) { open(a) } }
            }
        }
    }
}

@Composable
fun SideChatsPane(model: AppModel, companions: Companions, forking: Boolean, onNew: () -> Unit, onFork: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val chats = companions.sideChats
    if (chats.isEmpty()) {
        EmptyPage(ZIcons.SideChats, "No side chats", "Ask something on the side without derailing the main thread.", modifier) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DeskButton("New side chat", onNew, icon = ZIcons.Plus)
                DeskButton("Fork this chat", onFork, icon = ZIcons.Fork, busy = forking)
            }
        }
        return
    }
    ToolPane(
        counted(chats.size, "side chat"),
        actions = {
            DeskButton("Fork", onFork, tone = DeskTone.Quiet, icon = ZIcons.Fork, busy = forking)
            DeskButton("New", onNew, icon = ZIcons.Plus)
        },
        modifier = modifier,
    ) {
        items(chats, key = { it.id }) { row ->
            var menu by remember { mutableStateOf(false) }
            Swipeable(ZIcons.Archive, "Archive", { model.archive(row.id) }, Modifier.animateItem()) {
                DeskItem(
                    if (row.hasTitle) row.title else "Side chat",
                    { onOpen(row.id) },
                    detail = row.preview ?: "No messages yet",
                    strong = row.unseen,
                    onLongClick = { menu = true },
                    trailing = { StatusLabel(row) },
                ) { HarnessMark(row.harness, 16.dp, tint = MaterialTheme.colorScheme.onSurface) }
                ActionMenu(menu, { menu = false }, listOf(MenuAction("Archive", ZIcons.Archive, destructive = true) { model.archive(row.id) }))
            }
        }
    }
}

@Composable
fun TerminalsPane(model: AppModel, companions: Companions, onOpen: (TerminalTab?) -> Unit, modifier: Modifier = Modifier) {
    val terminals = companions.terminals
    if (terminals.isEmpty()) {
        EmptyPage(ZIcons.Terminal, "No terminal open", "A shell on this session's computer, in its folder.", modifier) {
            DeskButton("New terminal", { onOpen(null) }, icon = ZIcons.Plus)
        }
        return
    }
    ToolPane(counted(terminals.size, "terminal"), actions = { DeskButton("New", { onOpen(null) }, icon = ZIcons.Plus) }, modifier = modifier) {
        items(terminals, key = { it.ref.id }) { tab ->
            val (status, tone) = when (tab.phase) {
                is TerminalPhase.Live, is TerminalPhase.Connecting -> null to successColor()
                is TerminalPhase.Reconnecting -> "Reconnecting" to warningColor()
                is TerminalPhase.Exited, is TerminalPhase.Gone -> "Ended" to Desk.quiet
            }
            Swipeable(ZIcons.Close, "Close", { model.terminals.close(tab) }, Modifier.animateItem()) {
                DeskItem(
                    tab.name,
                    { onOpen(tab) },
                    detail = listOfNotNull(tab.folder, model.deviceName(tab.ref.deviceId), status).joinToString(" · "),
                    label = "${tab.name}, ${status ?: "live"}",
                    trailing = {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(tone))
                        FlatIconButton(ZIcons.Close, "Close ${tab.name}", { model.terminals.close(tab) }, size = 36.dp, glyph = 15.dp, tint = Desk.quiet)
                    },
                ) { ZIcon(ZIcons.Terminal, null, Modifier.size(16.dp), tint = Desk.soft) }
            }
        }
    }
}

@Composable
private fun ToolPane(summary: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}, rows: LazyListScope.() -> Unit) {
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SectionLabel(summary, Modifier.weight(1f))
            actions()
        }
        DeskRule()
        LazyColumn(Modifier.weight(1f).navigationBarsPadding(), contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 24.dp), content = rows)
    }
}

@Composable
private fun AgentItem(a: SubagentRow, now: Long, approval: Boolean, onStop: (() -> Unit)?, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val view = LocalView.current
    val running = a.state == SubagentState.RUNNING
    val about = if (a.isDelegated) delegatedDetail(a) else SubagentFormat.detail(a)
    val status = when {
        a.asks -> if (approval) "needs approval" else "has a question"
        running -> "working"
        a.state == SubagentState.FAILED -> "failed"
        else -> "done"
    }
    DeskItem(
        a.title,
        onOpen,
        detail = when {
            a.asks -> listOf(if (approval) "Needs approval" else "Has a question", about).filter { it.isNotEmpty() }.joinToString(" · ")
            a.state == SubagentState.FAILED -> if (about.isEmpty()) "Didn't finish" else "Failed · $about"
            running -> a.tail?.takeIf { !a.isDelegated } ?: about.ifEmpty { "Working" }
            else -> about.ifEmpty { "Finished" }
        },
        enabled = a.isDelegated || a.docId != null,
        label = listOf(a.title, status, about).filter { it.isNotEmpty() }.joinToString(", "),
        trailing = {
            if (running) {
                Text(SubagentFormat.elapsedSince(a.startedAtMs, now), style = Desk.detail, color = Desk.quiet)
                onStop?.let {
                    FlatIconButton(ZIcons.Stop, "Stop ${a.title}", {
                        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        it()
                    }, size = 36.dp, glyph = 15.dp)
                }
            } else if (a.isDelegated || a.docId != null) {
                ZIcon(ZIcons.ChevronRight, null, Modifier.size(14.dp), tint = Desk.quiet)
            }
        },
    ) {
        when {
            a.asks -> ZIcon(if (approval) ZIcons.StatusApproval else ZIcons.StatusInput, null, Modifier.size(16.dp), tint = warningColor())
            running -> Spinner(14.dp)
            a.state == SubagentState.DONE -> ZIcon(ZIcons.Check, null, Modifier.size(16.dp), tint = successColor())
            else -> ZIcon(ZIcons.Close, null, Modifier.size(16.dp), tint = scheme.error)
        }
    }
}

private const val ASK_HOLD_MS = 4_000L

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AskCard(ask: ChildAsk, onOpen: () -> Unit) {
    val view = LocalView.current
    val input = ask.input
    var held by remember(input?.requestId) { mutableStateOf<String?>(null) }
    LaunchedEffect(held) {
        if (held == null) return@LaunchedEffect
        delay(ASK_HOLD_MS)
        held = null
    }
    fun answer(questionId: String, label: String) {
        if (held != null) return
        held = label
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        if (!ask.answer(questionId, label)) {
            held = null
            view.performHapticFeedback(HapticFeedbackConstants.REJECT)
        }
    }

    @Composable
    fun Answer(questionId: String, value: String, label: String = value, tone: DeskTone = DeskTone.Secondary) =
        DeskButton(label, { answer(questionId, value) }, tone = tone, enabled = held == null || held == value, busy = held == value)

    val tone = warningColor()
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 42.dp, end = 10.dp, top = 2.dp, bottom = 10.dp)
            .clip(Desk.card)
            .background(tone.copy(alpha = 0.07f))
            .border(1.dp, tone.copy(alpha = 0.2f), Desk.card)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val q = input?.questions?.firstOrNull()
        val said = Desk.title.copy(fontSize = 13.5.sp)
        if (input == null || q == null) {
            Text("Needs you", style = said, color = Desk.soft)
            DeskButton("Answer in its chat", onOpen)
        } else if (input.isApproval) {
            val command = askCommand(q.question)
            if (command != null) {
                SelectionContainer {
                    Text(
                        command,
                        Modifier.fillMaxWidth().clip(Desk.control).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 10.dp, vertical = 8.dp),
                        fontFamily = GeistMono,
                        style = said.copy(fontSize = 12.5.sp, lineHeight = 18.sp),
                        maxLines = 8,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Text(q.question, style = said, maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Answer(q.id, "Yes", "Allow once", DeskTone.Primary)
                Answer(q.id, "No", "Deny")
            }
        } else {
            Text(q.question, style = said, maxLines = 6, overflow = TextOverflow.Ellipsis)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (answersInPlace(input)) for (option in q.options) Answer(q.id, option)
                DeskButton("Answer in its chat", onOpen, tone = DeskTone.Quiet, enabled = held == null)
            }
        }
    }
}

@Composable
private fun Swipeable(@DrawableRes icon: Int, label: String, onSwipe: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    SwipeToDismissBox(
        state = rememberSwipeToDismissBoxState(),
        modifier = modifier,
        enableDismissFromStartToEnd = false,
        onDismiss = { if (it == SwipeToDismissBoxValue.EndToStart) onSwipe() },
        backgroundContent = {
            Box(Modifier.fillMaxSize().clip(Desk.control).background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 20.dp), contentAlignment = Alignment.CenterEnd) {
                ZIcon(icon, label, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.error)
            }
        },
    ) { Box(Modifier.background(MaterialTheme.colorScheme.background)) { content() } }
}
