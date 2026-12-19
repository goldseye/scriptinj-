package ai.venice.goldeneyes

import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

object Log {
    private val _l = MutableStateFlow<List<String>>(emptyList())
    val lines = _l
    @Synchronized fun d(m: String) { _l.value = (_l.value + m).takeLast(300) }
    @Synchronized fun clear() { _l.value = emptyList() }
}

/** The result of the last patch, spawn, inject, live or root run. It survives screen changes and app restarts. */
object LastRun {
    data class Item(val kind: String, val title: String, val ok: Boolean, val msg: String, val at: Long)
    private const val PREFS = "ge_last_run"

    fun save(ctx: Context, kind: String, title: String, ok: Boolean, msg: String): Item {
        val item = Item(kind, title.trim().take(120), ok, msg.trim().take(600), System.currentTimeMillis())
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("kind", item.kind)
            .putString("title", item.title)
            .putBoolean("ok", item.ok)
            .putString("msg", item.msg)
            .putLong("at", item.at)
            .apply()
        return item
    }

    fun load(ctx: Context): Item? {
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val kind = p.getString("kind", null) ?: return null
        val at = p.getLong("at", 0L)
        if (at <= 0L) return null
        return Item(
            kind, p.getString("title", "") ?: "", p.getBoolean("ok", false),
            p.getString("msg", "") ?: "", at
        )
    }

    fun label(kind: String): String = when (kind) {
        "patch" -> "patch"
        "spawn" -> "spawn"
        "inject" -> "inject"
        "live" -> "live"
        "root" -> "root"
        else -> kind
    }

    fun ago(now: Long, at: Long): String {
        val d = (now - at).coerceAtLeast(0L) / 1000L
        return when {
            d < 60 -> "just now"
            d < 3600 -> "${d / 60}m ago"
            d < 86400 -> "${d / 3600}h ago"
            else -> "${d / 86400}d ago"
        }
    }
}

data class Target(val pkg: String, val label: String, val apk: String)
data class Options(val target: Target, val script: String, val stealth: Int, val delay: Int, val install: Boolean = true, val mods: List<String> = emptyList())

enum class Stage(val label: String) {
    PREPARE("reading the apk"),
    MANIFEST("patching manifest"),
    DEX("injecting the loader"),
    LIB("embedding the gadget"),
    BUILD("rebuilding the apk"),
    SIGN("signing"),
    VERIFY("checking the signature"),
    SAVE("saving"),
    DONE("done")
}

data class Progress(val stage: Stage, val fraction: Float, val note: String = "")

fun hexToBytes(h: String): ByteArray? {
    val s = h.trim()
    if (s.isEmpty() || s.length % 2 != 0 || !s.matches(Regex("[0-9a-fA-F]+"))) return null
    return runCatching { s.chunked(2).map { c -> c.toInt(16).toByte() }.toByteArray() }.getOrNull()
}

fun certFile(ctx: Context, pkg: String): File = File(ctx.filesDir, "origcert-$pkg.hex")

// The anti-ban layer, loaded before every guarded script (live attach, spawn,
// inject and patched copies). It is a no-op when a shipped script already
// carries the same layer, because both share the __GE_ANTIBAN global.
// Guard-only payloads without a script do not load it.
fun antiBanLayer(ctx: Context): String =
    runCatching { ctx.assets.open("antiban.js").use { it.readBytes().toString(Charsets.UTF_8) } }.getOrDefault("")

// The Tomahawk anti-cheat bypass, loaded on top of the guard for every
// guarded script (live attach, spawn, inject and patched copies). It is a
// no-op when the guard already installed the same bypass.
fun tomahawkBypass(ctx: Context): String =
    runCatching { ctx.assets.open("presets/tomahawk.js").use { it.readBytes().toString(Charsets.UTF_8) } }.getOrDefault("")

// Puts the anti-ban layer in front of a bare script payload, such as a live swap.
fun antiBanWrap(ctx: Context, script: String): String {
    val antiban = antiBanLayer(ctx)
    return if (antiban.isBlank()) script else antiban + "\n" + script
}

// Joins the guarded payload in order: guard, anti-ban, Tomahawk, script.
// A guard-only payload (empty script or extras = false) carries only the
// hiding guard: stock game launches must not load anti-cheat or mod layers.
fun guardPrelude(ctx: Context, guard: String, script: String, extras: Boolean = true): String {
    val withExtras = extras && script.isNotBlank()
    val antiban = if (withExtras) antiBanLayer(ctx) else ""
    val bypass = if (withExtras) tomahawkBypass(ctx) else ""
    return guard + "\n" +
        (if (antiban.isNotBlank()) antiban + "\n" else "") +
        (if (bypass.isNotBlank()) bypass + "\n" else "") +
        script
}

// Adds the hiding guard to every script. The store certificate is optional:
// it is read from the game's apk the first time it is needed and cached, and
// only the signature probe uses it. Missing certificate never drops hiding.
fun guardFor(ctx: Context, pkg: String, apk: String, script: String, delay: Int, stealth: Int = 1, fullJava: Boolean = true, extras: Boolean = true): String {
    val cached = runCatching { certFile(ctx, pkg).readText() }.getOrNull()?.let { hexToBytes(it) }
    val found = cached ?: runCatching {
        if (apk.isBlank()) null else originalCert(File(apk))
    }.getOrNull()?.also { c ->
        runCatching { certFile(ctx, pkg).writeText(c.joinToString("") { "%02x".format(it) }) }
    } ?: runCatching {
        File(ctx.filesDir, "origcert.hex").readText()
    }.getOrNull()?.let { hexToBytes(it) }
    return guardPrelude(ctx, guardScript(pkg, found ?: ByteArray(0), delay, stealth, fullJava, found), script, extras)
}

// True when the installed copy is signed with our generated key.
fun patchedInstalled(ctx: Context, pkg: String): Boolean = runCatching {
    val want = runCatching { File(ctx.filesDir, "ge.crt").readBytes() }.getOrNull()
        ?: return@runCatching false
    val si = ctx.packageManager
        .getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
        ?: return@runCatching false
    val got = ArrayList<ByteArray>()
    if (si.hasMultipleSigners()) {
        si.apkContentsSigners?.forEach { got += it.toByteArray() }
    } else {
        si.signingCertificateHistory?.forEach { got += it.toByteArray() }
    }
    got.any { it.contentEquals(want) }
}.getOrDefault(false)

// ------------------------------------------------------------------ activity
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Runtime.restore(this)
        TempRoot.restore(this)
        runCatching { StockGuard.restore(this) }
        runCatching { AdbMenu.restore(this) }
        if (AdbMenu.enabled) runCatching { AdbMenuService.start(this) }
        runCatching { seedPresets(this) }
        setContent { App(this) }
    }
}
