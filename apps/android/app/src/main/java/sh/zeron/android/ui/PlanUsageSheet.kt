package sh.zeron.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import sh.zeron.android.core.AppModel
import uniffi.zeron_core.DeviceAccountInfo
import uniffi.zeron_core.UsageWindowInfo
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

private val PLAN_NAMES = linkedMapOf(
    "claude-code" to "Claude",
    "droid" to "Factory Droid",
    "codex" to "Codex",
    "cursor" to "Cursor",
    "grok" to "Grok",
    "devin" to "Devin",
    "antigravity" to "Antigravity",
)

/** The logins in use across computers, Claude first. One plan signed in on two computers is listed once. */
internal fun planUsage(computers: List<List<DeviceAccountInfo>>): List<DeviceAccountInfo> =
    computers.flatten()
        .filter { it.active && it.harness in PLAN_NAMES && (it.usage.isNotEmpty() || it.usageError != null) }
        .sortedByDescending { it.usage.isNotEmpty() }
        .distinctBy { it.harness to (it.email ?: it.id) }
        .sortedBy { PLAN_NAMES.keys.indexOf(it.harness) }

@Composable
fun PlanUsageSheet(model: AppModel, onDismiss: () -> Unit) {
    val client by model.client.collectAsState()
    val workspace by model.workspace.collectAsState()
    val online = workspace?.devices.orEmpty().filter { it.isExecutionHost && it.online }.map { it.id }
    var plans by remember { mutableStateOf<List<DeviceAccountInfo>?>(null) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(client, online) {
        val c = client ?: return@LaunchedEffect
        val replies = coroutineScope {
            online.map { id ->
                async {
                    try {
                        c.devicePlanUsage(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll()
        }
        failed = replies.isNotEmpty() && replies.all { it == null }
        plans = planUsage(replies.filterNotNull())
    }

    DeskSheet("Plan usage", onDismiss) {
        val shown = plans
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            when {
                online.isEmpty() -> Note("No computer is online. Usage is read from your computers.")
                shown == null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Spinner()
                    Note("Checking usage…")
                }
                failed -> Note("Your computers didn't answer. Close this and try again.")
                shown.isEmpty() -> Note("No usage yet. Sign in to Claude or Droid on your computer to see it here.")
                else -> shown.forEach { PlanCard(it) }
            }
        }
    }
}

@Composable
private fun Note(text: String) = Text(text, style = Desk.detail, color = Desk.quiet)

@Composable
private fun PlanCard(plan: DeviceAccountInfo) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(PLAN_NAMES[plan.harness].orEmpty(), Modifier.weight(1f), style = Desk.title.copy(fontWeight = FontWeight.Medium))
            plan.planLabel?.let { Note(it) }
        }
        plan.usage.forEach { PlanMeter(it) }
        plan.usageError?.let { Note(it) }
    }
}

@Composable
private fun PlanMeter(window: UsageWindowInfo) {
    val used = window.usedFraction.coerceIn(0f, 1f)
    val tone = when {
        used >= 0.95f -> MaterialTheme.colorScheme.error
        used >= 0.8f -> Color(0xFFD97706)
        else -> MaterialTheme.colorScheme.primary
    }
    val words = listOfNotNull("${(used * 100).roundToInt()}%", window.resetsAtMs?.let { "resets ${resetLabel(it)}" }).joinToString(" · ")
    Column(
        Modifier.clearAndSetSemantics { contentDescription = "${window.label}: $words" },
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row {
            Text(window.label, Modifier.weight(1f), style = Desk.detail, color = Desk.soft)
            Note(words)
        }
        Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Desk.selected)) {
            Box(Modifier.fillMaxWidth(used).fillMaxHeight().background(tone))
        }
    }
}
