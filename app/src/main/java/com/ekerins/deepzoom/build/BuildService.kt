package com.ekerins.deepzoom.build

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.ekerins.deepzoom.MainActivity
import com.ekerins.deepzoom.R
import com.ekerins.deepzoom.ui.formatDuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Keeps the app alive while tiles are being built, with a progress notification. */
class BuildService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val seenActive = HashSet<String>()
    private val notified = HashSet<String>()
    private lateinit var nm: NotificationManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CH_PROGRESS, "Building tiles", NotificationManager.IMPORTANCE_LOW),
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_DONE, "Image ready", NotificationManager.IMPORTANCE_DEFAULT),
        )
        ServiceCompat.startForeground(
            this, ID_PROGRESS, progressNotification(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        scope.launch {
            BuildManager.jobs.collect { jobs ->
                val running = jobs.values.firstOrNull { it.status == JobStatus.RUNNING }
                    ?: jobs.values.firstOrNull { it.status == JobStatus.QUEUED }
                for (j in jobs.values) {
                    if (j.active) seenActive.add(j.key)
                    if (j.status == JobStatus.DONE && j.key in seenActive && notified.add(j.key) &&
                        !AppVisibility.inForeground
                    ) {
                        nm.notify(j.key.hashCode(), doneNotification(j))
                    }
                }
                if (running == null) {
                    ServiceCompat.stopForeground(this@BuildService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    nm.notify(ID_PROGRESS, progressNotification(running))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            intent.getStringExtra(EXTRA_KEY)?.let { BuildManager.cancel(it) }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ limits data-sync services to 6 hours a day.
        BuildManager.cancelAll()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun openApp(key: String?): PendingIntent {
        val i = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (key != null) putExtra(MainActivity.EXTRA_OPEN_KEY, key)
        }
        return PendingIntent.getActivity(
            this, key?.hashCode() ?: 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun progressNotification(j: JobState?): Notification {
        val b = NotificationCompat.Builder(this, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openApp(j?.key))
        if (j == null || j.status == JobStatus.QUEUED) {
            b.setContentTitle("Preparing image").setProgress(0, 0, true)
        } else {
            val pct = (j.fraction * 100).toInt()
            val eta = j.etaMs?.let { " · about ${formatDuration(it)} left" } ?: ""
            b.setContentTitle("Building tiles: ${j.name}")
                .setContentText("$pct%$eta")
                .setProgress(1000, (j.fraction * 1000).toInt(), j.totalTiles == 0L)
            val cancel = Intent(this, BuildService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_KEY, j.key)
            b.addAction(
                0, "Cancel",
                PendingIntent.getService(this, 1, cancel, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        }
        return b.build()
    }

    private fun doneNotification(j: JobState): Notification =
        NotificationCompat.Builder(this, CH_DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Ready to view")
            .setContentText(j.name)
            .setAutoCancel(true)
            .setContentIntent(openApp(j.key))
            .build()

    companion object {
        const val CH_PROGRESS = "build"
        const val CH_DONE = "done"
        const val ID_PROGRESS = 1
        const val ACTION_CANCEL = "com.ekerins.deepzoom.CANCEL"
        const val EXTRA_KEY = "key"
    }
}

/** Set by MainActivity, so "ready" notifications only appear when the app isn't on screen. */
object AppVisibility {
    @Volatile var inForeground = false
}
