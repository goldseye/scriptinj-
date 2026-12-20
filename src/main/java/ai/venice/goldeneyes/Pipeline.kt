package ai.venice.goldeneyes

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import com.android.apksig.KeyConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.util.zip.ZipFile

private const val GADGET = "unityext"
private const val GADGET_FILE = "lib/arm64-v8a/lib$GADGET.so"
private const val CFG_FILE = "lib/arm64-v8a/lib$GADGET.config.so"
private const val SCRIPT_FILE = "lib/arm64-v8a/libhook.so"
private const val MAX_APK = 2147483647L
private const val MIN_SDK = 29
private val DEX_NAME = Regex("classes\\d*\\.dex")

// ------------------------------------------------------------------ save
// Writes into the public Download folder. The bytes have to go into the stream
// the resolver hands back; the row is dropped again if the write fails so no
// empty apk is left behind.
private fun saveToDownloads(ctx: Context, name: String, from: File) {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: error("could not reach the download folder")
    try {
        val sink = ctx.contentResolver.openOutputStream(uri)
            ?: error("could not open the download folder")
        sink.use { o -> from.inputStream().use { i -> i.copyTo(o) } }
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        if (ctx.contentResolver.update(uri, done, null, null) <= 0) {
            error("could not finish saving the game file")
        }
    } catch (t: Throwable) {
        runCatching { ctx.contentResolver.delete(uri, null, null) }
        throw t
    }
}


