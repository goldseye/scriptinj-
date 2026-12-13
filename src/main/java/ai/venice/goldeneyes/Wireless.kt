package ai.venice.goldeneyes

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dadb.AdbKeyPair
import dadb.Dadb
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec

object Wireless {
    data class St(val phase: String, val note: String = "", val connected: Boolean = false)

    private const val PREFS = "ge_wireless"
    private const val RETRY_MS = 15_000L
    private const val PAIR_TYPE = "_adb-tls-pairing._tcp"
    private const val CONNECT_TYPE = "_adb-tls-connect._tcp"
    private const val SCAN_FROM = 30_000
    private const val SCAN_TO = 50_000
    private const val SCAN_BATCH = 64

    val state = MutableStateFlow(St("idle", "wireless debugging is off"))

    private var adb: Dadb? = null
    private var lastPort = 0
    private var keep: Job? = null
    private var gen = 0
    private val gate = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun paired(ctx: Context): Boolean = prefs(ctx).getBoolean("paired", false)

    private fun savedPort(ctx: Context): Int = prefs(ctx).getInt("port", 0)

    private fun markPaired(ctx: Context, port: Int) {
        prefs(ctx).edit().putBoolean("paired", true).putInt("port", port).apply()
    }

    fun forget(ctx: Context) {
        prefs(ctx).edit().clear().apply()
        close()
        state.value = St("idle", "forgotten, pair again")
    }

    fun close() {
        gen++
        keep?.cancel()
        keep = null
        runCatching { adb?.close() }
        adb = null
        lastPort = 0
        state.value = St("idle", "disconnected")
    }

    fun live(): Boolean = adb != null

    /** Retries quietly while the link is down and the device is known. */
    private fun watch(ctx: Context) {
        if (keep?.isActive == true) return
        keep = scope.launch {
            while (true) {
                delay(RETRY_MS)
                if (adb != null) continue
                if (!paired(ctx)) continue
                state.value = St("connecting", "link dropped, retrying")
                connect(ctx, 0)
            }
        }
    }

    private fun privFile(ctx: Context) = File(ctx.filesDir, "adb.key")

    private fun pubFile(ctx: Context) = File(ctx.filesDir, "adb.key.pub")

    /**
     * Null when the key is usable, otherwise why it is not.
     *
     * A pair of files is not the same as a working pair: a truncated private key
     * or a half-written public one passes an exists() check and then makes every
     * later read fail, so the pair is actually parsed here and both files are
     * thrown away if it will not parse.
     */
    private fun ensureKeys(ctx: Context): String? {
        val priv = privFile(ctx)
        val pub = pubFile(ctx)
        val usable = priv.exists() && pub.exists() && pub.length() > 0 &&
            runCatching { AdbKeyPair.read(priv, pub) }.isSuccess
        if (usable) return null
        priv.delete()
        pub.delete()
        return runCatching {
            AdbKeyPair.generate(priv, pub)
            if (!priv.exists()) "dadb wrote no private key"
            else if (!pub.exists() || pub.length() == 0L) "dadb wrote no public key"
            else if (runCatching { AdbKeyPair.read(priv, pub) }.isFailure) "dadb wrote an unreadable key"
            else null
        }.getOrElse { "key generation failed: ${it.javaClass.simpleName}: ${it.message}" }
    }

    private fun privateKey(ctx: Context): RSAPrivateKey? {
        val f = privFile(ctx)
        if (!f.exists()) return null
        return runCatching {
            KeyFactory.getInstance("RSA")
                .generatePrivate(PKCS8EncodedKeySpec(f.readBytes())) as RSAPrivateKey
        }.getOrNull()
    }

    /** The raw 524 byte rsa public key struct, which is what the pairing handshake carries. */
    private fun pubStruct(ctx: Context): ByteArray? = runCatching {
        val f = pubFile(ctx)
        if (!f.exists()) return null
        val text = f.readText().substringBefore(' ').trim()
        val raw = android.util.Base64.decode(text, android.util.Base64.DEFAULT)
        if (raw.size < 524) null else raw.copyOf(524)
    }.getOrNull()

