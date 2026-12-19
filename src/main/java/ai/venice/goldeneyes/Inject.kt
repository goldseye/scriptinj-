@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package ai.venice.goldeneyes

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private fun apkOf(ctx: Context, pkg: String): String = runCatching {
    ctx.packageManager.getApplicationInfo(pkg, 0).sourceDir ?: ""
}.getOrDefault("")

/**
 * Manual inject. Attaches to any running process, joins the picked scripts
 * into one payload with one guard, and can watch the process and attach again
 * when the game restarts or the injector stops.
 */
@Composable
fun QuickInject(ctx: Context, apps: List<Target>?, initialScript: String? = null, hideRoot: Boolean = false, onOpenRoot: () -> Unit = {}, onBack: () -> Unit) {
    val pal = LocalPal.current
    val fire = LocalSound.current
    val link by Wireless.state.collectAsState()
    val root by Root.status.collectAsState()
    val scope = rememberCoroutineScope()
    val targetSrc = rememberFieldSound()
    var target by remember { mutableStateOf("") }
    var chosen by remember {
        mutableStateOf(
            if (!initialScript.isNullOrBlank() && File(presetDir(ctx), initialScript).isFile) listOf(initialScript)
            else emptyList()
        )
    }
    var chosenMods by remember { mutableStateOf(emptyList<String>()) }
    var auto by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var patching by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("pick a game or type a package, process name or pid") }
    var lastPid by remember { mutableStateOf("") }
    var watchJob by remember { mutableStateOf<Job?>(null) }
    val lock = remember { Mutex() }
    val presets = presetDir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".js") }
        ?.sortedBy { it.name.lowercase() } ?: emptyList()
    val dlls = Mods.list(ctx).map { it.name }

    suspend fun resolvePid(): String {
        val raw = target.trim()
        if (raw.isEmpty()) return ""
        if (raw.all { it in '0'..'9' }) return if (Runtime.pidAlive(raw)) raw else ""
        if (Wireless.validPackageName(raw)) return Runtime.pidOf(raw)
        return Runtime.pidOfName(raw)
    }

    fun chainBody(): String? {
        val names = chosen
        if (names.isEmpty()) return null
        val parts = ArrayList<String>()
        for (n in names) {
            val f = File(presetDir(ctx), n)
            if (!f.isFile) continue
            val text = runCatching { f.readText() }.getOrNull() ?: return null
            if (text.isNotBlank()) parts += "// ---- $n ----\n" + text
        }
        if (parts.isEmpty()) return null
        return parts.joinToString("\n\n")
    }

    suspend fun guardedBody(): String? {
        val body = chainBody() ?: return null
        val raw = target.trim()
        val pkgName = if (Wireless.validPackageName(raw)) raw else "manual"
        val apk = if (pkgName == "manual") "" else apkOf(ctx, pkgName)
        val delayMs = Prefs.delay(ctx)
        val depth = Prefs.stealth(ctx)
        val base = withContext(Dispatchers.IO) {
            if (pkgName == "manual") {
                guardScript(pkgName, ByteArray(0), delayMs, depth, false) + "\n" + tomahawkBypass(ctx) + "\n" + body
            } else {
                guardFor(ctx, pkgName, apk, body, delayMs, depth, false)
            }
        }
        return withJavaBridge(ctx, base)
    }

    suspend fun doAttach(pid: String): String = lock.withLock {
        val body = guardedBody() ?: return@withLock "pick at least one script with code"
        val armed = Runtime.ensure(ctx)
        if (!armed.startsWith("ready")) return@withLock armed
        val out = Runtime.attach(pid, body)
        runCatching {
            LastRun.save(
                ctx, "inject",
                target.trim() + if (chosen.isNotEmpty()) "  ·  " + chosen.joinToString(" + ") else "",
                out.startsWith("attached"), out
            )
        }
        out
    }

    fun resolveTarget(): Target? {
        val raw = target.trim()
        if (!Wireless.validPackageName(raw)) return null
        apps?.firstOrNull { it.pkg == raw }?.let { return it }
        return runCatching {
            val ai = ctx.packageManager.getApplicationInfo(raw, 0)
            val apk = ai.sourceDir ?: return@runCatching null
            val label = runCatching { ctx.packageManager.getApplicationLabel(ai).toString() }.getOrDefault(raw)
            Target(raw, label, apk)
        }.getOrNull()
    }

    fun stopWatch() {
        watchJob?.cancel()
        watchJob = null
        auto = false
    }

    fun toggleAuto() {
        if (auto) {
            stopWatch()
            status = "auto is off"
            failed = false
            return
        }
        if (Root.status.value != Root.St.READY) {
            failed = true
            status = when (Root.status.value) {
                Root.St.DENIED -> "auto: root denied; allow this app in your root manager"
                Root.St.ABSENT -> "auto: no root; live attach needs root (use build patched copy)"
                else -> "auto: root is not ready yet"
            }
            fire(SoundKind.BAD)
            return
        }
        auto = true
        failed = false
        status = "auto is on, waiting for the target"
        watchJob = scope.launch {
            val why = withContext(Dispatchers.IO) { Runtime.prepare(ctx) }
            if (why != null) {
                failed = true
                status = "auto: $why"
                auto = false
                watchJob = null
                fire(SoundKind.BAD)
                return@launch
            }
            var fails = 0
            while (isActive) {
                delay(1200)
                try {
                    val raw = target.trim()
                    if (raw.isEmpty() || chosen.isEmpty()) {
                        failed = false
                        lastPid = ""
                        status = "auto: waiting for a target and a script"
                        continue
                    }
                    val pid = resolvePid()
                    if (pid.isBlank()) {
                        failed = false
                        lastPid = ""
                        status = "auto: waiting for $raw"
                        continue
                    }
                    if (pid == lastPid && Runtime.injectorAlive()) continue
                    val res = doAttach(pid)
                    // Auto may have been switched off while the attach was running.
                    if (!isActive || !auto) break
                    val ok = res.startsWith("attached")
                    lastPid = if (ok) pid else ""
                    if (ok) fails = 0 else fails++
                    failed = !ok
                    if (!ok && fails >= 2) {
                        status = "auto stopped: $res"
                        fire(SoundKind.BAD)
                        auto = false
                        watchJob = null
                        break
                    }
                    status = "auto: $res"
                    fire(if (ok) SoundKind.OK else SoundKind.BAD)
                    if (!ok) delay(3000)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    failed = true
                    status = "auto: ${e.message ?: e.javaClass.simpleName}"
                    fire(SoundKind.BAD)
                    delay(3000)
                }
            }
        }
    }

    // No-root path: embed the guard and the chosen scripts into a copy of the
    // installed apk and hand it to the system installer. No helper is needed.
    fun patchOnce() {
        if (busy) return
        if (auto) stopWatch()
        busy = true
        scope.launch {
            patching = true
            try {
                val body = chainBody() ?: ""
                if (body.isBlank() && chosenMods.isEmpty()) {
                    failed = true
                    status = "pick at least one script with code or a dll mod"
                    fire(SoundKind.BAD)
                    return@launch
                }
                val t = resolveTarget()
                if (t == null) {
                    failed = true
                    status = "type an installed package name first"
                    fire(SoundKind.BAD)
                    return@launch
                }
                for (m in chosenMods) {
                    if (!File(Mods.dir(ctx), m).isFile) {
                        failed = true
                        status = "the picked dll $m is missing, pick it again"
                        fire(SoundKind.BAD)
                        return@launch
                    }
                }
                failed = false
                status = "patch: preparing ${t.label}"
                var doneNote = ""
                pipeline(ctx, Options(t, body, Prefs.stealth(ctx), Prefs.delay(ctx), true, chosenMods)).collect { p ->
                    if (p.note.isNotBlank()) status = "patch: ${p.note}"
                    if (p.stage == Stage.DONE) doneNote = p.note
                }
                val ok = doneNote.startsWith("done")
                failed = !ok
                status = "patch: ${doneNote.ifBlank { "finished" }}"
                LastRun.save(ctx, "patch", t.label, ok, status + if (chosen.isNotEmpty()) "  ·  " + chosen.joinToString(" + ") else "")
                fire(if (ok) SoundKind.OK else SoundKind.BAD)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failed = true
                status = "patch: ${e.message ?: e.javaClass.simpleName}"
                fire(SoundKind.BAD)
            } finally {
                patching = false
                busy = false
            }
        }
    }

    fun injectOnce() {
        if (busy) return
        if (auto) stopWatch()
        busy = true
        scope.launch {
            try {
                val raw = target.trim()
                if (raw.isEmpty()) {
                    failed = true
                    status = "type a package, process name or pid"
                    fire(SoundKind.BAD)
                    return@launch
                }
                if (chainBody() == null) {
                    failed = true
                    status = "pick at least one script with code"
                    fire(SoundKind.BAD)
                    return@launch
                }
                val why = withContext(Dispatchers.IO) { Runtime.prepare(ctx) }
                if (why != null) {
                    failed = true
                    status = why
                    fire(SoundKind.BAD)
                    return@launch
                }
                val pid = resolvePid()
                if (pid.isBlank()) {
                    failed = true
                    status = "$raw is not running (or build a patched copy)"
                    fire(SoundKind.BAD)
                    return@launch
                }
                val res = doAttach(pid)
                val ok = res.startsWith("attached")
                failed = !ok
                lastPid = if (ok) pid else ""
                status = res
                fire(if (ok) SoundKind.OK else SoundKind.BAD)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failed = true
                status = e.message ?: e.javaClass.simpleName
                fire(SoundKind.BAD)
            } finally {
                busy = false
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { watchJob?.cancel() }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(pal.panel)
                    .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .tap(SoundKind.CLOSE) { onBack() }
            ) { Text("back", color = pal.muted, fontSize = 11.sp) }
            Spacer(Modifier.width(10.dp))
            Text("inject", color = pal.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            val upNow = root == Root.St.READY || link.connected
            PulseDot(upNow, pal.gold, if (root == Root.St.DENIED) pal.bad else pal.muted)
            Spacer(Modifier.width(6.dp))
            Text(
                when {
                    root == Root.St.READY -> "root ready"
                    link.connected -> "linked"
                    root == Root.St.DENIED -> "root denied"
                    root == Root.St.ABSENT -> "no root"
                    else -> "checking"
                },
                color = if (upNow) pal.gold else pal.muted,
                fontSize = 10.sp
            )
        }

        Spacer(Modifier.height(12.dp))
        if (!hideRoot) {
            RootBanner(root, {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { Root.check(ctx) }.getOrDefault(false) }
                    if (ok) {
                        failed = false
                        status = "root ready, pick a target and a script"
                        fire(SoundKind.OK)
                    } else {
                        failed = true
                        status = when (Root.status.value) {
                            Root.St.READY -> "app root is off; open the root headset page and tap turn on app root"
                            Root.St.DENIED -> "root was denied; allow this app in your root manager"
                            else -> "no root found; patch a game works without root"
                        }
                        fire(SoundKind.BAD)
                    }
                }
            }, onOpenRoot, rootOffByUser = root == Root.St.READY && !Root.ready() && TempRoot.stoppedByUser(ctx))
            Spacer(Modifier.height(12.dp))
        }
        Text("inject into a running app", color = pal.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "pick a game below or type a package, process name or pid. live attach needs root; build patched copy works with no root and no helper.",
            color = pal.muted,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = target,
            onValueChange = { v ->
                target = v.filter { c -> c.isLetterOrDigit() || c in "._:@-" }.take(128)
                lastPid = ""
            },
            label = { Text("package, process or pid", color = pal.muted, fontSize = 11.sp) },
            singleLine = true,
            interactionSource = targetSrc,
            modifier = Modifier.fillMaxWidth(),
            textStyle = TextStyle(color = pal.ink, fontSize = 13.sp),
            colors = fieldColors(pal)
        )

        if (!apps.isNullOrEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("games on this device", color = pal.muted, fontSize = 10.sp)
            Spacer(Modifier.height(5.dp))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                apps.forEach { t ->
                    val on = target == t.pkg
                    Pill(
                        t.label,
                        on,
                        onClick = {
                            target = t.pkg
                            lastPid = ""
                        },
                        modifier = Modifier.widthIn(max = 240.dp),
                        sound = SoundKind.CLICK
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("scripts", color = pal.muted, fontSize = 11.sp)
            Spacer(Modifier.width(6.dp))
            Text("tap in the order they should run", color = pal.muted, fontSize = 10.sp)
        }
        Spacer(Modifier.height(6.dp))
        if (presets.isEmpty()) {
            Text("no scripts yet, add one on the scripts screen", color = pal.muted, fontSize = 11.sp)
        } else {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                presets.forEach { f ->
                    val idx = chosen.indexOf(f.name)
                    val on = idx >= 0
                    Pill(
                        if (on) "${idx + 1}. ${f.name}" else f.name,
                        on,
                        onClick = {
                            chosen = if (on) chosen - f.name else chosen + f.name
                            lastPid = ""
                        },
                        modifier = Modifier.widthIn(max = 240.dp)
                    )
                }
            }
        }

        if (dlls.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("dll mods", color = pal.muted, fontSize = 11.sp)
                Spacer(Modifier.width(6.dp))
                Text("load at game start in a patched copy", color = pal.muted, fontSize = 10.sp)
            }
            Spacer(Modifier.height(6.dp))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                dlls.forEach { n ->
                    val idx = chosenMods.indexOf(n)
                    val on = idx >= 0
                    Pill(
                        if (on) "${idx + 1}. $n" else n,
                        on,
                        onClick = { chosenMods = if (on) chosenMods - n else chosenMods + n },
                        modifier = Modifier.widthIn(max = 240.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(pal.gold)
                    .padding(horizontal = 16.dp, vertical = 11.dp)
                    .tap(SoundKind.OK) { injectOnce() }
            ) {
                Text(
                    if (busy && !patching) "injecting" else "inject",
                    color = pal.bg,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (auto) pal.gold else pal.panel)
                    .border(1.dp, if (auto) pal.gold else pal.line, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 11.dp)
                    .tap(SoundKind.TOGGLE) { toggleAuto() }
            ) {
                Text(
                    if (auto) "auto on" else "auto off",
                    color = if (auto) pal.bg else pal.ink,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(pal.panel)
                    .border(1.dp, pal.line, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 11.dp)
                    .tap(SoundKind.CLOSE) {
                        stopWatch()
                        scope.launch {
                            lock.withLock { runCatching { Runtime.detach() } }
                            lastPid = ""
                            status = "script stopped"
                            failed = false
                        }
                    }
            ) { Text("stop", color = pal.muted, fontSize = 11.sp) }
        }

        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(pal.panel)
                .border(1.dp, pal.line, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .tap(SoundKind.CLICK) { patchOnce() }
        ) {
            Text(
                if (patching) "building patched copy..." else "build patched copy (no root)",
                color = if (busy) pal.muted else pal.ink,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(Modifier.height(10.dp))
        val edge by animateColorAsState(if (failed) pal.bad else pal.line, tween(200), label = "statusedge")
        val ink by animateColorAsState(if (failed) pal.bad else pal.ink, tween(200), label = "statusink")
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(11.dp))
                .background(pal.panel)
                .border(1.dp, edge, RoundedCornerShape(11.dp))
                .padding(11.dp)
        ) { Text(status, color = ink, fontSize = 11.sp) }

        Spacer(Modifier.height(10.dp))
        Text(
            "auto checks the target about once a second and attaches again when the game restarts or the injector stops. " +
                "picked scripts join into one payload with one guard. build patched copy needs a package name and installs a " +
                "new signed copy with the guard and scripts inside, so it works without root.",
            color = pal.muted,
            fontSize = 10.sp
        )
        Spacer(Modifier.height(20.dp))
    }
}
