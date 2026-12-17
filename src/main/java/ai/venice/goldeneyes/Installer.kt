package ai.venice.goldeneyes

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Installs a built apk through the real installer, so a failure comes back with a reason.
 *
 * The patched copy is signed with a different key than the store copy, so the
 * old copy cannot be updated in place. [install] deletes the old copy first,
 * waits until the package manager no longer sees it, and only then commits
 * the patched copy. With root (root manager or temp root) the delete is a
 * silent `pm uninstall`. Without root the system asks the user to confirm.
 */
object Installer {

    /** Returned by [install] when the patched copy is on the device. */
    const val OK = "installed"

    private const val ACTION = "ai.venice.goldeneyes.INSTALLED"
    private const val ACTION_UNINSTALL = "ai.venice.goldeneyes.UNINSTALLED"
    private const val PROMPT_TIMEOUT_MS = 180_000L
    private const val GONE_TIMEOUT_MS = 20_000L
    private const val APPEAR_TIMEOUT_MS = 15_000L
    private const val UNINSTALL_REQUEST = 0x554e

    private fun readable(code: Int, deleting: Boolean = false): String = when (code) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> if (deleting) "delete cancelled" else "install cancelled"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "blocked by the device"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "signature clash"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "incompatible with this device"
        PackageInstaller.STATUS_FAILURE_INVALID -> "the apk is malformed"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "out of space"
        PackageInstaller.STATUS_FAILURE_TIMEOUT -> "the installer timed out"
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

    /** True, false, or null when the package manager could not answer right now. */
    private fun installedState(ctx: Context, pkg: String): Boolean? = try {
        ctx.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    } catch (t: Throwable) {
        Log.d("package state read failed: ${t.message ?: t.javaClass.simpleName}")
        null
    }

    /** True when the package manager sees the package installed for this user. */
    fun isInstalled(ctx: Context, pkg: String): Boolean = installedState(ctx, pkg) == true

    /**
     * Deletes the old copy of [pkg], waits until it is gone, and installs [apk].
     * [onNote] reports each step for the build screen.
     */
    suspend fun install(
        ctx: Context,
        apk: File,
        pkg: String,
        onNote: suspend (String) -> Unit = {}
    ): String {
        if (!Wireless.validPackageName(pkg)) return "invalid package name"
        if (pkg == ctx.packageName) return "refusing to replace this app"
        if (needsPermission(ctx)) {
            openPermissionSettings(ctx)
            return "allow installs from this app in settings, then try again"
        }
        if (!apk.isFile || !apk.canRead()) return "the patched apk is missing"
        return withContext(Dispatchers.IO) {
            if (installedState(ctx, pkg) == true) {
                onNote("deleting the old copy")
                val why = removeOld(ctx, pkg, onNote)
                if (why != null) return@withContext why
                onNote("waiting until the old copy is gone")
                if (!waitGone(ctx, pkg, GONE_TIMEOUT_MS)) {
                    return@withContext "the old copy is still there after delete, the new copy was not installed"
                }
                Log.d("the old copy of $pkg is gone")
            } else {
                onNote("no old copy, installing the patched one")
            }
            onNote("installing the patched copy")
            val res = installSession(ctx, apk, pkg)
            if (res == OK) {
                waitPresent(ctx, pkg, APPEAR_TIMEOUT_MS)
                Log.d("installed $pkg")
            } else {
                Log.d("install failed: $res")
            }
            res
        }
    }

    /** Deletes the old package with root when possible, else through the system installer. */
    private suspend fun removeOld(
        ctx: Context,
        pkg: String,
        onNote: suspend (String) -> Unit
    ): String? {
        if (Root.ready()) {
            val cmd = "pm uninstall " + Wireless.shellQuote(pkg)
            // Root.exec goes through temp root when it is active.
            val r = Root.exec(cmd, 90_000)
            val text = r.out.trim()
            Log.d("root uninstall $pkg: ${r.code} ${text.take(200)}")
            // The output text varies by ROM; the package list is the truth.
            if (installedState(ctx, pkg) == false || text.contains("Success")) return null
            // If the root shell could not run pm at all, try the system installer.
            val noPm = r.code == 127 || text.contains("not found", ignoreCase = true) ||
                text.contains("Unknown command", ignoreCase = true)
            if (!noPm) {
                val reason = text.lines().lastOrNull { it.isNotBlank() }?.trim()?.take(180)
                return "could not delete the old copy" + if (reason.isNullOrBlank()) "" else ": $reason"
            }
        }
        return uninstallViaInstaller(ctx, pkg, onNote)
    }

