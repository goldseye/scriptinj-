package ai.venice.goldeneyes

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Shell backend for the Goldeneyes ADB menu. It uses the app's own root
 * shell or its own wireless debugging link, so no external ADB helper app
 * (and no Ocular Migraine style permission keeper) is needed.
 *
 * Root and wireless links get a persistent shell: commands are written to
 * stdin and a dedicated reader streams `getevent` output. When only a one
 * shot root command is possible, commands still run but keybinds are off.
 */
object AdbSh {
    enum class Mode { NONE, SU, WIRELESS, SLOW }
    data class St(val connected: Boolean, val mode: Mode, val note: String)

    val state = MutableStateFlow(St(false, Mode.NONE, "offline"))

    /** Called on every state change (connect, link lost, disconnect). */
    @Volatile var listener: ((St) -> Unit)? = null

    private val gate = Mutex()
    @Volatile private var conn: Channel? = null
    @Volatile private var mode = Mode.NONE
    @Volatile private var appCtx: Context? = null

    private val slow = Executors.newSingleThreadExecutor { r -> Thread(r, "ge-adb-slow").apply { isDaemon = true } }
    private val slowPending = AtomicReference<String?>(null)

    @Volatile private var readerGen = 0
    @Volatile private var readerProc: Process? = null
    @Volatile private var readerRaw: AdbLink.RawShell? = null

    private class Channel(
        private val writeBytes: (ByteArray) -> Unit,
        private val onError: () -> Unit,
        private val release: () -> Unit
    ) {
        private val queue = ArrayBlockingQueue<String>(256)
        private val moveSlot = AtomicReference<String?>(null)
        @Volatile private var running = true
        private val thread = Thread({
            while (running) {
                try {
                    val cmd: String? = if (!queue.isEmpty()) {
                        val sb = StringBuilder()
                        var n = 0
                        while (n < 8) {
                            val c = queue.poll() ?: break
                            if (sb.isNotEmpty()) sb.append('\n')
                            sb.append(c)
                            n++
                        }
                        sb.toString()
                    } else {
                        moveSlot.getAndSet(null)
                    }
                    if (cmd == null) {
                        try { Thread.sleep(10) } catch (e: InterruptedException) { break }
                    } else {
                        writeBytes((cmd + "\n").toByteArray(Charsets.UTF_8))
                    }
                } catch (e: InterruptedException) {
                    break
                } catch (t: Throwable) {
                    if (running) { running = false; runCatching { onError() } }
                    break
                }
            }
        }, "ge-adb-cmd").apply { isDaemon = true }

        init { thread.start() }

        fun send(cmd: String) {
            if (!running) return
            if (!queue.offer(cmd)) {
                queue.poll()
                queue.offer(cmd)
            }
        }

        fun move(cmd: String) {
            if (running) moveSlot.set(cmd)
        }

        fun close() {
            running = false
            moveSlot.set(null)
            queue.clear()
            thread.interrupt()
            runCatching { release() }
        }
    }

    private fun setState(s: St) {
        state.value = s
        runCatching { listener?.invoke(s) }
    }

    private fun lost() {
        if (mode == Mode.NONE) return
        val c = conn
        mode = Mode.NONE
        conn = null
        stopEventReader()
        c?.close()
        setState(St(false, Mode.NONE, "link lost, retrying"))
    }

    /** Connects over root su or the wireless debugging link. Call from a background thread. */
    suspend fun connect(ctx: Context, ask: Boolean = false): Boolean = gate.withLock {
        withContext(Dispatchers.IO) {
            appCtx = ctx.applicationContext
            if (mode != Mode.NONE && state.value.connected) return@withContext true

            val rootOk = runCatching { Root.probe(ask) }.getOrDefault(false)

            // 1. A real root shell: persistent sh over su.
            if (rootOk && Root.suReady()) {
                val p = Root.stream("sh")
                if (p != null) {
                    try { Thread.sleep(140) } catch (e: InterruptedException) {}
                    if (p.isAlive) {
                        Thread({
                            runCatching {
                                val r = BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8))
                                while (r.readLine() != null) { }
                            }
                        }, "ge-adb-su-drain").apply { isDaemon = true }.start()
                        conn = Channel(
                            { bytes -> p.outputStream.write(bytes); p.outputStream.flush() },
                            { lost() },
                            { runCatching { p.destroy() } }
                        )
                        mode = Mode.SU
                        setState(St(true, Mode.SU, "root shell"))
                        return@withContext true
                    } else {
                        runCatching { p.destroy() }
                    }
                }
            }

            // 2. Wireless debugging: interactive shell over the paired link.
            if (Wireless.live()) {
                val raw = Wireless.rawShell("")
                if (raw != null) {
                    conn = Channel(
                        { bytes -> raw.write(bytes) },
                        { lost() },
                        { runCatching { raw.close() } }
                    )
                    mode = Mode.WIRELESS
                    setState(St(true, Mode.WIRELESS, "wireless debugging shell"))
                    return@withContext true
                }
            }

