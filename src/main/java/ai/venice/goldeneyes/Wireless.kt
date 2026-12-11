package ai.venice.goldeneyes

import ai.venice.goldeneyes.Log
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dadb.Dadb
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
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

object Wireless {
    data class St(val phase: String, val note: String = "", val connected: Boolean = false)

    val state = MutableStateFlow(St("idle", "wireless debugging is off"))

    private var adb: Dadb? = null
    private var lastPort = 0

    private class Call(val recv: Any?, val m: java.lang.reflect.Method)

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

    private fun callables(c: Class<*>): List<Call> {
        val out = ArrayList<Call>()
        for (m in c.methods) {
            if (java.lang.reflect.Modifier.isStatic(m.modifiers)) {
                out += Call(null, m)
            }
        }
        runCatching {
            val comp = c.declaredClasses.firstOrNull { it.simpleName == "Companion" } ?: return@runCatching
            val f = comp.getDeclaredField("INSTANCE").apply { isAccessible = true }
            val inst = f.get(null)
            for (m in comp.methods) {
                out += Call(inst, m)
            }
        }
        return out
    }

    private fun isInt(t: Class<*>): Boolean =
        t == Integer.TYPE || t == Int::class.javaObjectType

    private fun buildKey(ctx: Context, t: Class<*>, kp: KeyPair): Any? {
        val privFile = File(ctx.filesDir, "adb.pk8")
        val pubFile = File(ctx.filesDir, "adb.pub")
        for (c in t.constructors) {
            val ps = c.parameterTypes
            runCatching {
                if (ps.size == 2 && ps[0].isInstance(kp.private) && ps[1].isInstance(kp.public)) {
                    return c.newInstance(kp.private, kp.public)
                }
                if (ps.size == 1 && ps[0].isInstance(kp.private)) {
                    return c.newInstance(kp.private)
                }
                if (ps.size == 2 && ps[0] == File::class.java && ps[1] == File::class.java) {
                    if (!pubFile.exists()) pubFile.writeBytes(kp.public.encoded)
                    return c.newInstance(privFile, pubFile)
                }
            }
        }
        for (m in t.methods) {
            if (!java.lang.reflect.Modifier.isStatic(m.modifiers)) {
                continue
            }
            val ps = m.parameterTypes
            runCatching {
                if (ps.isEmpty() && m.name.startsWith("generate")) {
                    return m.invoke(null)
                }
                if (ps.size == 2 && ps[0].isInstance(kp.private) && ps[1].isInstance(kp.public)) {
                    return m.invoke(null, kp.private, kp.public)
                }
                if (ps.size == 1 && ps[0].isInstance(kp.private)) {
                    return m.invoke(null, kp.private)
                }
                if (ps.size == 1 && ps[0] == File::class.java) {
                    return m.invoke(null, privFile)
                }
                if (ps.size == 2 && ps[0] == File::class.java && ps[1] == File::class.java) {
                    if (!pubFile.exists()) pubFile.writeBytes(kp.public.encoded)
                    return m.invoke(null, privFile, pubFile)
                }
            }
        }
        return null
    }

    private fun newAdb(ctx: Context, port: Int): Dadb {
        val all = callables(Dadb::class.java)
        val call = all.firstOrNull {
            it.m.name == "create" && it.m.parameterTypes.size == 3 &&
                it.m.parameterTypes[0] == String::class.java && isInt(it.m.parameterTypes[1])
        }
        if (call == null) {
            Log.d("no create(String,int,*) - api: " + all.map { it.m.name }.distinct().sorted().joinToString(","))
        } else {
            val keyType = call.m.parameterTypes[2]
            val key = buildKey(ctx, keyType, keys(ctx))
            if (key != null) {
                val built = runCatching { call.m.invoke(call.recv, "127.0.0.1", port, key) as Dadb }
                built.getOrNull()?.let { return it }
                Log.d("create with ${keyType.simpleName} failed: ${built.exceptionOrNull()?.message}")
            } else {
                Log.d("could not build ${keyType.simpleName}, trying without a key")
            }
        }
        return Dadb.create("127.0.0.1", port, null)
    }

