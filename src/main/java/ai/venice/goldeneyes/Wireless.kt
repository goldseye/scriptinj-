package ai.venice.goldeneyes

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import dadb.AdbKeyPair
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.atomic.AtomicBoolean

object Wireless {
    data class St(val phase: String, val note: String = "", val connected: Boolean = false)

    /** The parsed adb key files, ready for a TLS client certificate. */
    private class Key(val priv: RSAPrivateKey, val pub: ByteArray)

    private const val PREFS = "ge_wireless"
    private const val RETRY_MS = 15_000L
    private const val PAIR_TYPE = "_adb-tls-pairing._tcp"
    private const val CONNECT_TYPE = "_adb-tls-connect._tcp"
    private const val SCAN_FROM = 30_000
    private const val SCAN_TO = 50_000
    private const val SCAN_BATCH = 64
    private const val SCAN_TIMEOUT_MS = 20_000L

    val state = MutableStateFlow(St("idle", "wireless debugging is off"))

    @Volatile private var adb: AdbLink? = null
    @Volatile private var lastPort = 0
    @Volatile private var keyRejectPort = 0
    @Volatile private var keyRejectAt = 0L
    @Volatile private var keep: Job? = null
    @Volatile private var gen = 0
    private val connectionLock = Any()
    private val gate = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun paired(ctx: Context): Boolean = prefs(ctx).getBoolean("paired", false)

    private fun savedPort(ctx: Context): Int = prefs(ctx).getInt("port", 0)

    private fun markPaired(ctx: Context, port: Int) {
        prefs(ctx).edit().putBoolean("paired", true).putInt("port", port).apply()
    }

    fun forget(ctx: Context) {
        close()
        prefs(ctx).edit().clear().apply()
        privFile(ctx).delete()
        pubFile(ctx).delete()
        state.value = St("idle", "forgotten, pair again")
    }

    fun close() {
        val old: AdbLink? = synchronized(connectionLock) {
            gen++
            keep?.cancel()
            keep = null
            val previous = adb
            adb = null
            lastPort = 0
            previous
        }
        runCatching { old?.close() }
        state.value = St("idle", "disconnected")
    }

    fun live(): Boolean = adb != null

    private fun alive(d: AdbLink): Boolean = runCatching {
        val r = d.shell("echo ok", 8_000)
        r.exitCode == 0 && r.output.trim() == "ok"
    }.getOrDefault(false)