    private fun newAdb(ctx: Context, port: Int): Dadb? {
        val key = runCatching { AdbKeyPair.read(privFile(ctx), pubFile(ctx)) }.getOrNull() ?: return null
        return runCatching { Dadb.create("127.0.0.1", port, key, 8_000, 8_000) }.getOrNull()
    }

    private fun intLe(v: Int): ByteArray = byteArrayOf(
        (v and 0xff).toByte(),
        ((v ushr 8) and 0xff).toByte(),
        ((v ushr 16) and 0xff).toByte(),
        ((v ushr 24) and 0xff).toByte()
    )

    /**
     * Sends a full 24 byte CNXN header; a real adbd answers AUTH or CNXN.
     * The last field is the command with every bit flipped, and leaving it out
     * was enough for adbd to drop the packet without replying.
     */
    private fun looksLikeAdb(port: Int): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 300)
            s.soTimeout = 600
            val command = 0x4E584E43
            val o = s.getOutputStream()
            o.write(intLe(command))
            o.write(intLe(0x01000001))
            o.write(intLe(4096))
            o.write(intLe(0))
            o.write(intLe(0))
            o.write(intLe(command.inv()))
            o.flush()
            val head = ByteArray(4)
            var got = 0
            val i = s.getInputStream()
            while (got < 4) {
                val n = i.read(head, got, 4 - got)
                if (n <= 0) break
                got += n
            }
            if (got < 4) return@use false
            val magic = String(head, Charsets.US_ASCII)
            magic == "AUTH" || magic == "CNXN" || magic == "OKAY"
        }
    }.getOrDefault(false)

    private suspend fun portOf(ctx: Context, type: String, ms: Long): Int? =
        withContext(Dispatchers.IO) {
            val nsd = ctx.getSystemService(NsdManager::class.java) ?: return@withContext null
            val done = CompletableDeferred<Int?>()
            var busy = false
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(t: String) {}
                override fun onServiceFound(info: NsdServiceInfo) {
                    if (info.serviceType != type) return
                    if (busy || done.isCompleted) return
                    busy = true
                    runCatching {
                        nsd.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(i: NsdServiceInfo, e: Int) { busy = false }
                            override fun onServiceResolved(i: NsdServiceInfo) {
                                busy = false
                                if (i.port > 0 && !done.isCompleted) done.complete(i.port)
                            }
                        })
                    }.onFailure { busy = false }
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
        }

    private suspend fun scan(limit: Int): List<Int> = withContext(Dispatchers.IO) {
        val out = ArrayList<Int>()
        var p = SCAN_FROM
        while (p < SCAN_TO && out.size < limit) {
            val batch = (p until minOf(p + SCAN_BATCH, SCAN_TO)).toList()
            val hits = batch.map { port -> async { if (looksLikeAdb(port)) port else null } }.awaitAll()
            for (h in hits) if (h != null && !out.contains(h)) out += h
            p += SCAN_BATCH
        }
        out
    }

    /**
     * Connects first and only then drops the old link, so a dead port does not
     * take a working one down with it.
     */
    private fun tryPort(ctx: Context, port: Int): Boolean {
        val fresh = newAdb(ctx, port) ?: return false
        val check = runCatching { fresh.shell("echo ok") }.getOrNull()
        if (check == null || check.output.trim() != "ok") {
            runCatching { fresh.close() }
            return false
        }
        val old = adb
        adb = fresh
        lastPort = port
        if (old != null) runCatching { old.close() }
        return true
    }

    /** One tap from the ui: connect with the saved key, pair first if there is none. */
    suspend fun arm(ctx: Context) {
        val keyErr = ensureKeys(ctx)
        if (keyErr != null) {
            state.value = St("idle", keyErr)
            return
        }
        connect(ctx, 0)
    }

    suspend fun pair(ctx: Context, code: String, manualPort: Int = 0) {
        withContext(Dispatchers.IO) {
            state.value = St("pairing", "looking for the pairing port")
            if (code.trim().length != 6) {
                state.value = St("idle", "the code is six digits")
                return@withContext
            }
            val keyErr = ensureKeys(ctx)
            if (keyErr != null) {
                Log.d(keyErr)
                state.value = St("idle", keyErr)
                return@withContext
            }
            val pub = pubStruct(ctx)
            val priv = privateKey(ctx)
            if (pub == null || priv == null) {
                state.value = St("idle", "the key file could not be read back")
                return@withContext
            }
            Pairing.remember(priv)
            val port = if (manualPort > 0) manualPort else portOf(ctx, PAIR_TYPE, 15_000)
            if (port == null) {
                state.value = St("idle", "no pairing port, open the pair-with-code dialog and leave it up")
                return@withContext
            }
            // No liveness probe here. adbd takes one handshake at a time, and a
            // socket that connects and drops leaves the server waiting, so the
            // real attempt gets turned away.
            state.value = St("pairing", "pairing on port $port")
            val err = runCatching { Pairing.pair("127.0.0.1", port, code.trim(), priv, pub, "goldeneyes") }
                .getOrElse { "${it.javaClass.simpleName}: ${it.message}" }
            if (err != null) {
                Log.d("pairing failed: $err")
                state.value = St("idle", "pairing failed: $err")
                return@withContext
            }
            prefs(ctx).edit().putBoolean("paired", true).apply()
            // the connect port is a different number from the pairing port, so
            // ask the headset for it while the dialog is still open
            state.value = St("paired", "paired, finding the connect port")
            val next = portOf(ctx, CONNECT_TYPE, 10_000)
            if (next != null) markPaired(ctx, next)
            delay(600)
            connect(ctx, next ?: 0)
        }
    }

    suspend fun connect(ctx: Context, manualPort: Int = 0) {
        gate.withLock {
            withContext(Dispatchers.IO) {
                val mine = gen
                val keyErr = ensureKeys(ctx)
                if (keyErr != null) {
                    state.value = St("idle", keyErr)
                    return@withContext
                }
                privateKey(ctx)?.let { Pairing.remember(it) }
                state.value = St("connecting", "looking for the debug port")
                val saved = savedPort(ctx)
                val order = ArrayList<Int>()
                if (manualPort > 0) order += manualPort
                if (saved > 0 && !order.contains(saved)) order += saved
                if (lastPort > 0 && !order.contains(lastPort)) order += lastPort
                portOf(ctx, CONNECT_TYPE, 8_000)?.let { if (!order.contains(it)) order += it }
                for (p in order) {
                    if (mine != gen) return@withContext
                    state.value = St("connecting", "trying port $p")
                    if (tryPort(ctx, p)) {
                        markPaired(ctx, p)
                        watch(ctx)
                        state.value = St("connected", "connected on port $p", connected = true)
                        return@withContext
                    }
                }
                state.value = St("connecting", "scanning ports")
                for (p in scan(4)) {
                    if (mine != gen) return@withContext
                    state.value = St("connecting", "trying port $p")
                    if (tryPort(ctx, p)) {
                        markPaired(ctx, p)
                        watch(ctx)
                        state.value = St("connected", "connected on port $p", connected = true)
                        return@withContext
                    }
                }
                if (mine != gen) return@withContext
                if (!paired(ctx)) {
                    state.value = St("idle", "no debug port answered, pair first or turn wireless debugging on")
                } else if (saved > 0 || lastPort > 0) {
                    state.value = St("idle", "no debug port answered, turn wireless debugging back on")
                } else {
                    state.value = St("idle", "no debug port answered, is wireless debugging on?")
                }
            }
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
        val d = adb ?: return@withContext "not connected"
        val tmp = File.createTempFile("ge", ".txt")
        try {
            tmp.writeText(text)
            val direct = pushFile(tmp, remote)
            if (direct.startsWith("pushed")) return@withContext direct
            // a short push leaves a partial file behind, so start clean
            d.shell("rm -f '$remote'")
        } finally {
            tmp.delete()
        }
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
            d.shell("rm -f '$dir/ge.js.next'")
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
