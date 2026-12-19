package ai.venice.goldeneyes

import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Client for the local root shell of the Kugel exploit (Meta Quest 2).
 *
 * Kugel keeps a root shell server on 127.0.0.1:4444 until the headset
 * restarts. The protocol has no framing and no exit code: each connection
 * runs one-line shell commands and streams their standard output. This client
 * adds an echo marker so it can tell when a command is finished and read the
 * exit code.
 */
object Kugel {
    private const val HOST = "127.0.0.1"
    const val PORT = 4444
    private const val MAX_LINE = 1900

    /** Runs one command through the Kugel root shell and returns its output and exit code. */
    fun exec(cmd: String, timeoutMs: Long = 10_000): Root.Res {
        if (cmd.isBlank() || cmd.contains('\n')) return Root.Res(127, "invalid root shell command")
        val marker = "__GE_KUGEL_${System.nanoTime()}__"
        val line = "( $cmd ) 2>&1; echo \"$marker=\$?\""
        if (line.length > MAX_LINE) return Root.Res(127, "root shell command is too long")
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(HOST, PORT), 1500)
                s.soTimeout = timeoutMs.coerceIn(1000L, 120_000L).toInt()
                s.getOutputStream().apply {
                    write((line + "\n").toByteArray(Charsets.UTF_8))
                    flush()
                }
                val input = s.getInputStream()
                val buf = StringBuilder()
                val chunk = ByteArray(4096)
                while (true) {
                    val n = try {
                        input.read(chunk)
                    } catch (e: SocketTimeoutException) {
                        return Root.Res(124, "the root shell command timed out")
                    }
                    if (n < 0) break
                    buf.append(String(chunk, 0, n, Charsets.UTF_8))
                    val at = buf.indexOf("$marker=")
                    if (at >= 0) {
                        val end = buf.indexOf('\n', at)
                        if (end >= 0) {
                            val code = buf.substring(at + marker.length + 1, end).trim().toIntOrNull()
                                ?: return Root.Res(127, "the root shell gave an unreadable answer")
                            return Root.Res(code, buf.substring(0, at).trimEnd('\n', '\r'))
                        }
                    }
                    if (buf.length > 2_000_000) return Root.Res(127, "the root shell answer is too long")
                }
                Root.Res(127, "the root shell closed the connection")
            }
        } catch (e: Exception) {
            Root.Res(127, "the root shell is not reachable")
        }
    }

    /** True when the Kugel root shell answers as uid 0 right now. */
    fun rootAlive(timeoutMs: Long = 3000): Boolean {
        val r = exec("id", timeoutMs)
        return r.code == 0 && r.out.contains("uid=0")
    }
}