    /** Retries quietly while the link is down and the device is known. */
    private fun watch(ctx: Context) {
        if (keep?.isActive == true) return
        keep = scope.launch {
            val myGen = gen
            while (true) {
                delay(RETRY_MS)
                if (gen != myGen) return@launch
                val current = adb
                if (current != null) {
                    if (alive(current)) continue
                    val dropped = synchronized(connectionLock) {
                        if (gen != myGen) return@launch
                        if (adb === current) {
                            adb = null
                            lastPort = 0
                            true
                        } else false
                    }
                    runCatching { current.close() }
                    if (!dropped) continue
                    state.value = St("connecting", "link dropped, retrying")
                } else {
                    if (!paired(ctx)) continue
                    state.value = St("connecting", "link dropped, retrying")
                }
                if (gen != myGen) return@launch
                if (adb != null) continue
                connect(ctx, 0)
                // A rejected key will not fix itself. Stop the auto retry and
                // wait for the user to pair again, instead of logging the
                // rejection every 15 seconds.
                if (gen != myGen) return@launch
                if (adb == null && state.value.note.contains("rejected the key")) return@launch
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
        if (!f.isFile || !f.canRead()) return null
        return runCatching {
            // dadb 1.2.10 saves this key in PEM armor, not as raw DER bytes.
            val pem = f.readText(Charsets.US_ASCII)
            val encoded = if (pem.contains("-----BEGIN PRIVATE KEY-----")) {
                require(pem.contains("-----END PRIVATE KEY-----")) { "private key PEM footer is missing" }
                val body = pem.substringAfter("-----BEGIN PRIVATE KEY-----")
                    .substringBefore("-----END PRIVATE KEY-----")
                    .filterNot { it.isWhitespace() }
                java.util.Base64.getDecoder().decode(body)
            } else {
                // Accept a raw PKCS#8 file too, in case an earlier app build created one.
                f.readBytes()
            }
            KeyFactory.getInstance("RSA")
                .generatePrivate(PKCS8EncodedKeySpec(encoded)) as RSAPrivateKey
        }.getOrNull()
    }

    /** The raw 524 byte rsa public key struct. Pairing base64-encodes it into the public key line. */
    private fun pubStruct(ctx: Context): ByteArray? = runCatching {
        val f = pubFile(ctx)
        if (!f.exists()) return null
        val text = f.readText().substringBefore(' ').trim()
        val raw = android.util.Base64.decode(text, android.util.Base64.DEFAULT)
        if (raw.size != 524) null else raw
    }.getOrNull()

    private fun newAdb(ctx: Context, port: Int, refused: MutableList<String>? = null): AdbLink? {
        val key = loadKey(ctx) ?: return null
        return try {
            AdbLink.connect("127.0.0.1", port, key.priv, key.pub, "goldeneyes", 1_500, 3_000)
        } catch (e: AdbLink.Refused) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (keyRejectPort != port || now - keyRejectAt > 60_000L) {
                keyRejectPort = port
                keyRejectAt = now
                Log.d("adb port $port rejected the key: ${e.cause?.message ?: e.message}")
            }
            refused?.add(e.message ?: "the headset rejected the key, pair again")
            // A saved port that rejects the key is stale. Drop it so the next
            // try asks the headset for its current port instead of this one.
            if (savedPort(ctx) == port) prefs(ctx).edit().remove("port").apply()
            null
        } catch (e: Exception) {
            Log.d("adb port $port: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    private fun loadKey(ctx: Context): Key? {
        val priv = privateKey(ctx) ?: return null
        val pub = pubStruct(ctx) ?: return null
        return Key(priv, pub)
    }

    /** The app's ADB private key, made first when it does not exist yet. */
    fun privateKeyFor(ctx: Context): RSAPrivateKey? {
        if (ensureKeys(ctx) != null) return null
        return privateKey(ctx)
    }

    /**
     * A wireless-debugging connect port speaks ADB over TLS: plain CNXN, STLS,
     * then TLS 1.3 with the paired key, then CNXN in the tunnel. Probe with
     * AdbLink, which does the whole exchange on every connection.
     */
    private fun looksLikeAdb(port: Int, key: Key): Boolean {
        if (port !in 1..65535) return false
        val candidate = runCatching {
            AdbLink.connect("127.0.0.1", port, key.priv, key.pub, "goldeneyes", 300, 700)
        }.getOrNull() ?: return false
        return try {
            alive(candidate)
        } finally {
            runCatching { candidate.close() }
        }
    }

    private fun isLocalAddress(addr: InetAddress?): Boolean {
        if (addr == null) return false
        if (addr.isLoopbackAddress || addr.isAnyLocalAddress) return true
        val raw = runCatching { addr.address }.getOrNull() ?: return false
        val direct = runCatching {
            val all = NetworkInterface.getNetworkInterfaces()
            while (all.hasMoreElements()) {
                val ni = all.nextElement()
                if (!ni.isUp) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a.address.contentEquals(raw)) return@runCatching true
                }
            }
            false
        }.getOrDefault(false)
        if (direct) return true
        return runCatching { NetworkInterface.getByInetAddress(addr) != null }.getOrDefault(false)
    }

    // NsdManager.resolveService is deprecated on 34+, but the replacement needs 34+.
    // Keeping the older call is what lets this work down to minSdk 29.
    @Suppress("DEPRECATION")
    private suspend fun portOf(ctx: Context, type: String, ms: Long): Int? =
        withContext(Dispatchers.IO) {
            if (ms <= 0L) return@withContext null
            val nsd = ctx.getSystemService(NsdManager::class.java) ?: return@withContext null
            val done = CompletableDeferred<Int?>()
            val resolving = AtomicBoolean(false)
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(t: String) {}

                override fun onServiceFound(info: NsdServiceInfo) {
                    if (!info.serviceType.trimEnd('.').equals(type.trimEnd('.'), ignoreCase = true) || done.isCompleted) return
                    if (!resolving.compareAndSet(false, true)) return
                    try {
                        nsd.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(i: NsdServiceInfo, e: Int) {
                                resolving.set(false)
                            }

                            override fun onServiceResolved(i: NsdServiceInfo) {
                                resolving.set(false)
                                val hosts = ArrayList<InetAddress>()
                                if (Build.VERSION.SDK_INT >= 34) {
                                    runCatching { hosts.addAll(i.hostAddresses) }
                                }
                                runCatching { i.host?.let { hosts.add(it) } }
                                val local = hosts.any { isLocalAddress(it) }
                                if (local && i.port in 1..65535 && !done.isCompleted) {
                                    done.complete(i.port)
                                }
                            }
                        })
                    } catch (_: Exception) {
                        resolving.set(false)
                    }
                }

