package ai.venice.goldeneyes

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dadb.AdbKeyPair
import dadb.Dadb
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

object Wireless {
    data class St(val phase: String, val note: String = "", val connected: Boolean = false)

    val state = MutableStateFlow(St("idle", "wireless debugging is off"))

    private var adb: Dadb? = null
    private var lastPort = 0
    private var resolving = false

    fun live(): Boolean = adb != null

    fun close() {
        runCatching { adb?.close() }
        adb = null
        lastPort = 0
        state.value = St("idle", "disconnected")
    }

    /** The key pair, generated once in dadb's own on-disk format. */
    fun keys(ctx: Context): AdbKeyPair? {
        val priv = File(ctx.filesDir, "adb.key")
        val pub = File(ctx.filesDir, "adb.key.pub")
        return runCatching {
            if (!priv.exists() || !pub.exists()) AdbKeyPair.generate(priv, pub)
            AdbKeyPair.read(priv, pub)
        }.getOrNull()
    }

    /** The raw 524 byte rsa public key struct, which is what the pairing handshake carries. */
    fun pubStruct(ctx: Context): ByteArray? = runCatching {
        keys(ctx)
        val f = File(ctx.filesDir, "adb.key.pub")
        if (!f.exists()) return null
        val text = f.readText().substringBefore(' ').trim()
        val raw = android.util.Base64.decode(text, android.util.Base64.DEFAULT)
        if (raw.size < 524) null else raw.copyOf(524)
    }.getOrNull()

    private fun newAdb(ctx: Context, port: Int): Dadb? {
        val key = keys(ctx) ?: return null
        return runCatching { Dadb.create("127.0.0.1", port, key, 8_000, 8_000) }.getOrNull()
    }

