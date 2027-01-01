package sh.zeron.android.core

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** Looks for a newer APK among the releases; Android itself asks before installing one. */
class AppUpdate(private val app: Application, private val scope: CoroutineScope) {
    val current: String = app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "0"

    private val _newer = MutableStateFlow<String?>(null)
    val newer: StateFlow<String?> = _newer.asStateFlow()

    private var checkedAt: Long? = null

    fun check() {
        val now = SystemClock.elapsedRealtime()
        if (checkedAt?.let { now - it < CHECK_EVERY_MS } == true) return
        checkedAt = now
        scope.launch {
            val latest = withContext(Dispatchers.IO) { runCatching { fetchLatest() }.getOrNull() }
            if (latest == null) checkedAt = null else _newer.value = latest.takeIf { isNewer(it, current) }
        }
    }

    fun download() {
        val version = _newer.value ?: return
        val apk = Uri.parse("$RELEASES/download/v$version/zeron-$version-android.apk")
        runCatching { app.startActivity(Intent(Intent.ACTION_VIEW, apk).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun fetchLatest(): String? {
        val connection = URL("$RELEASES/latest/download/latest.txt").openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        return try {
            if (connection.responseCode != 200) return null
            connection.inputStream.bufferedReader().use { it.readLine() }?.trim()?.takeIf { parts(it) != null }
        } finally {
            connection.disconnect()
        }
    }

    internal companion object {
        const val RELEASES = "https://github.com/MaelTtt/zeron/releases"
        const val CHECK_EVERY_MS = 6 * 60 * 60 * 1000L

        private fun parts(version: String): List<Int>? =
            version.split('.').map { it.toIntOrNull() ?: return null }.takeIf { it.size == 3 }

        fun isNewer(candidate: String, current: String): Boolean {
            val a = parts(candidate) ?: return false
            val b = parts(current) ?: return false
            return a.zip(b).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x > y } == true
        }
    }
}
