package ai.venice.goldeneyes

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import java.io.File

/** Installs a built apk through the real installer so failures come back with a reason. */
object Installer {

    private fun readable(code: Int): String = when (code) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> "install cancelled"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "blocked by the device"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "signature clash, uninstall the old copy first"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "incompatible with this device"
        PackageInstaller.STATUS_FAILURE_INVALID -> "the apk is malformed"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "out of space"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "incompatible"
        else -> "installer failure $code"
    }

    fun install(ctx: Context, apk: File): String {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        val id = runCatching { installer.createSession(params) }.getOrElse { return "could not open a session: ${it.message}" }
        runCatching {
            installer.openSession(id).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("ge.apk", 0, apk.length()).use { out -> input.copyTo(out) }
                }
                session.fsync(session.openWrite("ge.apk", 0, apk.length()).also { it.close() }.let { session.openWrite("ge.apk", 0, apk.length()).also { it.close() }; "ge.apk" })
                val intent = Intent(ctx, MainActivity::class.java)
                session.commit(PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_MUTABLE).intentSender)
            }
        }.onFailure {
            runCatching { installer.abandonSession(id) }
            return "could not write the apk: ${it.message}"
        }
        return "installer opened"
    }
}