                override fun onServiceLost(i: NsdServiceInfo) {}
                override fun onDiscoveryStopped(t: String) {}

                override fun onStartDiscoveryFailed(t: String, e: Int) {
                    if (!done.isCompleted) done.complete(null)
                }

                override fun onStopDiscoveryFailed(t: String, e: Int) {}
            }

            var discoveryStarted = false
            try {
                nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
                discoveryStarted = true
                withTimeoutOrNull(ms) { done.await() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } finally {
                if (discoveryStarted) {
                    runCatching { nsd.stopServiceDiscovery(listener) }
                }
            }
        }

    private suspend fun scan(key: Key, limit: Int, expectedGeneration: Int): List<Int> = withContext(Dispatchers.IO) {
        val out = ArrayList<Int>()
        var p = SCAN_FROM
        while (p < SCAN_TO && out.size < limit) {
            currentCoroutineContext().ensureActive()
            if (expectedGeneration != gen) break
            val batch = (p until minOf(p + SCAN_BATCH, SCAN_TO)).toList()
            val hits = batch.map { port -> async { if (looksLikeAdb(port, key)) port else null } }.awaitAll()
            for (h in hits) if (h != null && !out.contains(h)) out += h
            p += SCAN_BATCH
        }
        out
    }

    /**
     * Connects first and only then drops the old link, so a dead port does not
     * take a working one down with it.
     */
    private fun tryPort(ctx: Context, port: Int, expectedGeneration: Int, refused: MutableList<String>? = null): Boolean {
        if (port !in 1..65535) return false
        val fresh = newAdb(ctx, port, refused) ?: return false
        if (!alive(fresh)) {
            runCatching { fresh.close() }
            return false
        }
        val prev: AdbLink? = synchronized(connectionLock) {
            if (expectedGeneration != gen) {
                runCatching { fresh.close() }
                return false
            }
            val old = adb
            adb = fresh
            lastPort = port
            old
        }
        if (prev != null && prev !== fresh) runCatching { prev.close() }
        return true
    }

    /** One tap from the ui: connect with the saved key, pair first if there is none. */
    suspend fun arm(ctx: Context) {
        val keyErr = withContext(Dispatchers.IO) { ensureKeys(ctx) }
        if (keyErr != null) {
            state.value = St("idle", keyErr)
            return
        }
        connect(ctx, 0)
    }

    suspend fun pair(ctx: Context, code: String, manualPort: Int = 0, connectPort: Int = 0) {
        gate.withLock { pairLocked(ctx, code, manualPort, connectPort) }
    }

    private suspend fun pairLocked(ctx: Context, code: String, manualPort: Int, connectPort: Int) {
        val mine = gen
        withContext(Dispatchers.IO) {
            if (mine != gen) return@withContext
            state.value = St("pairing", "looking for the pairing port")
            if (manualPort != 0 && manualPort !in 1..65535) {
                state.value = St("idle", "invalid pairing port")
                return@withContext
            }
            if (connectPort != 0 && connectPort !in 1..65535) {
                state.value = St("idle", "invalid debug port")
                return@withContext
            }
            if (!code.trim().matches(Regex("[0-9]{6}"))) {
                state.value = St("idle", "the code must contain six digits")
                return@withContext
            }
            val keyErr = ensureKeys(ctx)
            if (keyErr != null) {
                Log.d(keyErr)
                state.value = St("idle", keyErr)
                return@withContext
            }
            if (mine != gen) return@withContext
            val key = loadKey(ctx)
            if (key == null) {
                state.value = St("idle", "the key file could not be read back")
                return@withContext
            }
            val port = if (manualPort > 0) manualPort else portOf(ctx, PAIR_TYPE, 15_000)
            if (port == null) {
                state.value = St("idle", "no pairing port found, type the port shown in the pair dialog")
                return@withContext
            }
            if (mine != gen) return@withContext
            // No liveness probe here. adbd takes one handshake at a time, and a
            // socket that connects and drops leaves the server waiting, so the
            // real attempt gets turned away.
            state.value = St("pairing", "pairing on port $port")
            val err = try {
                Pairing.pair("127.0.0.1", port, code.trim(), key.priv, key.pub, "goldeneyes")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "${e.javaClass.simpleName}: ${e.message}"
            }
            if (mine != gen) return@withContext
            if (err != null) {
                Log.d("pairing failed: $err")
                state.value = St("idle", "pairing failed: $err")
                return@withContext
            }
            prefs(ctx).edit().putBoolean("paired", true).apply()
            // the connect port is a different number from the pairing port. use the
            // one the user typed when there is one, or ask the headset for it.
            state.value = St("paired", if (connectPort > 0) "paired, connecting on port $connectPort" else "paired, finding the connect port")
            val next = if (connectPort > 0) connectPort else portOf(ctx, CONNECT_TYPE, 10_000)
            if (mine != gen) return@withContext
            delay(600)
            if (mine != gen) return@withContext
            connectLocked(ctx, next ?: 0)
            // The headset saves the new key just after the pairing dialog ends.
            // If the first connect fails, retry only the known debug port(s)
            // for a few seconds instead of a full scan every time. A wrong
            // typed port was already caught by connect(), which falls back to
            // network discovery and a scan.
            val cands = ArrayList<Int>()
            if (next != null && next > 0) cands += next
            val saved = savedPort(ctx)
            if (saved > 0 && !cands.contains(saved)) cands += saved
            var tries = 0
            while (cands.isNotEmpty() && !live() && mine == gen && tries < 5) {
                val before = state.value.note
                if (!before.contains("rejected the key") && !before.contains("no debug port answered")) break
                state.value = St("paired", "paired, waiting for the headset to save the key")
                delay(1_000)
                if (mine != gen) return@withContext
                if (live()) break
                val refused = ArrayList<String>()
                var ok = false
                for (p in cands) {
                    if (mine != gen) return@withContext
                    if (tryPort(ctx, p, mine, refused)) { ok = true; break }
                }
                if (ok) {
                    val p = lastPort
                    synchronized(connectionLock) {
                        if (mine == gen && adb != null) {
                            markPaired(ctx, p)
                            watch(ctx)
                            state.value = St("connected", "connected on port $p", connected = true)
                        }
                    }
                    break
                }
                val after = if (refused.isNotEmpty()) refused.last() else "no debug port answered, is wireless debugging on?"
                state.value = St("idle", after)
                tries++
            }
        }
    }

    suspend fun connect(ctx: Context, manualPort: Int = 0) {
        gate.withLock { connectLocked(ctx, manualPort) }
    }

    private suspend fun connectLocked(ctx: Context, manualPort: Int) {
        if (manualPort !in 0..65535) {
            state.value = St("idle", "invalid debug port")
            return
        }
        withContext(Dispatchers.IO) {
                val mine = gen
                val keyErr = ensureKeys(ctx)
                if (keyErr != null) {
                    state.value = St("idle", keyErr)
                    return@withContext
                }
                val key = loadKey(ctx)
                if (key == null) {
                    state.value = St("idle", "the saved ADB key could not be loaded")
                    return@withContext
                }
                val current = adb
                if (current != null && alive(current)) {
                    if (mine != gen) return@withContext
                    val p = lastPort
                    synchronized(connectionLock) {
                        if (mine != gen || adb !== current) return@withContext
                        if (p > 0) markPaired(ctx, p)
                        watch(ctx)
                        state.value = St("connected", "connected on port $p", connected = true)
                    }
                    return@withContext
                }
                state.value = St("connecting", "looking for the debug port")
                val refused = ArrayList<String>()
                fun markConnected(p: Int): Boolean {
                    synchronized(connectionLock) {
                        if (mine != gen || adb == null) return false
                        markPaired(ctx, p)
                        watch(ctx)
                        state.value = St("connected", "connected on port $p", connected = true)
                        return true
                    }
                }
                val saved = savedPort(ctx)
                // Try the ports we already know before waiting on network discovery.
                val order = ArrayList<Int>()
                if (manualPort > 0) order += manualPort
                if (saved > 0 && !order.contains(saved)) order += saved
                if (lastPort > 0 && !order.contains(lastPort)) order += lastPort
                val known = order.size
                for (p in order) {
                    if (mine != gen) return@withContext
                    state.value = St("connecting", "trying port $p")
                    if (tryPort(ctx, p, mine, refused) && markConnected(p)) return@withContext
                }
                if (mine != gen) return@withContext
                portOf(ctx, CONNECT_TYPE, 8_000)?.let { if (!order.contains(it)) order += it }
                if (mine != gen) return@withContext
                for (p in order.drop(known)) {
                    if (mine != gen) return@withContext
                    state.value = St("connecting", "trying port $p")
                    if (tryPort(ctx, p, mine, refused) && markConnected(p)) return@withContext
                }
                if (mine != gen) return@withContext
                state.value = St("connecting", "scanning ports")
                val scanned = withTimeoutOrNull(SCAN_TIMEOUT_MS) { scan(key, 4, mine) } ?: emptyList()
                for (p in scanned) {
                    if (mine != gen) return@withContext
                    state.value = St("connecting", "trying port $p")
                    if (tryPort(ctx, p, mine, refused) && markConnected(p)) return@withContext
                }
                if (mine != gen) return@withContext
                val hadPort = lastPort
                val stale: AdbLink? = synchronized(connectionLock) {
                    if (mine != gen) return@withContext
                    val old = adb
                    adb = null
                    lastPort = 0
                    old
                }
                if (stale != null) runCatching { stale.close() }
                if (refused.isNotEmpty()) {
                    state.value = St("idle", refused.last())
                } else if (!paired(ctx)) {
                    state.value = St("idle", "no debug port answered, pair first or turn wireless debugging on")
                } else if (saved > 0 || hadPort > 0) {
                    state.value = St("idle", "no debug port answered, turn wireless debugging back on")
                } else {
                    state.value = St("idle", "no debug port answered, is wireless debugging on?")
                }
        }
    }

    fun validPackageName(pkg: String): Boolean =
        pkg.length in 1..255 && pkg.matches(
            Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")
        )

    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun validRemotePath(path: String): Boolean {
        if (path.length !in 2..3500 || !path.startsWith('/') || path.endsWith('/')) return false
        if (path.any { it.code < 0x20 || it.code == 0x7f }) return false
        val segments = path.split('/')
        return segments.drop(1).all { it.isNotEmpty() && it != "." && it != ".." }
    }

    /** Run a remote command and fail on a non-zero shell exit status. */
    private fun shellChecked(d: AdbLink, command: String): String {
        val response = d.shell(command)
        if (response.exitCode != 0) {
            val detail = (response.output + response.errorOutput).trim().take(240)
            throw IOException("remote command failed (${response.exitCode})${if (detail.isEmpty()) "" else ": $detail"}")
        }
        return response.output
    }

    private fun localSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun remoteSha256(d: AdbLink, pathQ: String): String {
        val output = shellChecked(d, "sha256sum $pathQ").trim()
        val hash = output.substringBefore(' ').trim().lowercase()
        if (!hash.matches(Regex("[0-9a-f]{64}"))) {
            throw IOException("remote SHA-256 output was invalid")
        }
        return hash
    }

    suspend fun exec(cmd: String): String = withContext(Dispatchers.IO) {
        val d = adb ?: return@withContext ""
        runCatching { d.shell(cmd).output }.getOrDefault("")
    }

    data class ShellResult(val code: Int, val out: String, val err: String)

    /** Runs cmd through the wireless shell with its exit code and error text, or null when not linked. */
    suspend fun execResult(cmd: String, timeoutMs: Long = 60_000): ShellResult? = withContext(Dispatchers.IO) {
        val d = adb ?: return@withContext null
        val r = runCatching { d.shell(cmd, timeoutMs) }.getOrNull() ?: return@withContext null
        ShellResult(r.exitCode, r.output, r.errorOutput)
    }

    /** Opens a raw shell stream for interactive commands or a long running reader, or null when not linked. */
    internal fun rawShell(cmd: String = ""): AdbLink.RawShell? = runCatching { adb?.rawShell(cmd) }.getOrNull()

    /** Pushes to a temporary path, verifies SHA-256, then atomically renames. */
    suspend fun pushFile(local: File, remote: String): String = withContext(Dispatchers.IO) {
        val d = adb ?: return@withContext "not connected"
        if (!local.isFile || !local.canRead()) return@withContext "local file is missing or unreadable"
        if (!validRemotePath(remote)) return@withContext "invalid remote path"

        val expectedLength = local.length()
        val expectedHash = try {
            localSha256(local)
        } catch (e: Exception) {
            return@withContext "could not read local file: ${e.message ?: "unknown error"}"
        }
        val staging = "$remote.ge-upload-${System.nanoTime()}"
        val stagingQ = shellQuote(staging)
        val remoteQ = shellQuote(remote)
        try {
            val parent = remote.substringBeforeLast('/', "")
            shellChecked(d, "mkdir -p ${shellQuote(parent.ifEmpty { "/" })}")
            runCatching { d.shell("rm -f $stagingQ") }

            d.push(local, staging)

            if (local.length() != expectedLength || localSha256(local) != expectedHash) {
                throw IOException("local file changed during transfer")
            }
            val stagedLength = shellChecked(d, "wc -c < $stagingQ").trim().toLongOrNull()
                ?: throw IOException("could not read staged file size")
            if (stagedLength != expectedLength) {
                throw IOException("push short: $stagedLength of $expectedLength bytes")
            }
            val stagedHash = remoteSha256(d, stagingQ)
            if (stagedHash != expectedHash) throw IOException("staged file SHA-256 does not match")

            shellChecked(d, "mv -f $stagingQ $remoteQ")
            val finalLength = shellChecked(d, "wc -c < $remoteQ").trim().toLongOrNull()
                ?: throw IOException("could not read final file size")
            if (finalLength != expectedLength) {
                throw IOException("final file size mismatch: expected $expectedLength, found $finalLength")
            }
            val finalHash = remoteSha256(d, remoteQ)
            if (finalHash != expectedHash) throw IOException("final file SHA-256 does not match")
            "pushed $expectedLength bytes (SHA-256 verified)"
        } catch (e: CancellationException) {
            runCatching { d.shell("rm -f $stagingQ") }
            throw e
        } catch (e: Exception) {
            runCatching { d.shell("rm -f $stagingQ") }
            "push failed: ${e.javaClass.simpleName}: ${e.message ?: "unknown error"}"
        }
    }

    private suspend fun pushBase64(d: AdbLink, bytes: ByteArray, remote: String): String {
        if (!validRemotePath(remote)) return "invalid remote path"
        val partPath = "$remote.ge-part-${System.nanoTime()}"
        val nextPath = "$remote.ge-next-${System.nanoTime()}"
        val partQ = shellQuote(partPath)
        val nextQ = shellQuote(nextPath)
        val remoteQ = shellQuote(remote)
        val expectedHash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        val encoded = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        return try {
            val parent = remote.substringBeforeLast('/', "")
            shellChecked(d, "mkdir -p ${shellQuote(parent.ifEmpty { "/" })}")
            shellChecked(d, "rm -f $partQ $nextQ")
            // This also creates the input file for an empty payload.
            shellChecked(d, ": > $partQ")
            var offset = 0
            while (offset < encoded.length) {
                currentCoroutineContext().ensureActive()
                val chunk = encoded.substring(offset, minOf(offset + 8000, encoded.length))
                // Base64 alphabet contains no shell metacharacters.
                shellChecked(d, "printf %s '$chunk' >> $partQ")
                offset += chunk.length
            }
            shellChecked(d, "base64 -d $partQ > $nextQ")
            val stagedSize = shellChecked(d, "wc -c < $nextQ").trim().toLongOrNull()
                ?: throw IOException("could not read staged file size")
            if (stagedSize != bytes.size.toLong()) {
                throw IOException("push short: $stagedSize of ${bytes.size} bytes")
            }
            val stagedHash = remoteSha256(d, nextQ)
            if (stagedHash != expectedHash) throw IOException("staged file SHA-256 does not match")
            shellChecked(d, "mv -f $nextQ $remoteQ")
            val finalSize = shellChecked(d, "wc -c < $remoteQ").trim().toLongOrNull()
                ?: throw IOException("could not read final file size")
            if (finalSize != bytes.size.toLong()) {
                throw IOException("final file size mismatch: expected ${bytes.size}, found $finalSize")
            }
            val finalHash = remoteSha256(d, remoteQ)
            if (finalHash != expectedHash) throw IOException("final file SHA-256 does not match")
            shellChecked(d, "rm -f $partQ $nextQ")
            "pushed ${bytes.size} bytes (SHA-256 verified)"
        } catch (e: CancellationException) {
            runCatching { d.shell("rm -f $partQ $nextQ") }
            throw e
        } catch (e: Exception) {
            runCatching { d.shell("rm -f $partQ $nextQ") }
            "push failed: ${e.javaClass.simpleName}: ${e.message ?: "unknown error"}"
        }
    }

    suspend fun pushText(remote: String, text: String): String = withContext(Dispatchers.IO) {
        val d = adb ?: return@withContext "not connected"
        if (!validRemotePath(remote)) return@withContext "invalid remote path"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val tmp = runCatching { File.createTempFile("ge_", ".txt") }.getOrElse {
            return@withContext "temporary file failed: ${it.message ?: "unknown error"}"
        }
        try {
            tmp.writeBytes(bytes)
            val direct = pushFile(tmp, remote)
            if (direct.startsWith("pushed ")) return@withContext direct
            pushBase64(d, bytes, remote)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "text push failed: ${e.javaClass.simpleName}: ${e.message ?: "unknown error"}"
        } finally {
            runCatching { tmp.delete() }
        }
    }
}
