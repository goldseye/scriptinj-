package ai.venice.goldeneyes

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the Goldeneyes game menu alive: owns the shell connection, the
 * optional overlay window, and the input watcher. It runs as a foreground
 * service only while the menu is switched on.
 */
class AdbMenuService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var overlay: AdbOverlay? = null
    private var shown = false
    private var reconnectJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createChannel()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif: Notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("Goldeneyes game menu")
            .setContentText("running. open the Goldeneyes app for features and keybinds")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        val started = try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(2, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(2, notif)
            }
            true
        } catch (_: Throwable) { false }
        if (!started) {
            runCatching { AdbMenu.markServiceFailed(applicationContext) }
            Toast.makeText(applicationContext, "Could not start the game menu service", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        AdbMenu.restore(applicationContext)

        scope.launch {
            AdbMenu.notices.collect { msg ->
                Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
            }
        }
        scope.launch {
            AdbMenu.badNotices.collect { msg ->
                Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
            }
        }
        scope.launch {
            AdbMenu.overlayVisible.collect { on -> setOverlay(on) }
        }
        scope.launch {
            AdbMenu.enabledFlow.collect { on ->
                if (!on) {
                    AdbMenu.overlayVisible.value = false
                    stopSelf()
                }
            }
        }
        reconnectJob = scope.launch {
            while (isActive) {
                if (AdbMenu.enabled && !AdbSh.state.value.connected) {
                    // Short Ocular Migraine wait on automatic retries so an
                    // unanswered debugging prompt is not held open for long.
                    runCatching { AdbSh.connect(applicationContext, false, 1500) }
                }
                delay(4000)
            }
        }
        scope.launch {
            while (isActive) {
                if (AdbMenu.enabled) {
                    runCatching { AdbMenu.syncTick(applicationContext) }
                }
                delay(1200)
            }
        }
        if (AdbMenu.enabled) {
            scope.launch { runCatching { AdbSh.connect(applicationContext, false, 1500) } }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        AdbMenu.restore(applicationContext)
        if (!AdbMenu.enabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        scope.launch {
            if (!AdbSh.state.value.connected) runCatching { AdbSh.connect(applicationContext, false, 1500) }
            runCatching { AdbMenu.syncTick(applicationContext, true) }
        }
        return START_NOT_STICKY
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Create every time so an existing install picks up the new channel name.
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Goldeneyes game menu", NotificationManager.IMPORTANCE_LOW))
    }

    private fun setOverlay(show: Boolean) {
        if (show) {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(applicationContext, "Grant display over other apps permission first", Toast.LENGTH_SHORT).show()
                AdbMenu.overlayVisible.value = false
                return
            }
            if (shown) return
            val o = AdbOverlay(this) {
                AdbMenu.overlayVisible.value = false
                ui.post { setOverlay(false) }
            }
            try {
                wm.addView(o.root, o.params())
                o.startTicker()
                overlay = o
                shown = true
            } catch (e: Exception) {
                Toast.makeText(applicationContext, "Overlay failed: " + e.message, Toast.LENGTH_SHORT).show()
                AdbMenu.overlayVisible.value = false
            }
        } else {
            if (!shown) return
            shown = false
            val o = overlay
            overlay = null
            runCatching { o?.stopTicker() }
            runCatching { if (o != null) wm.removeView(o.root) }
        }
    }

    override fun onDestroy() {
        reconnectJob?.cancel()
        setOverlay(false)
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "ge_adb_menu"

        fun start(ctx: Context) {
            runCatching {
                val i = Intent(ctx.applicationContext, AdbMenuService::class.java)
                ctx.applicationContext.startForegroundService(i)
            }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.applicationContext.stopService(Intent(ctx.applicationContext, AdbMenuService::class.java)) }
        }
    }
}
