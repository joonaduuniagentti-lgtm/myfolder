package io.github.joonaduuniagentti.myfolder

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * Keeps MyFolder alive in the background so that the computer can connect
 * whenever it joins the phone's hotspot. While nothing is connected the service
 * only holds a listening socket, which costs no measurable battery.
 */
class SyncService : Service() {
    override fun onCreate() {
        super.onCreate()
        NodeHolder.ensureChannel(this)
        try {
            startForeground(
                NodeHolder.NOTIFICATION_ID,
                NodeHolder.buildNotification(this, NodeHolder.statusLine()),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
            NodeHolder.serviceRunning = true
        } catch (_: Exception) {
            // The system refused a foreground start (for example from the background).
            // The app still works while it is open; the service is retried on the next launch.
            stopSelf()
            return
        }
        NodeHolder.startAsync(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        NodeHolder.serviceRunning = false
        NodeHolder.releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        fun start(context: Context) {
            if (!NodeHolder.canRun(context)) return
            try {
                context.startForegroundService(Intent(context, SyncService::class.java))
            } catch (_: Exception) {
                // Not allowed right now; the node still runs while the app is open.
            }
        }
    }
}

/** Starts the service after the phone has booted or the app has been updated, if the app has been set up. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) SyncService.start(context)
    }
}
