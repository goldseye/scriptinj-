package ai.venice.goldeneyes

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

private const val MAX_APPS = 60
private const val SP_SCRIPT = "/data/local/tmp/.sp.js"
private const val SP_LOG = "/data/local/tmp/.sp.log"

private val UNITY_ENTRIES = listOf(
    "lib/arm64-v8a/libil2cpp.so",
    "lib/arm64-v8a/libmonobdwgc-2.0.so",
    "lib/arm64-v8a/libunity.so"
)

/** Same scan as before, minus the private modifier so the interface can reach it. */
fun listApps(ctx: Context): List<Target> {
    val pm = ctx.packageManager
    val res = pm.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
    )
    val out = mutableListOf<Target>()
    for (ri in res) {
        if (out.size >= MAX_APPS) break
        val ai: ApplicationInfo = ri.activityInfo.applicationInfo
        if (ai.packageName == ctx.packageName) continue
        if (ai.flags and ApplicationInfo.FLAG_SYSTEM != 0) continue
        val apk = ai.sourceDir ?: continue
        if (!File(apk).canRead()) continue
        val unity = runCatching {
            ZipFile(apk).use { z -> UNITY_ENTRIES.any { z.getEntry(it) != null } }
        }.getOrDefault(false)
        if (!unity) continue
        out += Target(ai.packageName, pm.getApplicationLabel(ai).toString(), apk)
    }
    return out.sortedBy { it.label.lowercase() }
}

private fun unhex(h: String): ByteArray? = runCatching {
    h.trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}.getOrNull()

/**
 * Per package first, the old global file as the fallback. Reading only the
 * global one meant a second patched game armed the guard with the first game's
 * certificate, and the spoof then never matched.
 */
private fun body(ctx: Context, pkg: String, script: String): String {
    val cert = runCatching { certFile(ctx, pkg).readText() }.getOrNull()?.let { unhex(it) }
        ?: runCatching { File(ctx.filesDir, "origcert.hex").readText() }.getOrNull()?.let { unhex(it) }
    return if (cert != null) guardScript(pkg, cert, 0) + "\n" + script else script
}

/**
 * Pushes the helper and the injector and starts the helper. Run before any attach.
 * If the helper is already up it is reused rather than restarted on a new port,
 * because the port it listens on is remembered and attaching has to match it.
 */
suspend fun arm(ctx: Context): String = withContext(Dispatchers.IO) {
    if (!Wireless.live()) return@withContext "not connected"
    val (srv, inj) = Runtime.installed()
    if (!srv) {
        val r = Runtime.pushAsset(ctx, "frida-server", Runtime.SERVER)
        if (!r.contains("pushed")) return@withContext r
    }
    if (!inj) {
        val r = Runtime.pushAsset(ctx, "frida-inject", Runtime.INJECT)
        if (!r.contains("pushed")) return@withContext r
    }
    if (Runtime.serverPid().isNotBlank()) {
        return@withContext "helper already running on ${Runtime.port}"
    }
    Runtime.start(Runtime.port)
}

/**
 * Launches the game and attaches while it is still loading, so the guard is in
 * place before the first anti cheat sweep. Earlier than attaching to a game that
 * is already up, and it draws no overlay.
 */
suspend fun spawnAndHide(ctx: Context, t: Target, script: String): String =
    withContext(Dispatchers.IO) {
        if (!Wireless.live()) return@withContext "not connected"
        val inj = Wireless.exec("test -x '${Runtime.INJECT}' && echo y").trim() == "y"
        if (!inj) return@withContext "the helper is not on the device, arm it in settings"
        if (Wireless.exec("pidof .fs 2>/dev/null || echo").trim().isBlank()) {
            return@withContext "the helper is not running, arm it in settings"
        }

        // one agent at a time, or the old attach keeps a stale process alive
        val old = Wireless.exec("pidof .fi 2>/dev/null || echo").trim()
        if (old.isNotBlank()) {
            Wireless.exec("kill $old")
            delay(300)
        }

        val pushed = Wireless.pushText(SP_SCRIPT, body(ctx, t.pkg, script))
        if (!pushed.startsWith("pushed")) return@withContext pushed

        Wireless.exec("monkey -p ${t.pkg} -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1")
        var pid = ""
        var n = 0
        while (pid.isBlank() && n < 25) {
            delay(200)
            pid = Wireless.exec("pidof ${t.pkg}").trim()
            n++
        }
        if (pid.isBlank()) return@withContext "the game did not start"

        Wireless.exec("rm -f '$SP_LOG'")
        Wireless.exec("setsid '${Runtime.INJECT}' -H 127.0.0.1:${Runtime.port} -p $pid -s '$SP_SCRIPT' > '$SP_LOG' 2>&1 &")
        delay(1600)
        val log = Wireless.exec("cat '$SP_LOG' 2>/dev/null").trim()
        if (log.isBlank()) "attached to ${t.label} at pid $pid" else log
    }