    /** Non-root delete: asks the system to uninstall, with its user confirmation. */
    private suspend fun uninstallViaInstaller(
        ctx: Context,
        pkg: String,
        onNote: suspend (String) -> Unit
    ): String? {
        val done = CompletableDeferred<Pair<Int, String?>>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                if (i == null) return
                val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                val msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    launchPrompt(c ?: ctx, i) {
                        done.complete(PackageInstaller.STATUS_FAILURE_ABORTED to "could not show the delete prompt")
                    }
                    return
                }
                done.complete(status to msg)
            }
        }
        if (!listen(ctx, receiver, ACTION_UNINSTALL)) return "could not listen for the delete result"
        try {
            val installer = ctx.packageManager.packageInstaller
            val intent = Intent(ACTION_UNINSTALL).setPackage(ctx.packageName)
            val pending = PendingIntent.getBroadcast(
                ctx, UNINSTALL_REQUEST, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            try {
                installer.uninstall(pkg, pending.intentSender)
            } catch (t: Throwable) {
                return "could not delete the old copy: ${t.message ?: t.javaClass.simpleName}"
            }
            onNote("confirm the delete on screen")
            // Wait for the real answer. A time limit here could report failure
            // while the system dialog is still open and a late tap deletes the game.
            val (status, msg) = done.await()
            if (status == PackageInstaller.STATUS_SUCCESS) return null
            val bad = readable(status, deleting = true)
            return "could not delete the old copy: $bad" + if (msg != null) " ($msg)" else ""
        } finally {
            runCatching { ctx.unregisterReceiver(receiver) }
        }
    }

    private suspend fun waitGone(ctx: Context, pkg: String, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            // Only a clear "not found" counts as gone; a read error keeps waiting.
            if (installedState(ctx, pkg) == false) return true
            if (System.currentTimeMillis() >= end) return false
            delay(150)
        }
    }

    private suspend fun waitPresent(ctx: Context, pkg: String, timeoutMs: Long) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (installedState(ctx, pkg) == true) return
            delay(150)
        }
    }

    /** Writes the apk into a real installer session and waits for the result. */
    private suspend fun installSession(ctx: Context, apk: File, pkg: String): String {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(pkg)
        params.setSize(apk.length())
        val id = runCatching { installer.createSession(params) }
            .getOrElse { return "could not open a session: ${it.message}" }

        val done = CompletableDeferred<Pair<Int, String?>>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                if (i == null) return
                val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                val msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    launchPrompt(c ?: ctx, i) {
                        done.complete(PackageInstaller.STATUS_FAILURE_ABORTED to "could not show the install prompt")
                    }
                    return
                }
                done.complete(status to msg)
            }
        }
        if (!listen(ctx, receiver, ACTION)) {
            runCatching { installer.abandonSession(id) }
            return "could not listen for the install result"
        }
        try {
            val written = runCatching {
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
            }
            if (written.isFailure) {
                runCatching { installer.abandonSession(id) }
                return "could not write the apk: ${written.exceptionOrNull()?.message}"
            }
            val res = withTimeoutOrNull(PROMPT_TIMEOUT_MS) { done.await() }
            if (res == null) {
                if (installedState(ctx, pkg) == true) return OK
                runCatching { installer.abandonSession(id) }
                return "the install timed out"
            }
            val (status, msg) = res
            if (status == PackageInstaller.STATUS_SUCCESS) return OK
            return "install failed: ${readable(status)}" + if (msg != null) " ($msg)" else ""
        } finally {
            runCatching { ctx.unregisterReceiver(receiver) }
        }
    }

    private fun listen(ctx: Context, receiver: BroadcastReceiver, action: String): Boolean {
        val filter = IntentFilter(action)
        return runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ctx.registerReceiver(receiver, filter)
            }
        }.isSuccess
    }

    private fun launchPrompt(ctx: Context, intent: Intent, onFail: () -> Unit) {
        val prompt = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
        }
        if (prompt == null) {
            Log.d("installer prompt was missing")
            onFail()
            return
        }
        prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val started = runCatching { ctx.startActivity(prompt) }
        if (started.isFailure) {
            Log.d("installer prompt failed: ${started.exceptionOrNull()?.message}")
            onFail()
        }
    }
}
