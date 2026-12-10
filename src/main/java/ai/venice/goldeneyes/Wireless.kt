package ai.venice.goldeneyes

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.mobile.dadb.Dadb
import dev.mobile.dadb.PairingSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec

/**
 * On-device ADB over wireless debugging. Everything goes to 127.0.0.1, only the
 * ephemeral ports come from mDNS (or a scan, or the user typing them).
 */
object Wireless {
    data class St(val phase: String, val note: String = "", val connected: Boolean = false)

    val state = MutableStateFlow(St("idle", "wireless debugging is off"))

    private var adb: Dadb? = null
    private var lastPort = 0

    fun close() {
        runCatching { adb?.close() }
        adb = null
        lastPort = 0
        state.value = St("idle", "disconnected")
    }

    private fun keys(ctx: Context): KeyPair {
        val f = File(ctx.filesDir, "adb.pk8")
        if (f.exists()) {
            runCatching {
                val priv = KeyFactory.getInstance("RSA")
                    .generatePrivate(PKCS8EncodedKeySpec(f.readBytes())) as java.security.interfaces.RSAPrivateKey
                val pub = KeyFactory.getInstance("RSA").generatePublic(
                    RSAPublicKeySpec((priv as RSAPrivateCrtKey).modulus, priv.publicExponent)
                )
                return KeyPair(pub, priv)
            }
        }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        f.writeBytes(kp.private.encoded)
        return kp
    }

    private suspend fun portOf(ctx: Context, type: String, ms: Long): Int? =
        withContext(Dispatchers.IO) {
            val nsd = ctx.getSystemService(NsdManager::class.java) ?: return@withContext null
            val done = CompletableDeferred<Int?>()
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(t: String) {}
                override fun onServiceFound(info: NsdServiceInfo) {
                    runCatching {
                        nsd.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(i: NsdServiceInfo, e: Int) {}
                            override fun onServiceResolved(i: NsdServiceInfo) {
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
        }

    private fun probe(port: Int): Int? = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 150) }
        port
    }.getOrNull()

    private suspend fun scan(): Int? = withContext(Dispatchers.IO) {
        var p = 30000
        while (p < 50000) {
            val batch = (p until minOf(p + 256, 50000)).toList()
            val hits = batch.map { port -> async { probe(port) } }.awaitAll()
            hits.firstOrNull { it != null }?.let { return@withContext it }
            p += 256
        }
        null
    }

    suspend fun pair(ctx: Context, code: String, manualPort: Int = 0) {
        withContext(Dispatchers.IO) {
            state.value = St("pairing", "looking for the pairing port")
            val port = if (manualPort > 0) manualPort else portOf(ctx, "_adb-tls-pairing._tcp", 15_000)
            if (port == null) {
                state.value = St("idle", "no pairing port found, open the pairing dialog first")
                return@withContext
            }
            state.value = St("pairing", "pairing on port $port")
            val r = runCatching {
                Dadb.pair(PairingSpec("127.0.0.1", port, code.trim(), keys(ctx)))
            }
            if (r.isFailure) {
                state.value = St("idle", "pairing failed: ${r.exceptionOrNull()?.message}")
                return@withContext
            }
            state.value = St("paired", "paired, connecting")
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
            val r = runCatching { Dadb.create("127.0.0.1", port, keys(ctx)) }
            if (r.isFailure) {
                state.value = St("idle", "connect failed: ${r.exceptionOrNull()?.message}")
                return@withContext
            }
            adb = r.getOrNull()
            lastPort = port
            val check = runCatching { adb?.shell("echo ok")?.output }
            if (check.getOrNull()?.trim() != "ok") {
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

    /**
     * Scripts get big, so the payload goes up in chunks and is only moved into place
     * at the end. The gadget's watcher never sees a half written file.
     */
    suspend fun push(pkg: String, text: String): String = withContext(Dispatchers.IO) {
        val d = adb ?: return@withContext "not connected"
        val dir = "/sdcard/Android/data/$pkg/files"
        val b64 = android.util.Base64.encodeToString(text.toByteArray(), android.util.Base64.NO_WRAP)
        runCatching {
            d.shell("mkdir -p $dir")
            d.shell("rm -f $dir/ge.js.part")
            var i = 0
            while (i < b64.length) {
                val part = b64.substring(i, minOf(i + 60_000, b64.length))
                d.shell("printf %s '$part' >> $dir/ge.js.part")
                i += 60_000
            }
            d.shell("base64 -d $dir/ge.js.part > $dir/ge.js.next")
            d.shell("mv $dir/ge.js.next $dir/ge.js")
            d.shell("rm -f $dir/ge.js.part")
            "pushed ${text.length} bytes"
        }.getOrElse { "push failed: ${it.message}" }
    }
}
