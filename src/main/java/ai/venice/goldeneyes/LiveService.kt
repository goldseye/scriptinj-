package ai.venice.goldeneyes

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Keeps the process, and with it the adb socket, alive while the game is in front. */
class LiveService : Service() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH, "live session", NotificationManager.IMPORTANCE_LOW)
        )
        val n: Notification = Notification.Builder(this, CH)
            .setContentTitle("live session")
            .setContentText("keeping the injector session open")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(1, n)
        }
    }

    // Never restart after the app process dies: a new process has no live
    // session, so a restarted service would only show a dead notification.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY

    override fun onDestroy() {
        Wireless.close()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CH = "ge_live"
        fun start(c: Context) = c.startForegroundService(Intent(c, LiveService::class.java))
        fun stop(c: Context) = c.stopService(Intent(c, LiveService::class.java))
    }
}
