package sh.zeron.android.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.ServiceCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.cancel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import sh.zeron.android.MainActivity
import sh.zeron.android.R
import sh.zeron.android.ZeronApplication
import sh.zeron.android.ui.BubbleActivity
import uniffi.zeron_core.ChatIndicator
import uniffi.zeron_core.SessionRow

/// Posts the notifications of a chat whose bell is on: one that starts needing
/// input becomes a conversation notification that the system can float as a
/// bubble, and a run that ends becomes a plain one.
object AgentNotifications {
    const val EXTRA_CHAT = "chat"
    private const val CHANNEL_NEEDS_YOU = "agent-needs-you"
    private const val CHANNEL_ENDED = "agent-ended"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_NEEDS_YOU) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_NEEDS_YOU, "Agent needs you", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "An agent is waiting on your answer or approval"
                },
            )
        }
        if (manager.getNotificationChannel(CHANNEL_ENDED) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ENDED, "Agent finished", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "An agent completed or failed while you were away"
                },
            )
        }
    }

    fun needsYou(context: Context, row: SessionRow, question: String?) {
        ensureChannels(context)
        val person = Person.Builder()
            .setName(row.harnessLabel ?: "Agent")
            .setIcon(IconCompat.createWithResource(context, R.drawable.zi_status_input))
            .setBot(true)
            .build()
        // Bubbles require a long-lived shortcut carrying the same conversation id.
        val shortcut = ShortcutInfoCompat.Builder(context, shortcutId(row.id))
            .setLongLived(true)
            .setShortLabel(row.title.ifBlank { "Zeron chat" })
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(openIntent(context, row.id).setAction(Intent.ACTION_VIEW))
            .setPerson(person)
            .build()
        runCatching { ShortcutManagerCompat.pushDynamicShortcut(context, shortcut) }
            .onFailure { Log.w("Zeron", "shortcut push refused", it) }
        val bubbleIntent = PendingIntent.getActivity(
            context,
            row.id.hashCode(),
            Intent(context, BubbleActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .putExtra(EXTRA_CHAT, row.id),
            // The system mutates bubble intents when expanding them.
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val bubble = NotificationCompat.BubbleMetadata.Builder(
            bubbleIntent,
            IconCompat.createWithResource(context, R.drawable.zi_status_input),
        )
            .setDesiredHeight(640)
            .build()
        val style = NotificationCompat.MessagingStyle(person)
            .setConversationTitle(row.title.ifBlank { null })
            .addMessage(question ?: "Waiting for your answer", System.currentTimeMillis(), person)
        val notification = NotificationCompat.Builder(context, CHANNEL_NEEDS_YOU)
            .setSmallIcon(R.drawable.zi_status_input)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setStyle(style)
            .setShortcutId(shortcutId(row.id))
            .addPerson(person)
            .setBubbleMetadata(bubble)
            .setContentIntent(tapIntent(context, row.id))
            .setAutoCancel(true)
            .build()
        post(context, row.id, notification)
    }

    fun ended(context: Context, row: SessionRow, failed: Boolean) {
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ENDED)
            .setSmallIcon(if (failed) R.drawable.zi_danger_triangle else R.drawable.zi_check)
            .setContentTitle(row.title.ifBlank { "Zeron chat" })
            .setSubText(if (failed) "Failed" else "Finished")
            .setContentText(if (failed) "The run failed" else row.preview ?: "Done")
            .setContentIntent(tapIntent(context, row.id))
            .setAutoCancel(true)
            .build()
        post(context, row.id, notification)
    }

    /// Opening a chat settles its notification; a bubbled one is left alone so
    /// the bubble survives.
    fun opened(context: Context, chatId: String) {
        val manager = NotificationManagerCompat.from(context)
        val bubbled = runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.activeNotifications
                ?.any { it.id == id(chatId) && it.notification.bubbleMetadata != null }
        }.getOrNull() == true
        if (!bubbled) manager.cancel(id(chatId))
    }

    /// What it said no longer matters: the question was answered elsewhere, or the bell went off.
    fun settled(context: Context, chatId: String) = NotificationManagerCompat.from(context).cancel(id(chatId))

    private fun post(context: Context, chatId: String, notification: Notification) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        runCatching { NotificationManagerCompat.from(context).notify(id(chatId), notification) }
            .onFailure { Log.w("Zeron", "agent notification refused", it) }
    }

    private fun tapIntent(context: Context, chatId: String): PendingIntent = PendingIntent.getActivity(
        context,
        chatId.hashCode(),
        openIntent(context, chatId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun openIntent(context: Context, chatId: String): Intent =
        Intent(context, MainActivity::class.java)
            .putExtra("route", "chat:$chatId")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun shortcutId(chatId: String) = "chat:$chatId"

    private fun id(chatId: String) = 7200 + (chatId.hashCode() and 0x3FFFFF)
}

/// Keeps the phone connected while a chat's bell is on, and says when that chat asks something or
/// ends its turn. Started (as a plain service) while the app is still visible, because Android 12+
/// refuses a foreground start from the background. When the app backgrounds it promotes itself to
/// a foreground hold, the allowance having been captured at start.
class AgentWatchService : Service(), DefaultLifecycleObserver {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val model get() = (application as ZeronApplication).model
    private var watcher: Job? = null
    private val last = HashMap<String, ChatIndicator>()
    private var saved: Map<String, ChatIndicator> = emptyMap()
    private val ending = HashMap<String, Job>()
    private var held = false
    private var background = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_OFF) model.alertsOff()
        if (model.alerts.on.value.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        if (watcher == null) {
            if (intent == null) {
                // The system stopped the whole app and is starting this again without it.
                last.putAll(model.alerts.lastSeen)
                model.boot(LaunchOptions())
            }
            ProcessLifecycleOwner.get().lifecycle.addObserver(this)
            watcher = scope.launch {
                launch {
                    model.alerts.on.collect { chats ->
                        if (chats.isEmpty()) return@collect stopSelf()
                        last.keys.retainAll(chats)
                        observe()
                    }
                }
                model.workspace.collect { observe() }
            }
        }
        if (intent == null) hold()
        return START_STICKY
    }

    override fun onStart(owner: LifecycleOwner) {
        background = false
        for (chat in model.openChats) AgentNotifications.opened(this, chat)
        // Seen on screen again: the quiet hold can go, the watcher stays.
        if (held) {
            held = false
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    override fun onStop(owner: LifecycleOwner) = hold()

    private fun hold() {
        background = true
        // Only `specialUse` has no limit of hours a day; before Android 14 no type has one.
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, summary(watched()), type)
            held = true
        } catch (e: Exception) {
            Log.w("Zeron", "agent watch hold refused", e)
            stopSelf()
        }
    }

    private fun watched(): List<SessionRow> = model.alerts.on.value.mapNotNull(model::row).filter { !it.archived }

    private fun observe() {
        val rows = watched()
        if (model.workspace.value?.synced == true) {
            val gone = model.alerts.on.value - rows.map { it.id }.toSet()
            for (chat in gone) model.setAlert(chat, false)
        }
        for (row in rows) {
            val before = last[row.id]
            // A computer that can't be reached looks like one at rest.
            if (!row.deviceOnline && before != null) continue
            if (row.indicator != before) ending.remove(row.id)?.cancel()
            when (alertFor(before, row.indicator)) {
                ChatAlert.Asks -> ask(row.id)
                ChatAlert.Finished -> end(row.id, failed = false)
                ChatAlert.Failed -> end(row.id, failed = true)
                null -> if (before == ChatIndicator.AWAITING_INPUT && row.indicator != before) AgentNotifications.settled(this, row.id)
            }
            last[row.id] = row.indicator
        }
        if (last != saved) {
            saved = HashMap(last)
            model.alerts.lastSeen = last
        }
        if (held) {
            runCatching { NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, summary(rows)) }
        }
    }

    /// Nothing is said until the chat has stayed at rest a moment: between two queued messages it
    /// looks finished too.
    private fun end(chatId: String, failed: Boolean) {
        ending[chatId] = scope.launch {
            delay(SETTLE_MS)
            ending.remove(chatId)
            val row = model.row(chatId) ?: return@launch
            if (row.deviceOnline && away(chatId)) AgentNotifications.ended(this@AgentWatchService, row, failed)
        }
    }

    /// The list says a chat asks before the chat itself has arrived with the question.
    private fun ask(chatId: String) {
        ending[chatId] = scope.launch {
            val words = if (away(chatId)) withTimeoutOrNull(QUESTION_MS) { question(chatId) } else null
            ending.remove(chatId)
            val row = model.row(chatId) ?: return@launch
            if (away(chatId)) AgentNotifications.needsYou(this@AgentWatchService, row, words)
        }
    }

    private suspend fun question(chatId: String): String {
        val client = model.client.value ?: awaitCancellation()
        val session = runCatching { client.openSession(chatId) }.getOrNull() ?: awaitCancellation()
        session.use {
            while (true) {
                it.composer().openInput?.questions?.firstOrNull()?.question?.let { words -> return words }
                delay(200)
            }
        }
    }

    private fun away(chatId: String) = chatId in model.alerts && (background || chatId !in model.openChats)

    private fun summary(rows: List<SessionRow>): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Watching chats", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shown while Zeron waits to notify you about a chat"
                    setShowBadge(false)
                },
            )
        }
        val chats = model.alerts.on.value.size
        val title = rows.singleOrNull()?.takeIf { chats == 1 }?.title?.ifBlank { null }?.let { "Watching “$it”" } ?: "Watching $chats chats"
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val off = PendingIntent.getService(
            this,
            1,
            Intent(this, AgentWatchService::class.java).setAction(ACTION_OFF),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.zi_bell)
            .setContentTitle(title)
            .setContentText("You'll hear when it asks something or finishes".takeIf { chats == 1 } ?: "You'll hear when one asks something or finishes")
            .setContentIntent(open)
            .addAction(0, "Turn off", off)
            .setSilent(true)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        running = false
        ProcessLifecycleOwner.get().lifecycle.removeObserver(this)
        scope.cancel()
        (application as? ZeronApplication)?.model?.agentWatchEnded()
        super<Service>.onDestroy()
    }

    companion object {
        private const val CHANNEL = "chat-watch"
        private const val NOTIFICATION_ID = 7102
        private const val ACTION_OFF = "sh.zeron.android.ALERTS_OFF"
        private const val SETTLE_MS = 2_500L
        private const val QUESTION_MS = 5_000L

        @Volatile var running = false
            private set

        fun start(context: Context) {
            if (running) return
            try {
                context.startService(Intent(context, AgentWatchService::class.java))
            } catch (e: Exception) {
                Log.w("Zeron", "agent watch refused", e)
            }
        }
    }
}
