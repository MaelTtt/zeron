package sh.zeron.android.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import sh.zeron.android.core.AppModel
import sh.zeron.android.design.ZIcon
import sh.zeron.android.design.ZIcons

/** Turns a chat's bell on or off, asking the system first for what it needs to ring. */
@Composable
fun rememberBellToggle(model: AppModel): (chatId: String) -> Unit {
    val context = LocalContext.current
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    fun on(chatId: String) {
        model.setAlert(chatId, true)
        if (!askToStayAwake(context, model)) model.toast("You'll be notified when this chat asks something or finishes")
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val chat = asking ?: return@rememberLauncherForActivityResult
        asking = null
        if (granted) on(chat) else blocked(context, model)
    }
    return remember(model, context) {
        { chatId ->
            when {
                chatId in model.alerts -> model.setAlert(chatId, false)
                Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED -> {
                    asking = chatId
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                !NotificationManagerCompat.from(context).areNotificationsEnabled() -> blocked(context, model)
                else -> on(chatId)
            }
        }
    }
}

private fun blocked(context: Context, model: AppModel) = model.toast("Notifications are off for Zeron on this phone", "Settings") {
    context.startActivity(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

/** Without this a phone at rest may cut the connection to the server. Asked once; true when it was. */
@SuppressLint("BatteryLife")
private fun askToStayAwake(context: Context, model: AppModel): Boolean {
    val power = context.getSystemService(PowerManager::class.java) ?: return false
    if (power.isIgnoringBatteryOptimizations(context.packageName) || !model.firstBell()) return false
    return runCatching {
        context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
    }.isSuccess
}

@Composable
fun BellButton(model: AppModel, chatId: String, modifier: Modifier = Modifier) {
    val on by model.alerts.on.collectAsState()
    val toggle = rememberBellToggle(model)
    val ringing = chatId in on
    FlatIconButton(
        ZIcons.Bell,
        if (ringing) "Stop notifying me about this chat" else "Notify me when this chat asks something or finishes",
        { toggle(chatId) },
        modifier,
        tint = if (ringing) MaterialTheme.colorScheme.primary else Desk.soft,
        fill = if (ringing) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent,
    )
}

/** Every bell in one line, with the one tap that turns them all off. */
@Composable
fun BellBar(model: AppModel, modifier: Modifier = Modifier) {
    val on by model.alerts.on.collectAsState()
    AnimatedVisibility(on.isNotEmpty(), modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .clip(Desk.card)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ZIcon(ZIcons.Bell, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Text(
                "Notifying you about ${counted(on.size, "chat")}",
                style = Desk.title.copy(fontSize = 13.5.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            DeskButton("Turn off", model::alertsOff, tone = DeskTone.Quiet)
        }
    }
}
