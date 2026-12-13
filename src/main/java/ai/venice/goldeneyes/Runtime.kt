package ai.venice.goldeneyes

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Drives the injector on the device so a stock, unmodified game can be attached to while it runs.
 * Everything lands in /data/local/tmp under dot names, so a file scan sees nothing familiar.
 */
object Runtime {
    private const val DIR = "/data/local/tmp"
    const val SERVER = "$DIR/.fs"
    const val INJECT = "$DIR/.fi"
    const val DEFAULT_PORT = 27042
    private const val SCRIPT = "$DIR/.s.js"
    private const val LOG = "$DIR/.fi.log"

    /** The port the helper was actually started on. Attaching has to match it. */
    @Volatile
    var port: Int = DEFAULT_PORT
        private set

    private suspend fun sh(cmd: String): String = Wireless.exec(cmd).trim()

    private suspend fun executable(path: String): Boolean =
        sh("test -x '$path' && echo y || echo n") == "y"

    suspend fun installed(): Pair<Boolean, Boolean> = withContext(Dispatchers.IO) {
        executable(SERVER) to executable(INJECT)
    }

    suspend fun pushAsset(ctx: Context, asset: String, dest: String): String =
        withContext(Dispatchers.IO) {
            val tmp = File.createTempFile("rt", ".bin", ctx.cacheDir)
            try {
                ctx.assets.open(asset).use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                val r = Wireless.pushFile(tmp, dest)
                if (r.startsWith("pushed")) sh("chmod 755 '$dest'")
                "$asset $r"
            } catch (t: Throwable) {
                "$asset missing from the build: ${t.message}"
            } finally {
                tmp.delete()
            }
        }

    suspend fun serverPid(): String = sh("pidof .fs 2>/dev/null || echo")

    suspend fun start(p: Int): String {
        port = p
        sh("setsid '$SERVER' -l 127.0.0.1:$p > /dev/null 2>&1 &")
        delay(1200)
        var pid = serverPid()
        var n = 0
        while (pid.isBlank() && n < 10) {
            delay(400)
            pid = serverPid()
            n++
        }
        return if (pid.isBlank()) "server did not start" else "server pid $pid on $p"
    }

    suspend fun stop(): String = sh("kill \$(pidof .fs 2>/dev/null) 2>/dev/null; echo stopped")

    suspend fun pidOf(pkg: String): String = sh("pidof $pkg 2>/dev/null || echo")

    suspend fun launch(pkg: String): String =
        sh("monkey -p $pkg -c android.intent.category.LAUNCHER 1 2>&1")

    suspend fun attach(pid: String, script: String, p: Int = port): String {
        if (!Wireless.live()) return "not connected"
        if (!executable(INJECT)) return "the injector is not on the device, tap arm first"
        if (serverPid().isBlank()) return "the server is not running, tap arm first"
        detach()
        val pushed = Wireless.pushText(SCRIPT, script)
        if (!pushed.startsWith("pushed")) return pushed
        sh("rm -f '$LOG'")
        sh("setsid '$INJECT' -H 127.0.0.1:$p -p $pid -s '$SCRIPT' > '$LOG' 2>&1 &")
        var alive = ""
        var n = 0
        while (alive.isBlank() && n < 30) {
            delay(400)
            alive = sh("pidof .fi 2>/dev/null || echo")
            n++
        }
        if (alive.isBlank()) {
            val out = sh("cat '$LOG' 2>/dev/null")
            return "injector exited after ${n * 400}ms: ${out.ifBlank { "no output" }}"
        }
        val out = sh("cat '$LOG' 2>/dev/null")
        return if (out.isBlank()) "attached to pid $pid, injector $alive"
        else "attached to pid $pid, injector $alive: ${out.take(200)}"
    }

    suspend fun detach(): String = sh("kill \$(pidof .fi 2>/dev/null) 2>/dev/null; echo")
}
