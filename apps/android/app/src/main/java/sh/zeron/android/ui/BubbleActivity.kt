package sh.zeron.android.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import sh.zeron.android.ZeronApplication
import sh.zeron.android.core.AgentNotifications
import sh.zeron.android.core.LaunchOptions
import sh.zeron.android.design.ZeronTheme

/// Hosts one chat inside a conversation bubble: the floating window the
/// system offers on an agent's needs-you notification.
class BubbleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val chatId = intent.getStringExtra(AgentNotifications.EXTRA_CHAT)
        if (chatId == null) {
            finish()
            return
        }
        val model = (application as ZeronApplication).model
        // The bubble may be the process's first window; a booted model keeps
        // its launch options.
        if (model.client.value == null) model.boot(LaunchOptions())
        AgentNotifications.opened(this, chatId)
        setContent {
            val appearance by model.appearance.collectAsState()
            ZeronTheme(appearance) {
                val shell = remember { TabletShellState() }
                Box(Modifier.fillMaxSize()) {
                    SessionScreen(
                        model,
                        chatId,
                        onBack = { finish() },
                        onOpenSideChat = { shell.show(chatId, InspectorPage.SideChat(it)) },
                        onOpenTerminal = { chat, terminal -> shell.show(chatId, InspectorPage.Terminal(terminal, chat)) },
                        onOpenSubagent = { parent, doc, title, running -> shell.show(chatId, InspectorPage.Subagent(parent, doc, title, running)) },
                    )
                    shell.inspector.lastOrNull()?.let { page ->
                        BackHandler { shell.pop() }
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { InspectorPageContent(model, shell, chatId, page) }
                    }
                }
            }
        }
    }
}
