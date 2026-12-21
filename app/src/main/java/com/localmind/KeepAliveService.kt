package com.localmind

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.os.PowerManager

/** Keeps the process (and CPU) alive while the AI is working, with a notification and a Stop button. */
class KeepAliveService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            (application as LocalMindApp).brain.stop()
            return START_STICKY
        }
        running = true
        wanted = true

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "AI is working", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, KeepAliveService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val action = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_media_pause), "Stop", stop
        ).build()
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("LocalMind is working")
            .setContentText("The task keeps running in the background. Tap to open.")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(open)
            .addAction(action)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "localmind:work").apply {
                setReferenceCounted(false)
                acquire(12 * 60 * 60 * 1000L)
            }
        }
        // Touch the brain: if Android restarted this service after killing the app,
        // this brings the interrupted task back (see MainViewModel.init).
        (application as LocalMindApp).brain
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        try {
            wakeLock?.release()
        } catch (e: Exception) {
            // already released
        }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "work"
        private const val NOTIFICATION_ID = 7
        private const val ACTION_STOP = "com.localmind.STOP"

        @Volatile var running = false
            private set

        @Volatile private var wanted = false
        private val handler = Handler(Looper.getMainLooper())

        /** Starts the service if it is not already running. */
        fun start(context: Context) {
            wanted = true
            if (!running) context.startForegroundService(Intent(context, KeepAliveService::class.java))
        }

        /**
         * Stops the service a few seconds later (unless work started again). Stopping right after
         * starting makes Android crash the app, so it never happens immediately.
         */
        fun stop(context: Context) {
            wanted = false
            handler.postDelayed({
                if (!wanted) context.stopService(Intent(context, KeepAliveService::class.java))
            }, 3000)
        }
    }
}
