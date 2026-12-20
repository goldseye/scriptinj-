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
import androidx.core.content.FileProvider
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
 * waits until the package manager no longer sees it, and only then hands the
 * patched copy to the installer. With root (root manager or temp root) the
 * delete is a silent `pm uninstall`. Without root the system asks the user to
 * confirm. If this app is not allowed to install apps, the saved apk is
 * opened in the system package installer instead.
 */
object Installer {

    /** Returned by [install] when the patched copy is on the device. */
    const val OK = "installed"

    /** Returned by [install] when the system package installer was opened for the user. */
    const val HANDOFF = "opened the system installer"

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

    /** Opens the system package installer for [apk], so the user can tap install. */
    @Suppress("DEPRECATION")
    private fun openSystemInstaller(ctx: Context, apk: File): Boolean {
        val uri = runCatching {
            FileProvider.getUriForFile(ctx, ctx.packageName + ".files", apk)
        }.getOrNull() ?: return false
        val tries = listOf(Intent(Intent.ACTION_VIEW), Intent(Intent.ACTION_INSTALL_PACKAGE))
        for (intent in tries) {
            intent.setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (runCatching { ctx.startActivity(intent) }.isSuccess) return true
        }
        return false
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
        if (!Wireless.validPackageName(pkg)) return "That app name is not valid"
        if (pkg == ctx.packageName) return "refusing to replace this app"
        if (!apk.isFile || !apk.canRead()) return "the patched apk is missing"
        return withContext(Dispatchers.IO) {
            val here = installedState(ctx, pkg) == true
            // A copy on another account of the headset also blocks a re-signed
            // install. With root or the wireless shell we can remove it there.
            val linked = Root.ready() || Wireless.live()
            if (here || linked) {
                onNote(if (here) "deleting the old copy" else "checking the old copy on other accounts")
                val why = removeOld(ctx, pkg, onNote, here)
                if (why != null) return@withContext why
                if (here) {
                    onNote("waiting until the old copy is gone")
                    if (!waitGone(ctx, pkg, GONE_TIMEOUT_MS)) {
                        return@withContext "the old copy is still there after delete, the new copy was not installed"
                    }
                    Log.d("the old copy of $pkg is gone")
                }
            } else {
                onNote("no old copy, installing the patched one")
            }
            if (needsPermission(ctx)) {
                // Some headsets have no working install permission toggle.
                // Hand the apk to the system installer the user can tap.
                onNote("opening the system installer")
                if (openSystemInstaller(ctx, apk)) return@withContext HANDOFF
                openPermissionSettings(ctx)
                return@withContext "could not open the system installer. allow installs for this app in settings, or open the saved apk in Files"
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

    /** Removes [pkg] for every account on the headset, through root or the wireless shell. */
    suspend fun removeEverywhere(ctx: Context, pkg: String): String {
        val name = pkg.trim()
        if (!Wireless.validPackageName(name)) return "type the package name, like com.example.game"
        if (name == ctx.packageName) return "refusing to remove this app"
        if (!Root.ready() && !Wireless.live()) return "link wireless debugging or get root first, then try again"
        return withContext(Dispatchers.IO) {
            val holders = usersWith(name)
            if (holders != null && holders.isEmpty()) return@withContext "$name is not installed on any account"
            val c = removeAllUsers(name) {}
            Log.d("remove everywhere $name: done=${c.done} why=${c.why}")
            when {
                c.done -> "removed $name for all accounts"
                c.why != null -> "could not remove $name: ${c.why}"
                else -> "could not remove $name for all accounts"
            }
        }
    }

    /** Runs cmd through root or the wireless adb shell. Null when neither is up. */
    private suspend fun shell(cmd: String, timeoutMs: Long = 90_000): Triple<Int, String, String>? {
        if (Root.ready()) {
            val r = Root.exec(cmd, timeoutMs)
            return Triple(r.code, r.out, "")
        }
        val r = Wireless.execResult(cmd) ?: return null
        return Triple(r.code, r.out, r.err)
    }

    private fun looksLikeError(text: String): Boolean = text.lineSequence().any { raw ->
        val l = raw.trim().lowercase()
        l.startsWith("error") || l.startsWith("failure [") || l.contains("exception") ||
            l.contains("permission denial") || l.contains("unknown option") || l.startsWith("usage")
    }

    /** All user ids on the headset, or null when the list cannot be read. */
    private suspend fun userIds(): List<Int>? {
        val r = shell("pm list users", 20_000) ?: return null
        if (r.first != 0 || looksLikeError(r.third)) return null
        val ids = Regex("UserInfo\\{(\\d+):").findAll(r.second).map { it.groupValues[1].toInt() }.toList()
        return ids.ifEmpty { null }
    }

    /** The accounts that still have [pkg], or null when the list cannot be read. */
    private suspend fun usersWith(pkg: String): List<Int>? {
        val ids = userIds() ?: return null
        val q = Wireless.shellQuote(pkg)
        val out = ArrayList<Int>()
        for (id in ids) {
            val r = shell("pm list packages --user $id $q", 20_000) ?: return null
            if (r.first != 0 || looksLikeError(r.third)) return null
            val lines = r.second.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.any { looksLikeError(it) }) return null
            if (lines.any { it == "package:$pkg" }) out += id
        }
        return out
    }

    private data class Cleanup(val done: Boolean, val unknown: Boolean, val why: String?)

    /**
     * Removes [pkg] for every account on the headset. An old copy left on
     * another account blocks a re-signed install with a package conflict, even
     * after the game was uninstalled for the account in use.
     */
    private suspend fun removeAllUsers(
        pkg: String,
        onNote: suspend (String) -> Unit
    ): Cleanup {
        val holders = usersWith(pkg) ?: return Cleanup(false, true, "could not read the installed package list")
        if (holders.isEmpty()) return Cleanup(true, false, null)
        onNote("removing the old copy for all accounts")
        val q = Wireless.shellQuote(pkg)
        var last: String? = null
        for (id in holders) {
            val r = shell("pm uninstall --user $id $q") ?: return Cleanup(false, true, last)
            val text = (r.second + "\n" + r.third).trim()
            Log.d("uninstall $pkg for user $id: ${r.first} ${text.take(160)}")
            val ok = r.first == 0 && !looksLikeError(text)
            if (!ok) {
                last = text.lines().lastOrNull { it.isNotBlank() && !it.trim().equals("Success", true) }
                    ?.trim()?.take(180) ?: "pm uninstall returned ${r.first}"
            }
        }
        val left = usersWith(pkg) ?: return Cleanup(false, true, last ?: "could not check the result")
        if (left.isEmpty()) return Cleanup(true, false, null)
        return Cleanup(false, false, last ?: "the old copy is still installed on another account")
    }

    /** Deletes the old package through the shell (all accounts) or the system installer. */
    private suspend fun removeOld(
        ctx: Context,
        pkg: String,
        onNote: suspend (String) -> Unit,
        here: Boolean
    ): String? {
        if (Root.ready() || Wireless.live()) {
            val c = removeAllUsers(pkg, onNote)
            if (c.done) return null
            Log.d("remove for all accounts failed: ${c.why ?: "unknown reason"}")
            if (installedState(ctx, pkg) == true) return uninstallViaInstaller(ctx, pkg, onNote)
            if (!c.unknown) {
                return "could not remove the old copy on another account" +
                    if (c.why.isNullOrBlank()) "" else ": ${c.why}"
            }
            return null
        }
        return if (here) uninstallViaInstaller(ctx, pkg, onNote) else null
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
            // A background activity start can be dropped silently when the app is
            // not in front, so the dialog may never show. Bound the wait, and
            // tell the user what to do if the dialog is still open.
            val answer = withTimeoutOrNull(PROMPT_TIMEOUT_MS) { done.await() }
            if (answer == null) {
                return if (installedState(ctx, pkg) == true)
                    "the delete prompt did not answer; if the delete dialog is still open, tap delete, then try again"
                else "the delete prompt timed out"
            }
            val (status, msg) = answer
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
            if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) {
                return "install failed: signature clash: the old copy may still be installed on another account on this headset. " +
                    "remove the game for all accounts in settings (or pair wireless debugging with the chain link icon, or use root), then try again"
            }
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
