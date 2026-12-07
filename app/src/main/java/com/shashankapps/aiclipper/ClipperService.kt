package com.shashankapps.aiclipper

import android.app.Application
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
import android.os.PowerManager
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the process and CPU alive while AI Clipper is transcribing,
 * picking, rendering or downloading, and shows live progress in the notification shade.
 */
class ClipperService : Service() {

    companion object {
        private const val CHANNEL_WORK = "work"
        private const val CHANNEL_DONE = "done"
        private const val ID_WORK = 1
        private var doneId = 100

        fun start(context: Context) {
            val i = Intent(context, ClipperService::class.java)
            runCatching { context.startForegroundService(i) }
        }

        fun notifyDone(context: Context, title: String, text: String) {
            createChannels(context)
            val n = Notification.Builder(context, CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_stat_clip)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java).notify(doneId++, n)
        }

        private fun openApp(context: Context): PendingIntent =
            PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        private fun createChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_WORK, "Working in background", NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_DONE, "Finished", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannels(this)
        val first = build("Starting…", "", 0f)
        val type = if (Build.VERSION.SDK_INT >= 35) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        try {
            startForeground(ID_WORK, first, type)
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AIClipper:work")
                .apply { acquire(8 * 60 * 60 * 1000L) }
        }
        if (watcher == null) watcher = scope.launch { watch() }
        return START_NOT_STICKY
    }

    private suspend fun watch() {
        val engine = ClipperViewModel.get(application as Application)
        // Give the engine a moment to flip into its working state before checking.
        delay(1500)
        snapshotFlow {
            val dl = engine.downloads.entries.firstOrNull()
            Triple(
                engine.working,
                when {
                    engine.busy -> engine.stage
                    dl != null -> "Downloading ${dl.key.label} model"
                    else -> ""
                },
                if (engine.busy) engine.stageProgress else dl?.value ?: 0f,
            )
        }.collectLatest { (working, stage, progress) ->
            if (!working) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@collectLatest
            }
            getSystemService(NotificationManager::class.java)
                .notify(ID_WORK, build("AI Clipper is working", stage, progress))
            delay(1000) // throttle notification updates
        }
    }

    private fun build(title: String, text: String, progress: Float): Notification =
        Notification.Builder(this, CHANNEL_WORK)
            .setSmallIcon(R.drawable.ic_stat_clip)
            .setContentTitle(title)
            .setContentText(if (text.isBlank()) "Processing" else "$text · ${(progress * 100).toInt()}%")
            .setProgress(100, (progress * 100).toInt(), progress <= 0f)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(this))
            .build()

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 limits long foreground work to 6 h a day; stop cleanly if we ever hit it.
        ClipperViewModel.get(application as Application).cancel()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }
}
