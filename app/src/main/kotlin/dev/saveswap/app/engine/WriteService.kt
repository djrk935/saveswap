package dev.saveswap.app.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import dev.saveswap.R

/**
 * Keeps SaveSwap in the foreground while [Engine.run] writes a change, so Android doesn't kill or freeze it halfway when
 * the user leaves it (rule 6). It shows one quiet, ongoing notification ("Changing …"); without notification permission,
 * Android lists the app as running instead. If the process dies anyway, the pipeline's pending.json still records the run.
 */
class WriteService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    // Commands arrive in order, so a stop is always handled after its start's startForeground.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId) // a start sent meanwhile keeps the service on
        } else {
            try {
                startForeground(ID, notification(intent?.getStringExtra(EXTRA_TEXT).orEmpty()), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } catch (e: Exception) {
                stopSelf(startId) // the write goes on without it
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(text: String): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Changes in progress", NotificationManager.IMPORTANCE_LOW))
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_upload_file)
            .setContentTitle(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "changes"
        private const val EXTRA_TEXT = "text"
        internal const val ACTION_STOP = "dev.saveswap.action.STOP_WRITE"

        /** Starts the service, [text] on its notification. False when Android refuses: the write then goes on without it. */
        fun start(context: Context, text: String): Boolean = try {
            context.startForegroundService(Intent(context, WriteService::class.java).putExtra(EXTRA_TEXT, text))
            true
        } catch (e: Exception) { // ForegroundServiceStartNotAllowedException and the like: pending.json still covers a kill
            false
        }

        /**
         * Ends a service [start] began, through its own queue: stopService could land before its startForeground, which
         * crashes the app.
         */
        fun stop(context: Context) {
            try {
                context.startService(Intent(context, WriteService::class.java).setAction(ACTION_STOP))
            } catch (e: Exception) {
                // Gone already: nothing to end.
            }
        }
    }
}
