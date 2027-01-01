package sh.zeron.android.core

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.zeron.android.R
import sh.zeron.android.ZeronApplication
import java.net.HttpURLConnection
import java.net.URL

/** Looks for a newer APK among the releases; Android itself asks before installing one. */
class AppUpdate(private val app: Application, private val scope: CoroutineScope) {
    enum class Look { Idle, Looking, UpToDate, Unreachable }

    val current: String = app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "0"

    private val _newer = MutableStateFlow<String?>(null)
    val newer: StateFlow<String?> = _newer.asStateFlow()

    private val _look = MutableStateFlow(Look.Idle)
    val look: StateFlow<Look> = _look.asStateFlow()

    private var checkedAt: Long? = null

    /** Called each time the app is opened. */
    fun check() {
        UpdateJob.schedule(app)
        val now = SystemClock.elapsedRealtime()
        if (checkedAt?.let { now - it < CHECK_EVERY_MS } == true) return
        scope.launch { refresh() }
    }

    fun checkNow() {
        scope.launch { refresh() }
    }

    /** False when the releases couldn't be reached. */
    suspend fun refresh(): Boolean {
        checkedAt = SystemClock.elapsedRealtime()
        _look.value = Look.Looking
        val latest = withContext(Dispatchers.IO) { runCatching { fetchLatest() }.getOrNull() }
        if (latest == null) {
            checkedAt = null
            _look.value = Look.Unreachable
            return false
        }
        _newer.value = latest.takeIf { isNewer(it, current) }
        _look.value = Look.UpToDate
        return true
    }

    fun download() {
        val version = _newer.value ?: return
        runCatching { app.startActivity(apk(version)) }
    }

    /** Says it once per release, so a dismissed notification stays dismissed. */
    fun announce() {
        val version = _newer.value ?: return
        val told = app.getSharedPreferences("app-update", Context.MODE_PRIVATE)
        val manager = NotificationManagerCompat.from(app)
        if (told.getString("announced", null) == version || !manager.areNotificationsEnabled()) return
        app.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "A new version of Zeron is ready to download"
            },
        )
        val notification = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.zi_arrow_down)
            .setContentTitle("Zeron $version is ready")
            .setContentText("Tap to download it")
            .setContentIntent(PendingIntent.getActivity(app, 0, apk(version), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
            .onSuccess { told.edit().putString("announced", version).apply() }
            .onFailure { Log.w("Zeron", "update notification refused", it) }
    }

    private fun apk(version: String) =
        Intent(Intent.ACTION_VIEW, Uri.parse("$RELEASES/download/v$version/zeron-$version-android.apk")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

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
        const val CHECK_EVERY_MS = 60_000L
        private const val CHANNEL = "app-update"
        private const val NOTIFICATION_ID = 7103

        private fun parts(version: String): List<Int>? =
            version.split('.').map { it.toIntOrNull() ?: return null }.takeIf { it.size == 3 }

        fun isNewer(candidate: String, current: String): Boolean {
            val a = parts(candidate) ?: return false
            val b = parts(current) ?: return false
            return a.zip(b).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x > y } == true
        }
    }
}

/** Checks now and then while the app is closed, when Android finds it convenient. */
class UpdateJob : JobService() {
    private val scope = MainScope()
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val update = (application as ZeronApplication).model.update
        work = scope.launch {
            val reached = update.refresh()
            // On screen, the app says it itself.
            if (!ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) update.announce()
            jobFinished(params, !reached)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ID = 7103
        private const val EVERY_MS = 3 * 60 * 60 * 1000L

        fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java) ?: return
            // Scheduling again would restart the wait each time the app is opened.
            if (jobs.getPendingJob(ID) != null) return
            val job = JobInfo.Builder(ID, ComponentName(context, UpdateJob::class.java))
                .setPeriodic(EVERY_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
            runCatching { jobs.schedule(job) }.onFailure { Log.w("Zeron", "update check refused", it) }
        }
    }
}
