package sh.zeron.android.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import sh.zeron.android.core.AppModel

sealed interface InspectorPage {
    data class Terminal(val terminalId: String?, val chat: String? = null) : InspectorPage
    data class Subagent(val parent: String, val doc: String, val title: String, val running: Boolean) : InspectorPage
    data class SideChat(val id: String) : InspectorPage
}

@Stable
class TabletShellState {
    var selected by mutableStateOf<String?>(null)
        private set
    var sidebar by mutableStateOf(true)
    var searching by mutableStateOf(false)
    var settings by mutableStateOf<String?>(null)
    var draftToken by mutableIntStateOf(0)
        private set
    var inspectorChat by mutableStateOf<String?>(null)
        private set
    val inspector = mutableStateListOf<InspectorPage>()
    val inspectorShown: Boolean get() = inspectorChat != null && inspector.isNotEmpty()

    /** Bumped to have the selected chat turn to its agents and side chats, or back. */
    var sideWorkAsked by mutableIntStateOf(0)

    fun select(id: String?) {
        selected = id
        if (inspectorChat != id) hideInspector()
    }

    fun newSession() {
        select(null)
        draftToken++
    }

    /** Opened from the chat itself, a page takes the place of whatever was beside it. */
    fun show(chatId: String, page: InspectorPage) {
        inspectorChat = chatId
        if (inspector.singleOrNull() == page) return
        inspector.clear()
        inspector.add(page)
    }

    fun push(page: InspectorPage) {
        inspector.add(page)
    }

    fun pop() {
        if (inspector.size > 1) inspector.removeAt(inspector.lastIndex) else hideInspector()
    }

    fun hideInspector() {
        inspector.clear()
        inspectorChat = null
    }
}

@Composable
fun TabletShell(
    model: AppModel,
    shell: TabletShellState,
    roomy: Boolean,
    sidebarWidth: androidx.compose.ui.unit.Dp,
    sidebar: @Composable () -> Unit,
    session: @Composable (String) -> Unit,
    draft: @Composable () -> Unit,
    page: @Composable (chatId: String, page: InspectorPage) -> Unit,
) {
    val sidebarShown = shell.sidebar && !(shell.inspectorShown && !roomy)
    androidx.activity.compose.BackHandler(!shell.inspectorShown && shell.searching) { shell.searching = false }
    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        AnimatedVisibility(sidebarShown, enter = expandHorizontally() + fadeIn(), exit = shrinkHorizontally() + fadeOut()) {
            Row(Modifier.fillMaxHeight()) {
                Box(Modifier.width(sidebarWidth).fillMaxHeight()) { sidebar() }
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            val id = shell.selected
            if (id != null) {
                key(id) { session(id) }
            } else {
                key(shell.draftToken) { draft() }
            }
        }
        AnimatedVisibility(
            shell.inspectorShown,
            enter = expandHorizontally() + fadeIn(),
            exit = shrinkHorizontally() + fadeOut(),
        ) {
            // Registered as the pane opens, so Back closes it before it leaves the chat's own tab.
            androidx.activity.compose.BackHandler(shell.inspectorShown) { shell.pop() }
            Row(Modifier.fillMaxHeight()) {
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Box(Modifier.width(400.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
                    val chat = shell.inspectorChat
                    val top = shell.inspector.lastOrNull()
                    if (chat != null && top != null) {
                        AnimatedContent(
                            shell.inspector.size to top,
                            transitionSpec = {
                                val forward = targetState.first >= initialState.first
                                (slideInHorizontally { if (forward) it else -it / 3 } + fadeIn()) togetherWith
                                    (slideOutHorizontally { if (forward) -it / 3 else it } + fadeOut())
                            },
                            label = "inspector",
                        ) { (_, p) -> page(chat, p) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun InspectorPageContent(model: AppModel, shell: TabletShellState, chatId: String, page: InspectorPage) {
    when (page) {
        is InspectorPage.Terminal -> TerminalScreen(model, page.chat ?: chatId, terminalId = page.terminalId, onBack = shell::pop, raiseKeyboard = false)
        is InspectorPage.Subagent -> SubagentScreen(
            model,
            parentId = page.parent,
            docId = page.doc,
            title = page.title,
            running = page.running,
            onBack = shell::pop,
            onOpenSubagent = { parent, doc, title, running -> shell.push(InspectorPage.Subagent(parent, doc, title, running)) },
        )
        is InspectorPage.SideChat -> SessionScreen(
            model,
            page.id,
            onBack = shell::pop,
            onOpenSideChat = { id -> shell.push(InspectorPage.SideChat(id)) },
            onOpenChat = shell::select,
            onOpenTerminal = { chat, terminal -> shell.push(InspectorPage.Terminal(terminal, chat)) },
            onOpenSubagent = { parent, doc, title, running -> shell.push(InspectorPage.Subagent(parent, doc, title, running)) },
        )
    }
}
