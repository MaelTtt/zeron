package sh.zeron.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import sh.zeron.android.core.AppModel
import sh.zeron.android.core.TerminalTab
import uniffi.zeron_core.CoreException
import uniffi.zeron_core.InputRequest
import uniffi.zeron_core.SessionHandle
import uniffi.zeron_core.SessionRow
import uniffi.zeron_core.SubagentRow
import uniffi.zeron_core.SubagentState
import uniffi.zeron_core.UserInputAnswer

@Stable
class Companions(val agents: List<SubagentRow>, val sideChats: List<SessionRow>, val terminals: List<TerminalTab>) {
    val runningAgents: Int get() = agents.count { it.state == SubagentState.RUNNING }
    val askingAgents: Int get() = agents.count { it.asks }
}

val SubagentRow.isDelegated: Boolean get() = chatId != null

internal fun sideChatsOf(children: List<SessionRow>): List<SessionRow> = children.filter { !it.archived && !it.delegated }

internal fun orderedAgents(agents: List<SubagentRow>): List<SubagentRow> {
    val (delegated, native) = agents.partition { it.isDelegated }
    val live = compareByDescending<IndexedValue<SubagentRow>> { it.value.state == SubagentState.RUNNING }
    return native.withIndex().sortedWith(live.thenByDescending { it.index }).map { it.value } +
        delegated.withIndex().sortedWith(compareByDescending<IndexedValue<SubagentRow>> { it.value.asks }.then(live).thenBy { it.index }).map { it.value }
}

internal fun delegatedDetail(a: SubagentRow): String = listOfNotNull(a.kind, a.deviceName).joinToString(" · ")

internal fun askCommand(question: String): String? {
    Regex("```[^\\n]*\\n([\\s\\S]*?)```").find(question)?.let { return it.groupValues[1].trim().ifEmpty { null } }
    return Regex("`([^`]+)`").find(question)?.groupValues?.get(1)?.trim()?.ifEmpty { null }
}

internal fun answersInPlace(input: InputRequest): Boolean =
    !input.isApproval && input.questions.size == 1 && input.questions[0].let { !it.multiSelect && it.options.size in 1..5 }

@Composable
fun rememberCompanions(model: AppModel, chatId: String, includeSideChats: Boolean = true): Companions {
    fun load() = Companions(
        model.sessionSubagents(chatId),
        if (includeSideChats) model.sideChats(chatId) else emptyList(),
        model.terminals.tabs(chatId),
    )
    var value by remember(chatId) { mutableStateOf(load()) }
    LaunchedEffect(chatId, includeSideChats) {
        val dirty = Channel<Unit>(Channel.CONFLATED)
        launch { model.sessionEvents.collect { if (it == chatId) dirty.trySend(Unit) } }
        launch { model.workspace.collect { dirty.trySend(Unit) } }
        launch { model.terminals.changes.collect { if (it == chatId) dirty.trySend(Unit) } }
        for (unit in dirty) {
            value = load()
            delay(250)
        }
    }
    return value
}

fun forkError(e: Exception): String = when (e) {
    is CoreException.HostUnavailable -> "Its computer isn't reachable right now"
    is CoreException.Unsupported -> "Its computer needs a newer Zeron to fork"
    else -> "Couldn't fork this chat"
}

@Stable
class ChildAsk(val chatId: String, private val handle: SessionHandle) {
    var input by mutableStateOf(runCatching { handle.composer().openInput }.getOrNull())
        private set

    fun refresh() {
        input = runCatching { handle.composer().openInput }.getOrNull()
    }

    fun answer(questionId: String, label: String): Boolean =
        input?.let { i -> runCatching { handle.respondInput(i.requestId, listOf(UserInputAnswer(questionId, listOf(label)))) }.isSuccess } ?: false
}

@Composable
fun rememberChildAsks(model: AppModel, chatIds: List<String>): Map<String, ChildAsk> {
    val client by model.client.collectAsState()
    val core = client ?: return emptyMap()
    val out = LinkedHashMap<String, ChildAsk>()
    for (id in chatIds) key(id) {
        val handle = remember(core) { runCatching { core.session(id) ?: core.openSession(id) }.getOrNull() }
        if (handle != null) {
            val ask = remember(handle) { ChildAsk(id, handle) }
            DisposableEffect(handle) {
                onDispose {
                    handle.close()
                    if (id !in model.openChats) runCatching { core.closeSession(id) }
                }
            }
            LaunchedEffect(handle) {
                ask.refresh()
                val dirty = Channel<Unit>(Channel.CONFLATED)
                launch { model.sessionEvents.collect { if (it == id) dirty.trySend(Unit) } }
                launch { model.workspace.collect { dirty.trySend(Unit) } }
                for (unit in dirty) ask.refresh()
            }
            out[id] = ask
        }
    }
    return out
}