            // 3. One shot root (temp root, or su without a persistent sh).
            if (rootOk || Root.suReady()) {
                mode = Mode.SLOW
                setState(St(true, Mode.SLOW, "one shot root: props work, keybinds need root or wireless debugging"))
                return@withContext true
            }

            mode = Mode.NONE
            setState(St(false, Mode.NONE, "no shell: turn on root or pair wireless debugging"))
            false
        }
    }

    fun disconnect() {
        synchronized(this) { readerGen++ }
        closeReaderHandles()
        val c = conn
        conn = null
        mode = Mode.NONE
        c?.close()
        setState(St(false, Mode.NONE, "off"))
    }

    /**
     * Stops the persistent shell, but runs one last cleanup command first
     * through a blocking one shot path. The writer is closed before the
     * cleanup runs, so no queued movement command can undo the reset (for
     * example leaving debug.oculus.headlock at 1).
     */
    fun shutdown(cmd: String) {
        runBlocking {
            gate.withLock {
                withContext(Dispatchers.IO) {
                    val m = mode
                    val c = conn
                    mode = Mode.NONE
                    conn = null
                    stopEventReader()
                    c?.close()
                    if (cmd.isNotBlank() && m != Mode.NONE) {
                        val t = Thread({
                            if (m == Mode.SU || m == Mode.SLOW) {
                                runCatching { runBlocking { Root.exec(cmd) } }
                            } else if (m == Mode.WIRELESS) {
                                val r = runCatching { runBlocking { Wireless.exec(cmd) } }
                                if (r.isFailure) runCatching { runBlocking { Root.exec(cmd) } }
                            }
                        }, "ge-adb-clean").apply { isDaemon = true }
                        t.start()
                        runCatching { t.join(1800) }
                    }
                    setState(St(false, Mode.NONE, "off"))
                }
            }
        }
    }

    /** Sends a command that must not be dropped. */
    fun exec(cmd: String) {
        if (cmd.isBlank()) return
        when (mode) {
            Mode.SU, Mode.WIRELESS -> conn?.send(cmd)
            Mode.SLOW -> slowExec(cmd)
            Mode.NONE -> {}
        }
    }

    /** Sends a per-frame update command; only the newest one is kept. */
    fun move(cmd: String) {
        if (cmd.isBlank()) return
        when (mode) {
            Mode.SU, Mode.WIRELESS -> conn?.move(cmd)
            Mode.SLOW -> slowExec(cmd, dropIfBusy = true)
            Mode.NONE -> {}
        }
    }

    private fun slowExec(cmd: String, dropIfBusy: Boolean = false) {
        if (dropIfBusy && slowPending.get() != null) return
        slowPending.set(cmd)
        slow.execute {
            val c = slowPending.getAndSet(null) ?: return@execute
            runCatching { runBlocking { Root.exec(c) } }
        }
    }

    /**
     * Starts streaming a long running command (for example `getevent -lt`).
     * The previous reader is stopped first.
     */
    fun startEventReader(cmd: String, onLine: (String) -> Unit) {
        synchronized(this) {
            readerGen++
            closeReaderHandles()
            val gen = readerGen
            val m = mode
            if (m != Mode.SU && m != Mode.WIRELESS) return
            Thread({
                try {
                    if (m == Mode.SU) {
                        val p = Root.stream(cmd) ?: return@Thread
                        readerProc = p
                        if (gen != readerGen) { runCatching { p.destroy() }; return@Thread }
                        val r = BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8))
                        while (true) {
                            val line = r.readLine() ?: break
                            if (gen != readerGen) break
                            runCatching { onLine(line) }
                        }
                        runCatching { p.destroy() }
                    } else {
                        val raw = Wireless.rawShell(cmd) ?: return@Thread
                        readerRaw = raw
                        if (gen != readerGen) { runCatching { raw.close() }; return@Thread }
                        val buf = ByteArray(4096)
                        val sb = StringBuilder()
                        while (true) {
                            val n = raw.read(buf, 0, buf.size)
                            if (n <= 0) break
                            if (gen != readerGen) break
                            sb.append(String(buf, 0, n, Charsets.UTF_8))
                            while (true) {
                                val idx = sb.indexOf("\n")
                                if (idx < 0) break
                                val line = sb.substring(0, idx).trimEnd('\r')
                                sb.delete(0, idx + 1)
                                runCatching { onLine(line) }
                            }
                            if (sb.length > 16384) sb.setLength(0)
                        }
                        runCatching { raw.close() }
                    }
                } catch (e: Throwable) {
                }
                if (gen == readerGen) lost()
            }, "ge-adb-ev").apply { isDaemon = true }.start()
        }
    }

    fun stopEventReader() {
        synchronized(this) {
            readerGen++
            closeReaderHandles()
        }
    }

    private fun closeReaderHandles() {
        val p = readerProc
        readerProc = null
        runCatching { p?.destroy() }
        val r = readerRaw
        readerRaw = null
        runCatching { r?.close() }
    }
}