// ------------------------------------------------------------------ pipeline
// channelFlow lets the installer send notes from its own IO context without
// tripping the flow context check.
fun pipeline(ctx: Context, o: Options): Flow<Progress> = channelFlow {
    val pkg = o.target.pkg
    if (!Wireless.validPackageName(pkg)) throw IllegalStateException("invalid package name")
    val src = File(o.target.apk)
    val work = File(ctx.cacheDir, "ge-run-${System.nanoTime()}")
    work.mkdirs()
    try {
        send(Progress(Stage.PREPARE, 0.02f, "reading ${o.target.label}"))
        if (!src.canRead()) throw IllegalStateException("the game file cannot be read. is the game still installed?")
        if (src.length() > MAX_APK) throw IllegalStateException("this game is too large to patch.")

        // an earlier run leaves its copy behind, and the cache is not cleaned for us.
        // Each run works in its own directory, so only old leftovers are removed.
        runCatching {
            File(ctx.cacheDir, "ge").deleteRecursively()
            val cutoff = System.currentTimeMillis() - 60 * 60 * 1000L
            ctx.cacheDir.listFiles { f ->
                f.isDirectory && f.name.startsWith("ge-run-") && f.lastModified() < cutoff
            }?.forEach { it.deleteRecursively() }
        }

        val srcPatched = runCatching {
            ZipFile(src).use { z -> z.getEntry(GADGET_FILE) != null || z.getEntry(SCRIPT_FILE) != null }
        }.getOrDefault(false)
        val cachedCert = runCatching { certFile(ctx, pkg).readText() }.getOrNull()?.let { hexToBytes(it) }
        // The original certificate lives in the store-signed apk. When the source
        // is already a patched copy, take it from the cache or from the guard
        // embedded in that copy, so every game keeps its original signature.
        val orig = if (srcPatched) cachedCert ?: embeddedStoreCert(src)
        else originalCert(src) ?: cachedCert
        if (orig == null) {
            send(Progress(Stage.PREPARE, 0.04f, "original game signature not found; some game checks may fail"))
        } else {
            if (cachedCert == null || !orig.contentEquals(cachedCert)) {
                runCatching { certFile(ctx, pkg).writeText(orig.joinToString("") { "%02x".format(it) }) }
            }
            send(Progress(Stage.PREPARE, 0.05f, "kept the game's original signature"))
        }
        if (patchedInstalled(ctx, pkg)) {
            send(Progress(Stage.PREPARE, 0.06f, "the installed copy is already patched, rebuilding anyway"))
        }

        val manifest = File(work, "AndroidManifest.in.xml")
        val dexIn = ArrayList<Pair<String, File>>()
        val dump = File(work, "in")
        dump.mkdirs()
        var metaPlatform = false
        ZipFile(src).use { z ->
            val entries = z.entries()
            while (entries.hasMoreElements()) {
                currentCoroutineContext().ensureActive()
                val e = entries.nextElement()
                val n = e.name
                if (n == "AndroidManifest.xml") {
                    z.getInputStream(e).use { i -> manifest.outputStream().use { w -> i.copyTo(w) } }
                } else if (!e.isDirectory && DEX_NAME.matches(n)) {
                    val f = File(dump, n)
                    z.getInputStream(e).use { i -> f.outputStream().use { w -> i.copyTo(w) } }
                    dexIn += n to f
                } else if (n.endsWith("/libovrplatformloader.so")) {
                    metaPlatform = true
                }
            }
        }
        if (metaPlatform) {
            Log.d("$pkg uses the Meta platform SDK; in-app signature checks get the original signature, Meta server checks can still refuse a patched copy")
            send(Progress(Stage.PREPARE, 0.06f, "note: Meta app; local game checks see the original signature, Meta sign-in may still refuse"))
        }
        if (!manifest.exists()) throw IllegalStateException("this game file is missing required information.")

        send(Progress(Stage.MANIFEST, 0.10f, "preparing the game copy"))
        val patched = Axml.patch(manifest.readBytes())
        patched.notes.forEach { Log.d("manifest note: $it") }
        if (!patched.ok) {
            throw IllegalStateException("the game copy could not be prepared: ${patched.notes.lastOrNull() ?: "no reason given"}")
        }
        val manifestOut = File(work, "AndroidManifest.out.xml")
        manifestOut.writeBytes(patched.bytes)

        send(Progress(Stage.DEX, 0.14f, "preparing the game files"))
        val dexOut = HashMap<String, File>()
        val allSupers = Dex.superMap(dexIn.map { it.second })
        var hits = 0
        var talsecOff = 0
        dexIn.forEachIndexed { idx, pair ->
            currentCoroutineContext().ensureActive()
            val name = pair.first
            val f = pair.second
            val outF = File(work, "dex-$idx.bin")
            val st = Dex.injectLoad(f, outF, GADGET, allSupers)
            if (st.loaderHits > 0 || st.talsecOff > 0) dexOut[name] = outF
            hits += st.loaderHits
            talsecOff += st.talsecOff
            val step = 0.14f + 0.10f * (idx + 1).toFloat() / dexIn.size.coerceAtLeast(1).toFloat()
            send(Progress(Stage.DEX, step, "preparing game files (${idx + 1} of ${dexIn.size})"))
        }
        if (hits == 0) throw IllegalStateException("the mod loader could not be added to this game.")
        if (talsecOff > 0) {
            Log.d("turned off $talsecOff Talsec start method(s)")
            send(Progress(Stage.DEX, 0.25f, "turned off a game safety check"))
        }

        // Native dll mods: each picked file goes into the apk as a library, so
        // the installer extracts it where the guard can load it at start-up.
        val modFiles = ArrayList<Pair<String, File>>()
        val usedMods = HashSet<String>()
        for (raw in o.mods) {
            if (raw.contains('/') || raw.contains('\\') || raw.startsWith(".")) {
                throw IllegalStateException("this dll mod has an invalid name: $raw")
            }
            val mf = File(Mods.dir(ctx), raw)
            if (!mf.isFile) throw IllegalStateException("the picked dll mod $raw cannot be found. pick it again on the DLL mods screen.")
            if (!Mods.isElf(mf)) throw IllegalStateException("$raw is not a Quest mod. pick a .dll or .so file made for Quest.")
            if (mf.length() > Mods.MAX_BYTES) throw IllegalStateException("$raw is too large. the limit is 128 MB.")
            val base = Mods.libName(raw)
            var lib = base
            var n = 2
            while (!usedMods.add(lib)) {
                lib = "${base}_$n"
                n++
            }
            modFiles += lib to mf
        }
        send(
            Progress(
                Stage.LIB, 0.28f,
                if (modFiles.isEmpty()) "adding the mod loader" else "adding the mod loader and ${modFiles.size} dll mods"
            )
        )
        val libDir = File(work, "lib")
        libDir.mkdirs()
        val gadget = File(libDir, "lib$GADGET.so")
        val asset = runCatching { ctx.assets.open("unityext.so") }.getOrElse {
            throw IllegalStateException("this app is missing a file it needs to load mods. reinstall Goldeneyes.")
        }
        asset.use { i -> gadget.outputStream().use { w -> i.copyTo(w) } }
        val cfg = File(libDir, "lib$GADGET.config.so")
        cfg.writeText(
            "{\"interaction\":{\"type\":\"script\",\"path\":\"libhook.so\",\"on_change\":\"reload\"}," +
                "\"runtime\":{\"type\":\"qjs\"}}"
        )
        // Generate the signing identity before writing the guard so the
        // signature probe in the guard knows the certificate the patched copy
        // will actually be signed with.
        val signer = Signer(ctx)
        val triple = signer.identity(orig?.let { certSubject(it) })
        val priv = triple.first
        val certBytes = triple.second
        val pub = triple.third
        if (orig != null && !orig.contentEquals(certBytes)) {
            Log.d("in-app signature checks will answer with the original signature")
        }
        val body = guardPrelude(
            ctx,
            guardScript(pkg, certBytes, o.delay, o.stealth, true, orig, modFiles.map { it.first }),
            o.script,
            native = o.mods.isNotEmpty()
        )
        val script = File(libDir, "libhook.so")
        script.writeText(withJavaBridge(ctx, body))

        send(Progress(Stage.BUILD, 0.40f, "rebuilding the game copy"))
        val built = File(work, "built.apk")
        val modByEntry = HashMap<String, File>()
        for ((lib, mf) in modFiles) modByEntry["lib/arm64-v8a/lib$lib.so"] = mf
        val addedMods = HashSet<String>()
        val zw = ZipWriter(built)
        var hadGadget = false
        var hadCfg = false
        var hadScript = false
        try {
            ZipFile(src).use { z ->
                val entries = z.entries()
                while (entries.hasMoreElements()) {
                    currentCoroutineContext().ensureActive()
                    val e = entries.nextElement()
                    val name = e.name
                    when {
                        name == "AndroidManifest.xml" -> zw.addFile(name, manifestOut, false)
                        dexOut.containsKey(name) -> zw.addFile(name, dexOut.getValue(name), false)
                        modByEntry.containsKey(name) -> { addedMods += name; zw.addFile(name, modByEntry.getValue(name), true, 4096) }
                        name.startsWith("lib/arm64-v8a/libgemod_") && name.endsWith(".so") -> {}
                        name == GADGET_FILE -> { hadGadget = true; zw.addFile(name, gadget, true, 4096) }
                        name == CFG_FILE -> { hadCfg = true; zw.addFile(name, cfg, true, 4096) }
                        name == SCRIPT_FILE -> { hadScript = true; zw.addFile(name, script, true, 4096) }
                        isSignatureFile(name) -> {}
                        e.isDirectory -> zw.add(name, ByteArray(0), true)
                        else -> {
                            val tmp = File(work, "entry.bin")
                            z.getInputStream(e).use { i -> tmp.outputStream().use { w -> i.copyTo(w) } }
                            val stored = e.method == java.util.zip.ZipEntry.STORED
                            val align = when {
                                stored && name == "resources.arsc" -> 4
                                stored && name.startsWith("lib/") && name.endsWith(".so") -> 4096
                                else -> 0
                            }
                            zw.addFile(name, tmp, stored, align)
                            tmp.delete()
                        }
                    }
                }
            }
            // The game normally has none of these entries. Add the missing
            // ones, otherwise the rebuilt apk calls a library it does not hold.
            if (!hadGadget) zw.addFile(GADGET_FILE, gadget, true, 4096)
            if (!hadCfg) zw.addFile(CFG_FILE, cfg, true, 4096)
            if (!hadScript) zw.addFile(SCRIPT_FILE, script, true, 4096)
            for ((name, mf) in modByEntry) if (name !in addedMods) zw.addFile(name, mf, true, 4096)
            zw.finish()
        } finally {
            zw.close()
        }

        currentCoroutineContext().ensureActive()
        send(Progress(Stage.SIGN, 0.62f, "signing"))
        val cert = signer.certOf(certBytes)
        val signed = File(work, "signed.apk")
        val okSign = runCatching {
            val sc = ApkSigner.SignerConfig.Builder("CERT", KeyConfig.Jca(priv), listOf(cert)).build()
            ApkSigner.Builder(listOf(sc))
                .setInputApk(built)
                .setOutputApk(signed)
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(false)
                .setMinSdkVersion(MIN_SDK)
                .setCreatedBy("1.0 (Android)")
                .build()
                .sign()
        }.isSuccess
        if (!okSign) {
            send(Progress(Stage.SIGN, 0.66f, "using the backup signing method"))
            built.copyTo(signed, overwrite = true)
            V2.sign(signed, priv, certBytes, pub)
        }

        send(Progress(Stage.VERIFY, 0.72f, "checking the patched copy"))
        val check = ApkVerifier.Builder(signed).setMinCheckedPlatformVersion(MIN_SDK).build().verify()
        if (!check.isVerified) {
            throw IllegalStateException("the new game copy failed the check: ${check.errors.firstOrNull() ?: "no reason given"}")
        }

        currentCoroutineContext().ensureActive()
        send(Progress(Stage.SAVE, 0.80f, "saving"))
        val name = "ge-$pkg-${System.currentTimeMillis() / 1000}.apk"
        val kept = File(ctx.cacheDir, name)
        signed.copyTo(kept, overwrite = true)
        var downloadFail: String? = null
        runCatching { saveToDownloads(ctx, name, kept) }
            .onSuccess {
                // Only remove older cache copies after a new Downloads copy exists.
                runCatching {
                    ctx.cacheDir.listFiles { f ->
                        f.isFile && f.name.startsWith("ge-") && f.name.endsWith(".apk") && f.name != name
                    }?.forEach { it.delete() }
                }
                send(Progress(Stage.SAVE, 0.86f, "saved to Downloads"))
            }
            .onFailure {
                downloadFail = it.message ?: "no reason given"
                Log.d("download copy failed: $downloadFail")
                send(Progress(Stage.SAVE, 0.86f, "download save failed: $downloadFail"))
            }

        val fail = downloadFail
        val metaNote =
            if (metaPlatform) " (note: Meta app; local game checks see the original signature, but Meta sign-in and online checks can still refuse a patched copy; keep the store copy for online play)" else ""
        if (!o.install) {
            val doneNote = if (fail == null) "done, saved to Downloads$metaNote"
            else "built, but the Downloads copy failed: $fail$metaNote"
            send(Progress(Stage.DONE, 1f, doneNote, fail == null))
        } else {
            send(Progress(Stage.SAVE, 0.90f, "deleting the old copy first"))
            val res = Installer.install(ctx, kept, pkg) { msg ->
                send(Progress(Stage.SAVE, 0.92f, msg))
            }
            Log.d(res)
            val saved = if (fail == null) "" else " (the Downloads copy failed: $fail)"
            val doneNote = when (res) {
                Installer.OK -> "done, the patched copy is installed$saved$metaNote"
                Installer.HANDOFF -> "done, the system installer is open: tap install to finish$saved$metaNote"
                else -> "built, but the install failed: $res$saved$metaNote"
            }
            send(Progress(Stage.DONE, 1f, doneNote, res == Installer.OK || res == Installer.HANDOFF))
        }
    } finally {
        work.deleteRecursively()
    }
}.flowOn(Dispatchers.IO)

