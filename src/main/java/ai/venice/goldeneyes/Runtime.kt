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
    private const val SCRIPT = "$DIR/.s.js"
    private const val LOG = "$DIR/.fi.log"

    private suspend fun sh(cmd: String): String = Wireless.exec(cmd).trim()

    private suspend fun executable(path: String): Boolean =
        sh("test -x $path && echo y || echo n") == "y"

    suspend fun installed(): Pair<Boolean, Boolean> = withContext(Dispatchers.IO) {
        executable(SERVER) to executable(INJECT)
    }

    suspend fun pushAsset(ctx: Context, asset: String, dest: String): String =
        withContext(Dispatchers.IO) {
            val tmp = File(ctx.cacheDir, "rt.bin")
            try {
                ctx.assets.open(asset).use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                val r = Wireless.pushFile(tmp, dest)
                if (r.startsWith("pushed")) sh("chmod 755 $dest")
                "$asset $r"
            } catch (t: Throwable) {
                "$asset missing from the build: ${t.message}"
            } finally {
                tmp.delete()
            }
        }

    suspend fun serverPid(): String = sh("pidof .fs 2>/dev/null || echo")

    suspend fun start(port: Int): String {
        sh("$SERVER -l 127.0.0.1:$port > /dev/null 2>&1 &")
        delay(1500)
        val p = serverPid()
        return if (p.isBlank()) "server did not start" else "server pid $p on $port"
    }

    suspend fun stop(): String = sh("kill \$(pidof .fs 2>/dev/null) 2>/dev/null; echo stopped")

    suspend fun pidOf(pkg: String): String = sh("pidof $pkg 2>/dev/null || echo")

    suspend fun launch(pkg: String): String =
        sh("monkey -p $pkg -c android.intent.category.LAUNCHER 1 2>&1")

    suspend fun attach(pid: String, script: String, port: Int): String {
        if (!executable(INJECT)) return "the injector is not on the device, tap arm first"
        if (serverPid().isBlank()) return "the server is not running, tap arm first"
        detach()
        val pushed = Wireless.pushText(SCRIPT, script)
        if (!pushed.startsWith("pushed")) return pushed
        sh("rm -f $LOG")
        sh("$INJECT -H 127.0.0.1:$port -p $pid -s $SCRIPT > $LOG 2>&1 &")
        delay(1800)
        val out = sh("cat $LOG 2>/dev/null")
        val alive = sh("pidof .fi 2>/dev/null || echo")
        return if (alive.isBlank()) "injector exited: ${out.ifBlank { "no output" }}"
        else "attached to pid $pid, injector $alive"
    }

    suspend fun detach(): String = sh("kill \$(pidof .fi 2>/dev/null) 2>/dev/null; echo")
}