    private suspend fun portOf(ctx: Context, type: String, ms: Long): Int? =
        withContext(Dispatchers.IO) {
            if (resolving) return@withContext null
            resolving = true
            try {
                val nsd = ctx.getSystemService(NsdManager::class.java) ?: return@withContext null
                val done = CompletableDeferred<Int?>()
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(t: String) {}
                    override fun onServiceFound(info: NsdServiceInfo) {
                        if (info.serviceType != type) return
                        runCatching {
                            nsd.resolveService(info, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(i: NsdServiceInfo, e: Int) {}
                                override fun onServiceResolved(i: NsdServiceInfo) {
                                    val host = i.host?.hostAddress ?: return
                                    if (host != "127.0.0.1") return
                                    if (i.port > 0 && !done.isCompleted) done.complete(i.port)
                                }
                            })
                        }
                    }
                    override fun onServiceLost(i: NsdServiceInfo) {}
                    override fun onDiscoveryStopped(t: String) {}
                    override fun onStartDiscoveryFailed(t: String, e: Int) {
                        if (!done.isCompleted) done.complete(null)
                    }
                    override fun onStopDiscoveryFailed(t: String, e: Int) {}
                }
                runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }
                val found = withTimeoutOrNull(ms) { done.await() }
                runCatching { nsd.stopServiceDiscovery(listener) }
                found
            } finally {
                resolving = false
            }
        }

    /** Speaks enough of the ADB greeting that a random open port cannot pass. */
    private fun probe(port: Int): Int? = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 400)
            s.soTimeout = 600
            DataOutputStream(s.getOutputStream()).apply {
                write("CNXN".toByteArray(Charsets.US_ASCII))
                writeInt(0x01000001)
                writeInt(4096)
                write("host::features=shell_v2".toByteArray(Charsets.US_ASCII))
                writeByte(0)
                flush()
            }
            val head = ByteArray(4)
            DataInputStream(s.getInputStream()).readFully(head)
            if (String(head, Charsets.US_ASCII) == "CNXN" || String(head, Charsets.US_ASCII) == "AUTH") port
            else null
        }
    }.getOrNull()

    private suspend fun scan(): Int? = withContext(Dispatchers.IO) {
        var p = 30000
        while (p < 50000) {
            val batch = (p until minOf(p + 128, 50000)).toList()
            val hits = batch.map { port -> async { probe(port) } }.awaitAll()
            hits.firstOrNull { it != null }?.let { return@withContext it }
            p += 128
        }
        null
    }

    suspend fun pair(ctx: Context, code: String, manualPort: Int = 0) {
        withContext(Dispatchers.IO) {
            state.value = St("pairing", "looking for the pairing port")
            keys(ctx)
            val port = if (manualPort > 0) manualPort else portOf(ctx, "_adb-tls-pairing._tcp", 15_000)
            if (port == null) {
                state.value = St("idle", "no pairing port found, open the pairing dialog first")
                return@withContext
            }
            if (code.trim().length != 6) {
                state.value = St("idle", "the code is six digits")
                return@withContext
            }
            state.value = St("pairing", "pairing on port $port")
            val err = Pairing.pair(ctx, "127.0.0.1", port, code.trim(), "goldeneyes")
            if (err != null) {
                Log.d("pairing failed: $err")
                state.value = St("idle", "pairing failed: $err")
                return@withContext
            }
            state.value = St("paired", "paired, connecting")
            delay(1200)
            connect(ctx, 0)
        }
    }

    suspend fun connect(ctx: Context, manualPort: Int = 0) {
        withContext(Dispatchers.IO) {
            state.value = St("connecting", "looking for the debug port")
            val port = when {
                lastPort > 0 && probe(lastPort) != null -> lastPort
                else -> portOf(ctx, "_adb-tls-connect._tcp", 15_000)
                    ?: scan()
                    ?: manualPort.takeIf { it > 0 && probe(it) != null }
            }
            if (port == null) {
                state.value = St("idle", "no debug port found, is wireless debugging on?")
                return@withContext
            }
            state.value = St("connecting", "connecting on port $port")
            runCatching { adb?.close() }
            val d = newAdb(ctx, port)
            if (d == null) {
                state.value = St("idle", "could not open the socket on port $port")
                return@withContext
            }
            adb = d
            lastPort = port
            val check = runCatching { d.shell("echo ok") }.getOrNull()
            if (check?.output?.trim() != "ok") {
                state.value = St("idle", "connected but not authorised, accept the prompt on the headset")
                return@withContext
            }
            state.value = St("connected", "connected on port $port", connected = true)
        }
    }

    suspend fun running(pkg: String): Boolean = withContext(Dispatchers.IO) {
        val d = adb ?: return@withContext false
        runCatching { d.shell("pidof $pkg").output.trim().isNotEmpty() }.getOrDefault(false)
    }

    suspend fun exec(cmd: String): String = withContext(Dispatchers.IO) {
        val d = adb ?: return@withContext ""
        runCatching { d.shell(cmd).output }.getOrDefault("")
    }

    /** Pushes, then asks the device how many bytes actually landed. */
    suspend fun pushFile(local: File, remote: String): String = withContext(Dispatchers.IO) {
        val d = adb ?: return@withContext "not connected"
        runCatching { d.push(local, remote) }
        val got = runCatching { d.shell("wc -c < '$remote'").output.trim().toLong() }.getOrNull() ?: -1L
        if (got == local.length()) "pushed ${local.length()} bytes"
        else "push short: $got of ${local.length()} bytes"
    }

    suspend fun pushText(remote: String, text: String): String = withContext(Dispatchers.IO) {
        val tmp = File.createTempFile("ge", ".txt")
        try {
            tmp.writeText(text)
            val direct = pushFile(tmp, remote)
            if (direct.startsWith("pushed")) return@withContext direct
        } finally {
            tmp.delete()
        }
        val d = adb ?: return@withContext "not connected"
        val b64 = android.util.Base64.encodeToString(text.toByteArray(), android.util.Base64.NO_WRAP)
        d.shell("rm -f '$remote.part'")
        var i = 0
        while (i < b64.length) {
            val part = b64.substring(i, minOf(i + 8000, b64.length))
            d.shell("printf %s '$part' >> '$remote.part'")
            i += 8000
        }
        d.shell("base64 -d '$remote.part' > '$remote'")
        d.shell("rm -f '$remote.part'")
        val got = runCatching { d.shell("wc -c < '$remote'").output.trim().toLong() }.getOrNull() ?: -1L
        if (got == text.toByteArray().size.toLong()) "pushed ${text.length} bytes"
        else "push short: $got bytes"
    }

    suspend fun push(pkg: String, text: String): String = withContext(Dispatchers.IO) {
        val d = adb ?: return@withContext "not connected"
        val dir = "/sdcard/Android/data/$pkg/files"
        d.shell("mkdir -p '$dir'")
        val tmp = File.createTempFile("ge", ".js")
        try {
            tmp.writeText(text)
            val direct = pushFile(tmp, "$dir/ge.js.next")
            if (direct.startsWith("pushed")) {
                d.shell("mv '$dir/ge.js.next' '$dir/ge.js'")
                return@withContext direct
            }
        } finally {
            tmp.delete()
        }
        val b64 = android.util.Base64.encodeToString(text.toByteArray(), android.util.Base64.NO_WRAP)
        d.shell("rm -f '$dir/ge.js.part'")
        var i = 0
        while (i < b64.length) {
            val part = b64.substring(i, minOf(i + 8000, b64.length))
            d.shell("printf %s '$part' >> '$dir/ge.js.part'")
            i += 8000
        }
        d.shell("base64 -d '$dir/ge.js.part' > '$dir/ge.js.next'")
        d.shell("mv '$dir/ge.js.next' '$dir/ge.js'")
        d.shell("rm -f '$dir/ge.js.part'")
        "pushed ${text.length} bytes"
    }
}
