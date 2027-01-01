package sh.zeron.android.core

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import uniffi.zeron_core.ChatIndicator

/** The chats this phone notifies about. Kept on the phone alone: a computer never hears of them. */
class ChatAlerts(private val settings: SharedPreferences) {
    private val _on = MutableStateFlow(settings.getStringSet(KEY, emptySet())!!.toSet())
    val on: StateFlow<Set<String>> = _on.asStateFlow()

    operator fun contains(chatId: String) = chatId in _on.value

    fun set(chatId: String, on: Boolean) = save(if (on) _on.value + chatId else _on.value - chatId)

    fun clear() = save(emptySet())

    private fun save(chats: Set<String>) {
        _on.value = chats
        settings.edit().putStringSet(KEY, chats).apply()
    }

    /** What each chat was last seen doing, for a watcher the system stopped and started again. */
    var lastSeen: Map<String, ChatIndicator>
        get() = settings.getStringSet(SEEN, emptySet())!!.mapNotNull { entry ->
            val name = entry.substringBefore(' ')
            ChatIndicator.entries.firstOrNull { it.name == name }?.let { entry.substringAfter(' ') to it }
        }.toMap()
        set(value) = settings.edit().putStringSet(SEEN, value.map { (id, indicator) -> "${indicator.name} $id" }.toSet()).apply()

    private companion object {
        const val KEY = "alertChats"
        const val SEEN = "alertChatsSeen"
    }
}

enum class ChatAlert { Asks, Finished, Failed }

private val busy = setOf(ChatIndicator.WORKING, ChatIndicator.WAITING)

/** What going from [before] to [now] is worth saying, if anything. */
internal fun alertFor(before: ChatIndicator?, now: ChatIndicator): ChatAlert? = when {
    before == null || before == now -> null
    now == ChatIndicator.AWAITING_INPUT -> ChatAlert.Asks
    before !in busy && before != ChatIndicator.AWAITING_INPUT -> null
    now == ChatIndicator.ERRORED -> ChatAlert.Failed
    now == ChatIndicator.COMPLETED || now == ChatIndicator.IDLE -> ChatAlert.Finished
    else -> null
}
