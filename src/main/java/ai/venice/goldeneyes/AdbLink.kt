package ai.venice.goldeneyes

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.interfaces.RSAPrivateKey
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlin.concurrent.withLock

/** Result of one shell command: standard output, standard error and exit code. */
internal class ShellOut(val output: String, val errorOutput: String, val exitCode: Int)

/**
 * Minimal ADB client for an Android wireless debugging connect port.
 *
 * That port is not plain ADB. It starts with a plaintext CNXN, the headset
 * answers STLS, both sides switch to TLS 1.3 with the paired adb key as the
 * client certificate, and CNXN happens again inside the tunnel. dadb 1.2.10
 * has no STLS or TLS support, so it fails on every connect port. This class
 * speaks that transport and carries shell commands and file pushes over it.
 *
 * Wire format: 24 byte header, little endian: command, arg0, arg1, payload
 * length, checksum, magic (command xor 0xffffffff). Version 0x01000001 turns
 * checksums off.
 */
internal class AdbLink private constructor(
    private val sock: Socket,
    private val maxData: Int
) : Closeable {

    private class Frame(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    /** One ADB stream. The reader thread fills it; the caller thread reads it. */
    internal inner class Stream(val localId: Int) {
        @Volatile var remoteId = 0
        private val opened = CountDownLatch(1)
        private val lock = ReentrantLock()
        private val ready = lock.newCondition()
        private val chunks = ArrayDeque<ByteArray>()
        private var closed = false
        private var error: IOException? = null
        private val canWrite = Semaphore(0)

        /** OKAY from the headset: answers OPEN first, then acks each WRTE. */
        fun onOkay(remote: Int) {
            if (remoteId == 0) {
                remoteId = remote
                opened.countDown()
            }
            canWrite.release()
        }

        fun onData(data: ByteArray) {
            if (data.isEmpty()) return
            lock.withLock {
                chunks.addLast(data)
                ready.signalAll()
            }
        }

        /** Marks the stream finished, locally or because the headset closed it. */
        fun end(e: IOException?) {
            lock.withLock {
                if (!closed) {
                    closed = true
                    error = e
                    ready.signalAll()
                }
            }
            opened.countDown()
            canWrite.release()
        }

        val isClosed: Boolean get() = lock.withLock { closed }

        fun awaitOpen(ms: Long): Boolean = opened.await(ms, TimeUnit.MILLISECONDS)

        /** Silence allowed on this stream before a read fails. 0 waits forever. */
        @Volatile var readTimeoutMs: Long = 60_000

        fun read(buf: ByteArray, off: Int, len: Int): Int {
            lock.withLock {
                if (readTimeoutMs <= 0) {
                    while (chunks.isEmpty()) {
                        if (closed) {
                            error?.let { throw it }
                            return -1
                        }
                        ready.await()
                    }
                } else {
                    var left = readTimeoutMs * 1_000_000L
                    while (chunks.isEmpty()) {
                        if (closed) {
                            error?.let { throw it }
                            return -1
                        }
                        if (left <= 0) throw IOException("adb stream timed out")
                        left = ready.awaitNanos(left)
                    }
                }
                val head = chunks.first()
                val take = minOf(len, head.size)
                System.arraycopy(head, 0, buf, off, take)
                chunks.removeFirst()
                if (take < head.size) chunks.addFirst(head.copyOfRange(take, head.size))
                return take
            }
        }

        fun readExact(len: Int): ByteArray {
            val out = ByteArray(len)
            var off = 0
            while (off < len) {
                val n = read(out, off, len - off)
                if (n < 0) throw EOFException("adb stream closed early")
                off += n
            }
            return out
        }

        /** Writes bytes as WRTE frames, one in flight at a time. */
        fun write(data: ByteArray) {
            var off = 0
            while (off < data.size) {
                val ok = try {
                    canWrite.tryAcquire(20, TimeUnit.SECONDS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("interrupted while writing to adb")
                }
                if (!ok) throw IOException("adb stream stalled")
                failure?.let { throw it }
                if (isClosed) throw IOException("adb stream closed")
                val n = minOf(maxData, data.size - off)
                writeFrame(CMD_WRTE, localId, remoteId, data.copyOfRange(off, off + n))
                off += n
            }
        }

        fun readSync(): Pair<String, Int> {
            val h = readExact(8)
            return String(h, 0, 4, Charsets.US_ASCII) to le32(h, 4)
        }
    }

    private val input = DataInputStream(BufferedInputStream(sock.getInputStream(), 64 * 1024))
    private val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 64 * 1024))
    private val writeLock = Any()
    private val nextId = AtomicInteger(1)
    private val streams = ConcurrentHashMap<Int, Stream>()
    private val closed = AtomicBoolean(false)

    @Volatile private var failure: IOException? = null

    private fun startReader() {
        val t = Thread({ readLoop() }, "ge-adb-reader")
        t.isDaemon = true
        t.start()
    }

    private fun readLoop() {
        try {
            while (true) {
                val f = readFrame(input, MAX_PAYLOAD)
                when (f.cmd) {
                    CMD_OKAY -> {
                        // arg0 is the headset's id, arg1 is ours.
                        streams[f.arg1]?.onOkay(f.arg0)
                    }
                    CMD_WRTE -> {
                        val s = streams[f.arg1]
                        if (s == null) {
                            runCatching { writeFrame(CMD_CLSE, 0, f.arg0, EMPTY) }
                            continue
                        }
                        s.onData(f.data)
                        // Ack at once so the headset may send the next WRTE.
                        runCatching { writeFrame(CMD_OKAY, s.localId, f.arg0, EMPTY) }
                    }
                    CMD_CLSE -> {
                        streams.remove(f.arg1)?.end(null)
                    }
                    else -> throw IOException("unexpected adb frame 0x${Integer.toHexString(f.cmd)}")
                }
            }
        } catch (t: Throwable) {
            fail(IOException("adb link lost: ${t.message ?: t.javaClass.simpleName}"))
        }
    }

    private fun fail(err: IOException) {
        if (!closed.compareAndSet(false, true)) return
        failure = err
        runCatching { sock.close() }
        for (s in streams.values) s.end(err)
        streams.clear()
    }

    override fun close() {
        fail(IOException("connection closed"))
    }

    private fun writeFrame(cmd: Int, arg0: Int, arg1: Int, data: ByteArray) {
        synchronized(writeLock) {
            if (closed.get()) throw IOException("adb connection closed")
            try {
                writeRaw(output, cmd, arg0, arg1, data)
            } catch (e: IOException) {
                fail(e)
                throw e
            }
        }
    }

    private fun open(service: String, timeoutMs: Long = 10_000): Stream {
        failure?.let { throw it }
        val id = nextId.getAndIncrement()
        if (id <= 0) throw IOException("adb stream id overflow")
        val s = Stream(id)
        streams[id] = s
        try {
            writeFrame(CMD_OPEN, id, 0, (service + "\u0000").toByteArray(Charsets.UTF_8))
            if (!s.awaitOpen(timeoutMs)) {
                closeStream(s)
                throw IOException("adb service did not answer")
            }
            if (s.remoteId == 0) {
                streams.remove(id, s)
                throw IOException("adb refused the service")
            }
            return s
        } catch (e: IOException) {
            streams.remove(id, s)
            s.end(e)
            throw e
        }
    }

    private fun closeStream(s: Stream) {
        streams.remove(s.localId, s)
        s.end(null)
        val remote = s.remoteId
        if (remote != 0 && failure == null) {
            runCatching { writeFrame(CMD_CLSE, s.localId, remote, EMPTY) }
        }
    }

    /** Runs a command with shell v2 (raw mode) and waits for its exit code. */
    fun shell(cmd: String, timeoutMs: Long = 60_000): ShellOut {
        val s = open("shell,v2,raw:$cmd")
        s.readTimeoutMs = timeoutMs
        try {
            val stdout = ByteArrayOutputStream()
            val stderr = ByteArrayOutputStream()
            var code = -1
            while (code < 0) {
                val head = s.readExact(5)
                val id = head[0].toInt() and 0xff
                val len = le32(head, 1)
                if (len < 0 || len > 16 * 1024 * 1024) throw IOException("bad shell packet length $len")
                val body = if (len == 0) EMPTY else s.readExact(len)
                when (id) {
                    1 -> stdout.write(body)
                    2 -> stderr.write(body)
                    3 -> if (body.isNotEmpty()) code = body[0].toInt() and 0xff
                }
            }
            return ShellOut(
                stdout.toString("UTF-8"),
                stderr.toString("UTF-8"),
                code
            )
        } finally {
            closeStream(s)
        }
    }

    /** A raw, unframed shell stream: write goes to stdin, read comes from stdout. */
    inner class RawShell internal constructor(private val s: Stream) : Closeable {
        fun write(data: ByteArray) { s.write(data) }
        fun read(buf: ByteArray, off: Int, len: Int): Int = s.read(buf, off, len)
        override fun close() { closeStream(s) }
    }

    /**
     * Opens a raw shell. An empty [cmd] starts an interactive shell; a command
     * runs it and streams its output without the shell v2 packet wrapper.
     */
    fun rawShell(cmd: String = ""): RawShell {
        val s = open("shell:$cmd")
        s.readTimeoutMs = 0
        return RawShell(s)
    }

    /**
     * Pushes [local] to [remote] through the sync service, like `adb push`.
     * Throws IOException when the headset refuses the file.
     */
    fun push(local: File, remote: String) {
        val s = open("sync:")
        try {
            // Android 11+ adbd expects "path,mode" in the SEND request.
            // 420 is 0644 in decimal; adbd copies the bits to group and other.
            val spec = (remote + ",420").toByteArray(Charsets.UTF_8)
            s.write(syncHeader("SEND", spec.size) + spec)

            val buf = ByteArray(SYNC_CHUNK)
            local.inputStream().use { ins ->
                while (true) {
                    var n = 0
                    while (n < buf.size) {
                        val r = ins.read(buf, n, buf.size - n)
                        if (r < 0) break
                        n += r
                    }
                    if (n == 0) break
                    val packet = ByteArray(8 + n)
                    putSyncHeader(packet, "DATA", n)
                    System.arraycopy(buf, 0, packet, 8, n)
                    s.write(packet)
                    if (n < buf.size) break
                }
            }
            val mtime = (local.lastModified() / 1000L).toInt()
            s.write(syncHeader("DONE", mtime))

            val (rid, rarg) = s.readSync()
            if (rid == "FAIL") {
                val msg = String(s.readExact(rarg), Charsets.UTF_8).trim()
                throw IOException("push refused: ${msg.ifEmpty { "unknown reason" }}")
            }
            if (rid != "OKAY") throw IOException("unexpected sync reply $rid")
        } catch (e: EOFException) {
            throw IOException("headset closed the push early: ${e.message ?: "no reason"}")
        } finally {
            closeStream(s)
        }
    }

        /** Error raised when the headset does not accept the paired key. */
    class Refused(message: String, cause: Throwable? = null) : IOException(message, cause)

    companion object {
        private const val CMD_CNXN = 0x4e584e43
        private const val CMD_STLS = 0x534c5453
        private const val CMD_AUTH = 0x48545541
        private const val CMD_OPEN = 0x4e45504f
        private const val CMD_OKAY = 0x59414b4f
        private const val CMD_WRTE = 0x45545257
        private const val CMD_CLSE = 0x45534c43
        private const val VERSION = 0x01000001
        private const val STLS_VERSION = 0x01000000
        private const val MAX_PAYLOAD = 1 shl 20
        private const val SYNC_CHUNK = 64 * 1024
        private const val BANNER = "host::features=shell_v2,cmd,stat_v2,fixed_push_mkdir\u0000"
        private val EMPTY = ByteArray(0)

        /**
         * Opens a plain ADB connection, such as the localhost:5555 port that
         * Ocular Migraine opens with `adb tcpip 5555`. If the headset does not
         * know the key yet it asks on screen; [authMs] is how long to keep
         * signing its tokens while the user taps Allow.
         */
        fun connectPlain(
            host: String,
            port: Int,
            priv: RSAPrivateKey,
            connectMs: Int,
            readMs: Int,
            authMs: Int
        ): AdbLink {
            val plain = Socket()
            try {
                plain.tcpNoDelay = true
                plain.connect(InetSocketAddress(host, port), connectMs)
                plain.soTimeout = readMs
                val out = DataOutputStream(plain.getOutputStream())
                val din = DataInputStream(plain.getInputStream())
                writeRaw(out, CMD_CNXN, VERSION, MAX_PAYLOAD, BANNER.toByteArray(Charsets.UTF_8))
                val start = System.currentTimeMillis()
                var max = 256 * 1024
                val sig = java.security.Signature.getInstance("SHA1withRSA")
                var signed = 0
                while (true) {
                    val elapsed = System.currentTimeMillis() - start
                    if (elapsed > authMs) {
                        throw IOException(
                            if (signed > 0) "the headset did not allow the key: accept the USB debugging prompt on screen or allow this app in the root manager"
                            else "the adb port did not answer in time"
                        )
                    }
                    val f = try {
                        readFrame(din, MAX_PAYLOAD)
                    } catch (e: SocketTimeoutException) {
                        continue
                    }
                    when (f.cmd) {
                        CMD_CNXN -> {
                            if (f.arg1 in 4096..MAX_PAYLOAD) max = f.arg1
                            break
                        }
                        CMD_AUTH -> {
                            if (f.arg0 == 1 && f.data.isNotEmpty()) {
                                sig.initSign(priv)
                                sig.update(f.data)
                                val signature = sig.sign()
                                writeRaw(out, CMD_AUTH, 2, 0, signature)
                                signed++
                            }
                        }
                        else -> throw IOException("unexpected adb reply 0x${Integer.toHexString(f.cmd)}")
                    }
                }
                plain.soTimeout = 0
                val link = AdbLink(plain, max)
                link.startReader()
                return link
            } catch (e: Exception) {
                runCatching { plain.close() }
                throw e
            }
        }

        /**
         * Opens ADB over TLS to a wireless debugging connect port.
         * [connectMs] bounds the TCP connect and [readMs] bounds each read
         * during the handshake. After that the socket blocks until closed.
         */
        fun connect(
            host: String,
            port: Int,
            priv: RSAPrivateKey,
            rsa: ByteArray,
            name: String,
            connectMs: Int,
            readMs: Int
        ): AdbLink {
            val plain = Socket()
            var tls: SSLSocket? = null
            try {
                plain.tcpNoDelay = true
                plain.connect(InetSocketAddress(host, port), connectMs)
                plain.soTimeout = readMs
                val rawOut = DataOutputStream(plain.getOutputStream())
                val rawIn = DataInputStream(plain.getInputStream())

                // 1. plaintext CNXN
                writeRaw(rawOut, CMD_CNXN, VERSION, MAX_PAYLOAD, BANNER.toByteArray(Charsets.UTF_8))
                val hello = readFrame(rawIn, 64 * 1024)
                if (hello.cmd != CMD_STLS) {
                    throw IOException(
                        when (hello.cmd) {
                            CMD_AUTH -> "this port wants plain adb auth, not wireless debugging"
                            CMD_CNXN -> "this port is not a wireless debugging connect port"
                            else -> "unexpected adb reply"
                        }
                    )
                }

                // 2. answer STLS, then 3. TLS 1.3 with the paired key
                writeRaw(rawOut, CMD_STLS, STLS_VERSION, 0, EMPTY)
                val s = Pairing.tlsSocket(plain, host, port, priv, rsa, name)
                tls = s
                s.soTimeout = readMs
                try {
                    s.startHandshake()
                } catch (e: SSLException) {
                    // adbd checks the client certificate during the TLS 1.3
                    // handshake and aborts it when the key is not in adb_keys.
                    throw Refused("the headset rejected the key, pair again", e)
                }

                // 4. the headset greets with CNXN inside TLS. An unknown key
                //    makes it hang up instead of sending the greeting.
                val greeting = try {
                    readFrame(DataInputStream(s.getInputStream()), MAX_PAYLOAD)
                } catch (e: SocketTimeoutException) {
                    throw IOException("timed out waiting for the adb greeting")
                } catch (e: IOException) {
                    throw Refused("the headset rejected the key, pair again", e)
                }
                if (greeting.cmd == CMD_AUTH) {
                    throw Refused("the headset rejected the key, pair again")
                }
                if (greeting.cmd != CMD_CNXN) {
                    throw IOException("unexpected adb greeting 0x${Integer.toHexString(greeting.cmd)}")
                }
                val peerMax = greeting.arg1
                val max = if (peerMax in 4096..MAX_PAYLOAD) peerMax else 256 * 1024
                s.soTimeout = 0
                val link = AdbLink(s, max)
                tls = null
                link.startReader()
                return link
            } catch (e: Exception) {
                runCatching { tls?.close() }
                runCatching { plain.close() }
                throw e
            }
        }

        private fun readFrame(d: DataInputStream, max: Int): Frame {
            val cmd = readIntLe(d)
            val arg0 = readIntLe(d)
            val arg1 = readIntLe(d)
            val len = readIntLe(d)
            readIntLe(d) // checksum, not checked for version 0x01000001
            val magic = readIntLe(d)
            if (magic != cmd.inv()) throw IOException("bad adb frame magic")
            if (len < 0 || len > max) throw IOException("bad adb frame length $len")
            val data = if (len == 0) EMPTY else ByteArray(len).also { d.readFully(it) }
            return Frame(cmd, arg0, arg1, data)
        }

        private fun writeRaw(out: DataOutputStream, cmd: Int, arg0: Int, arg1: Int, data: ByteArray) {
            out.writeIntLe(cmd)
            out.writeIntLe(arg0)
            out.writeIntLe(arg1)
            out.writeIntLe(data.size)
            var sum = 0
            for (b in data) sum += b.toInt() and 0xff
            out.writeIntLe(sum)
            out.writeIntLe(cmd.inv())
            if (data.isNotEmpty()) out.write(data)
            out.flush()
        }

        private fun DataOutputStream.writeIntLe(v: Int) {
            write(v and 0xff)
            write((v ushr 8) and 0xff)
            write((v ushr 16) and 0xff)
            write((v ushr 24) and 0xff)
        }

        private fun readIntLe(d: DataInputStream): Int {
            val a = d.readUnsignedByte()
            val b = d.readUnsignedByte()
            val c = d.readUnsignedByte()
            val e = d.readUnsignedByte()
            return a or (b shl 8) or (c shl 16) or (e shl 24)
        }

        private fun le32(b: ByteArray, off: Int): Int =
            (b[off].toInt() and 0xff) or
                ((b[off + 1].toInt() and 0xff) shl 8) or
                ((b[off + 2].toInt() and 0xff) shl 16) or
                ((b[off + 3].toInt() and 0xff) shl 24)

        private fun putIntLe(b: ByteArray, off: Int, v: Int) {
            b[off] = v.toByte()
            b[off + 1] = (v ushr 8).toByte()
            b[off + 2] = (v ushr 16).toByte()
            b[off + 3] = (v ushr 24).toByte()
        }

        private fun syncHeader(id: String, arg: Int): ByteArray {
            val h = ByteArray(8)
            for (i in 0 until 4) h[i] = id[i].code.toByte()
            putIntLe(h, 4, arg)
            return h
        }

        private fun putSyncHeader(h: ByteArray, id: String, arg: Int) {
            for (i in 0 until 4) h[i] = id[i].code.toByte()
            putIntLe(h, 4, arg)
        }
    }
}