    private fun pairUp(ctx: Context, port: Int, code: String): Boolean {
        val kp = keys(ctx)
        val all = callables(Dadb::class.java)
        val cands = all.filter { it.m.name.contains("pair", true) }
        if (cands.isEmpty()) {
            Log.d("no pair method - api: " + all.map { it.m.name }.distinct().sorted().joinToString(","))
            return false
        }
        for (call in cands) {
            val m = call.m
            val ps = m.parameterTypes
            Log.d("try ${m.name}(${ps.joinToString { it.simpleName }})")
            if (ps.isEmpty() || ps.size > 3) {
                continue
            }
            val args = ArrayList<Any?>()
            var ok = true
            var strings = 0
            var ints = 0
            for (t in ps) {
                if (t == String::class.java) {
                    args += if (strings++ == 0) "127.0.0.1" else code
                    continue
                }
                if (isInt(t)) {
                    args += if (ints++ == 0) port else 0
                    continue
                }
                val specCtor = t.constructors.firstOrNull {
                    it.parameterTypes.size == 3 && it.parameterTypes[0] == String::class.java &&
                        isInt(it.parameterTypes[1]) && it.parameterTypes[2] == String::class.java
                }
                if (specCtor != null) {
                    val s = runCatching { specCtor.newInstance("127.0.0.1", port, code) }.getOrNull()
                    if (s == null) {
                        ok = false
                        break
                    }
                    args += s
                    continue
                }
                val k = buildKey(ctx, t, kp)
                if (k == null) {
                    ok = false
                    break
                }
                args += k
            }
            if (!ok) {
                continue
            }
            val done = runCatching { m.invoke(call.recv, *args.toTypedArray()) }
            if (done.isSuccess) {
                Log.d("paired via ${m.name}(${ps.joinToString { it.simpleName }})")
                return true
            }
            Log.d("${m.name} failed: ${done.exceptionOrNull()?.message}")
        }
        return false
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
            val port = if (manualPort > 0) manualPort else portOf(ctx, "_adb-tls-pairing._tcp", 15_000)
            if (port == null) {
                state.value = St("idle", "no pairing port found, open the pairing dialog first")
                return@withContext
            }
            state.value = St("pairing", "pairing on port $port")
            val ok = runCatching { pairUp(ctx, port, code.trim()) }.getOrDefault(false)
            if (!ok) {
                state.value = St("idle", "pairing handshake failed, check the code and port")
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
            val r = runCatching { newAdb(ctx, port) }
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

    private fun pushFile(d: Dadb, src: File, remote: String): Boolean {
        for (m in d.javaClass.methods) {
            if (m.name != "push") {
                continue
            }
            val ps = m.parameterTypes
            val args: Array<Any?> = when {
                ps.size == 2 && ps[0] == File::class.java && ps[1] == String::class.java ->
                    arrayOf(src, remote)
                ps.size == 2 && java.io.InputStream::class.java.isAssignableFrom(ps[0]) &&
                    ps[1] == String::class.java -> arrayOf(src.inputStream(), remote)
                else -> continue
            }
            if (runCatching { m.invoke(d, *args) }.isSuccess) {
                return true
            }
        }
        return false
    }

    suspend fun push(pkg: String, text: String): String = withContext(Dispatchers.IO) {
        val d = adb ?: return@withContext "not connected"
        val dir = "/sdcard/Android/data/$pkg/files"
        runCatching {
            d.shell("mkdir -p $dir").output
            val tmp = File.createTempFile("ge", ".js")
            try {
                tmp.writeText(text)
                if (pushFile(d, tmp, "$dir/ge.js")) {
                    return@runCatching "pushed ${text.length} bytes"
                }
            } finally {
                tmp.delete()
            }
            val b64 = android.util.Base64.encodeToString(text.toByteArray(), android.util.Base64.NO_WRAP)
            d.shell("rm -f $dir/ge.js.part").output
            var i = 0
            while (i < b64.length) {
                val part = b64.substring(i, minOf(i + 8000, b64.length))
                d.shell("printf %s '$part' >> $dir/ge.js.part").output
                i += 8000
            }
            d.shell("base64 -d $dir/ge.js.part > $dir/ge.js.next").output
            d.shell("mv $dir/ge.js.next $dir/ge.js").output
            d.shell("rm -f $dir/ge.js.part").output
            "pushed ${text.length} bytes"
        }.getOrElse { "push failed: ${it.message}" }
    }
}
