package ai.venice.goldeneyes

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File

/** Installs a built apk through the real installer, so a failure comes back with a reason. */
object Installer {

    private const val ACTION = "ai.venice.goldeneyes.INSTALLED"

    private fun readable(code: Int): String = when (code) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> "install cancelled"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "blocked by the device"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "signature clash, uninstall the old copy first"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "incompatible with this device"
        PackageInstaller.STATUS_FAILURE_INVALID -> "the apk is malformed"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "out of space"
        else -> "installer failure $code"
    }

    /** True when this app is not yet allowed to install an apk on this headset. */
    fun needsPermission(ctx: Context): Boolean = !ctx.packageManager.canRequestPackageInstalls()

    /** Opens the system screen where this app can be allowed to install apks. */
    fun openPermissionSettings(ctx: Context) {
        val pkgUri = Uri.parse("package:" + ctx.packageName)
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (t: Throwable) {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    fun install(ctx: Context, apk: File, pkg: String): String {
        if (needsPermission(ctx)) {
            openPermissionSettings(ctx)
            return "allow installs from this app in settings, then try again"
        }
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(pkg)
        val id = runCatching { installer.createSession(params) }
            .getOrElse { return "could not open a session: ${it.message}" }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                if (i == null) return
                val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    val prompt = if (Build.VERSION.SDK_INT >= 33) {
                        i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        i.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
                    }
                    if (prompt != null) {
                        prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        val started = runCatching { (c ?: ctx).startActivity(prompt) }
                        if (started.isSuccess) return
                        Log.d("install prompt failed: ${started.exceptionOrNull()?.message}")
                    } else {
                        Log.d("install prompt was missing")
                    }
                    runCatching { ctx.unregisterReceiver(this) }
                    return
                }
                val msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                if (status == PackageInstaller.STATUS_SUCCESS) {
                    Log.d("installed $pkg")
                } else {
                    Log.d("install failed: ${readable(status)}${if (msg != null) " ($msg)" else ""}")
                }
                runCatching { ctx.unregisterReceiver(this) }
            }
        }
        val filter = IntentFilter(ACTION)
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            ctx.registerReceiver(receiver, filter)
        }

        runCatching {
            installer.openSession(id).use { session ->
                val out = session.openWrite("ge.apk", 0, apk.length())
                try {
                    apk.inputStream().use { input -> input.copyTo(out) }
                    session.fsync(out)
                } finally {
                    out.close()
                }
                val intent = Intent(ACTION).setPackage(ctx.packageName)
                session.commit(
                    PendingIntent.getBroadcast(
                        ctx, id, intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                    ).intentSender
                )
            }
        }.onFailure {
            runCatching { installer.abandonSession(id) }
            runCatching { ctx.unregisterReceiver(receiver) }
            return "could not write the apk: ${it.message}"
        }
        return "installer started"
    }
}
