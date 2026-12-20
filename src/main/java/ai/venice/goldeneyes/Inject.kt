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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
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
 * Mods a game that is already open. The page finds running games, picks the
 * mod built for that game, and attaches with one tap. The cleanup service
 * stops the mods when the game closes.
 */
@Composable
fun QuickInject(ctx: Context, apps: List<Target>?, initialScript: String? = null, hideRoot: Boolean = false, onOpenRoot: () -> Unit = {}, onBack: () -> Unit) {
    val pal = LocalPal.current
    val fire = LocalSound.current
    val link by Wireless.state.collectAsState()
    val root by Root.status.collectAsState()
    val scope = rememberCoroutineScope()
    val targetSrc = rememberFieldSound()
    val defaultScript = remember { Prefs.defaultScript(ctx) }
    var target by remember { mutableStateOf("") }
    var chosen by remember {
        mutableStateOf(
            when {
                !initialScript.isNullOrBlank() && File(presetDir(ctx), initialScript).isFile -> listOf(initialScript)
                else -> emptyList()
            }
        )
    }
    var modsTouched by remember { mutableStateOf(!initialScript.isNullOrBlank()) }
    var chosenMods by remember { mutableStateOf(emptyList<String>()) }
    var auto by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var patching by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Start your game, then tap Add mods to running game.") }
    var lastPid by remember { mutableStateOf("") }
    var injectedPkg by remember { mutableStateOf("") }
    var running by remember { mutableStateOf<List<Target>?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var showOther by remember { mutableStateOf(false) }
    var showMods by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var watchJob by remember { mutableStateOf<Job?>(null) }
    val lock = remember { Mutex() }
    val presets = presetDir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".js") }
        ?.sortedBy { it.name.lowercase() } ?: emptyList()
    val dlls = Mods.list(ctx).map { it.name }

    fun gameName(): String {
        val raw = target.trim()
        running?.firstOrNull { it.pkg == raw }?.let { return it.label }
        apps?.firstOrNull { it.pkg == raw }?.let { return it.label }
        return raw.ifBlank { "the game" }
    }

    fun chooseGameMods(t: Target?) {
        if (t == null || modsTouched) return
        val seed = gameModFor(ctx, t.pkg, t.label)
        // Only a generic menu may be used for a game without its own preset.
        // Never inject another game's script just because it is the default.
        val generic = defaultScript == "goldeneyes.js" || defaultScript == "menu.js"
        val pick = if (seed != null) listOf(seed) else {
            if (generic && File(presetDir(ctx), defaultScript).isFile) listOf(defaultScript) else emptyList()
        }
        if (chosen != pick) {
            chosen = pick
            status = when {
                seed != null -> "Picked ${modName(seed)} for ${t.label}."
                pick.isNotEmpty() -> "Picked ${modName(pick.first())} for ${t.label}."
                else -> "No mod is built for ${t.label} yet. Tap Change mods to pick one."
            }
        }
        failed = false
    }

    suspend fun scanRunning() {
        scanning = true
        val list = withContext(Dispatchers.IO) {
            if (Root.ready()) runCatching { Runtime.prepare(ctx) }
            runCatching { listRunningTargets(ctx) }.getOrDefault(emptyList())
        }
        running = list
        scanning = false
        if (target.isBlank() && list.isNotEmpty()) {
            target = list.first().pkg
            lastPid = ""
        }
        chooseGameMods(list.firstOrNull { it.pkg == target })
    }

    LaunchedEffect(Unit) { scanRunning() }

    // Null means the shell did not answer, so the poll keeps trying.
    suspend fun pkgRunning(pkg: String): Boolean? {
        val out = withContext(Dispatchers.IO) {
            runCatching { Runtime.shell("pidof '" + pkg + "' 2>/dev/null; echo END") }.getOrDefault("")
        }
        val lines = out.lines().map { it.trim() }
        if (lines.none { it == "END" }) return null
        return lines.any { it.isNotEmpty() && it != "END" && it.all { c -> c in '0'..'9' } }
    }

    LaunchedEffect(injectedPkg) {
        val pkg = injectedPkg
        if (pkg.isBlank()) return@LaunchedEffect
        while (isActive) {
            delay(1500)
            val alive = pkgRunning(pkg) ?: continue
            if (!alive) {
                if (injectedPkg == pkg) {
                    injectedPkg = ""
                    lastPid = ""
                    status = "The game closed. All mods stopped, so you can start another game safely."
                    failed = false
                }
                break
            }
        }
    }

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
                guardPrelude(ctx, guardScript(pkgName, ByteArray(0), delayMs, depth, false), body)
            } else {
                guardFor(ctx, pkgName, apk, body, delayMs, depth, false)
            }
        }
        return withJavaBridge(ctx, base)
    }

    suspend fun doAttach(pid: String): String = lock.withLock {
        status = "Preparing the hiding guard for ${gameName()}..."
        failed = false
        val body = guardedBody()
        if (body == null) {
            failed = true
            status = "Pick at least one mod."
            return@withLock "Pick at least one mod."
        }
        status = "Checking the mod loader..."
        val armed = Runtime.ensure(ctx)
        if (!armed.startsWith("ready")) {
            failed = true
            status = "Could not add mods: $armed"
            return@withLock armed
        }
        status = "Attaching mods to ${gameName()}..."
        val rawTarget = target.trim()
        val attachPkg = if (Wireless.validPackageName(rawTarget)) rawTarget else ""
        val out = Runtime.attach(pid, body, protectStockGuard = true, pkg = attachPkg)
        val ok = out.startsWith("attached")
        if (ok) {
            val raw = target.trim()
            if (Wireless.validPackageName(raw)) injectedPkg = raw
        }
        runCatching {
            LastRun.save(
                ctx, "inject",
                gameName() + if (chosen.isNotEmpty()) "  ·  " + chosen.joinToString(" + ") else "",
                ok, out
            )
        }
        out
    }

    fun resolveTarget(): Target? {
        val raw = target.trim()
        if (!Wireless.validPackageName(raw)) return null
        apps?.firstOrNull { it.pkg == raw }?.let { return it }
        running?.firstOrNull { it.pkg == raw }?.let { return it }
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
            status = "Keep mods on is off."
            failed = false
            return
        }
        if (Root.status.value != Root.St.READY) {
            failed = true
            status = when (Root.status.value) {
                Root.St.DENIED -> "Root was denied. Allow Goldeneyes in your root app, then try again."
                Root.St.ABSENT -> "Keep mods on needs root. Start the game and tap Add mods instead, or build a patched copy."
                else -> "Root is not ready yet. Wait a moment and try again."
            }
            fire(SoundKind.BAD)
            return
        }
        auto = true
        failed = false
        status = "Keep mods on is waiting for your game."
        watchJob = scope.launch {
            val why = withContext(Dispatchers.IO) { Runtime.prepare(ctx) }
            if (why != null) {
                failed = true
                status = "Keep mods on could not start: $why"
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
                        status = "Keep mods on is waiting for a game and a mod."
                        continue
                    }
                    if (Wireless.validPackageName(raw)) {
                        val vis = withContext(Dispatchers.IO) { visiblePackages() }
                        if (vis.isEmpty()) {
                            failed = false
                            status = "Keep mods on is waiting for the screen."
                            continue
                        }
                        // Another app or game took the screen. Stop here so
                        // cleanup can end this session and the next game is safe.
                        val other = vis.firstOrNull { it != ctx.packageName && it != raw && !isShellPkg(it) }
                        if (other != null) {
                            auto = false
                            watchJob = null
                            lastPid = ""
                            injectedPkg = ""
                            failed = false
                            status = "Keep mods on stopped because another app or game opened. Tap Add mods when you are back in your game."
                            break
                        }
                        // The game is in the background (for example the headset
                        // home screen). Do not attach again until it is back.
                        if (raw !in vis && vis.any { it != ctx.packageName }) {
                            failed = false
                            lastPid = ""
                            status = "Keep mods on is waiting for ${gameName()} to come back on screen."
                            continue
                        }
                    }
                    val pid = resolvePid()
                    if (pid.isBlank()) {
                        failed = false
                        lastPid = ""
                        status = "Keep mods on is waiting for ${gameName()} to start."
                        continue
                    }
                    if (pid == lastPid && Runtime.injectorPidForPid(pid).isNotBlank()) continue
                    val res = doAttach(pid)
                    // Keep mods on may have been switched off while the attach was running.
                    if (!isActive || !auto) break
                    val ok = res.startsWith("attached")
                    lastPid = if (ok) pid else ""
                    if (ok) fails = 0 else fails++
                    failed = !ok
                    if (!ok && fails >= 2) {
                        status = "Keep mods on stopped: $res"
                        fire(SoundKind.BAD)
                        auto = false
                        watchJob = null
                        break
                    }
                    status = if (ok) "Mods are on ${gameName()}. They stay on when the game restarts." else res
                    fire(if (ok) SoundKind.OK else SoundKind.BAD)
                    if (!ok) delay(3000)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    failed = true
                    status = "Keep mods on: ${e.message ?: e.javaClass.simpleName}"
                    fire(SoundKind.BAD)
                    delay(3000)
                }
            }
        }
    }

    // No-root path: embed the guard and the chosen mods into a copy of the
    // installed game and hand it to the system installer. No helper is needed.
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
                    status = "Pick at least one mod or DLL mod first."
                    fire(SoundKind.BAD)
                    return@launch
                }
                val t = resolveTarget()
                if (t == null) {
                    failed = true
                    status = "Pick the game from the list first. A patched copy needs the installed game."
                    fire(SoundKind.BAD)
                    return@launch
                }
                for (m in chosenMods) {
                    if (!File(Mods.dir(ctx), m).isFile) {
                        failed = true
                        status = "The DLL mod $m is missing. Pick it again."
                        fire(SoundKind.BAD)
                        return@launch
                    }
                }
                failed = false
                status = "Building a modded copy of ${t.label}..."
                var doneNote = ""
                var ok = false
                pipeline(ctx, Options(t, body, Prefs.stealth(ctx), Prefs.delay(ctx), true, chosenMods)).collect { p ->
                    if (p.note.isNotBlank()) status = p.note
                    if (p.stage == Stage.DONE) { doneNote = p.note; ok = p.ok == true }
                }
                failed = !ok
                status = doneNote.ifBlank { if (ok) "Done. ${t.label} now has a modded copy." else "Could not build the copy: no reason given" }
                val extra = (chosen + chosenMods).joinToString(" + ")
                LastRun.save(ctx, "patch", t.label, ok, doneNote + if (extra.isNotEmpty()) "  ·  $extra" else "")
                fire(if (ok) SoundKind.OK else SoundKind.BAD)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failed = true
                status = "Could not build the copy: ${e.message ?: e.javaClass.simpleName}"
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
                    status = "Pick your game first."
                    fire(SoundKind.BAD)
                    return@launch
                }
                if (chainBody() == null) {
                    failed = true
                    status = "Pick at least one mod first."
                    fire(SoundKind.BAD)
                    return@launch
                }
                status = "Checking root access..."
                failed = false
                val why = withContext(Dispatchers.IO) { Runtime.prepare(ctx) }
                if (why != null) {
                    failed = true
                    status = "Root is not ready: $why"
                    fire(SoundKind.BAD)
                    return@launch
                }
                status = "Looking for ${gameName()}..."
                val pid = resolvePid()
                if (pid.isBlank()) {
                    failed = true
                    status = "${gameName()} is not running. Start the game, then tap Scan again."
                    fire(SoundKind.BAD)
                    return@launch
                }
                val name = gameName()
                val res = doAttach(pid)
                val ok = res.startsWith("attached")
                failed = !ok
                lastPid = if (ok) pid else ""
                status = if (ok) "Mods are on $name. Close the game to stop them." else "Could not add mods: $res"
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
            ) { Text("‹ back", color = pal.muted, fontSize = 11.sp) }
            Spacer(Modifier.width(10.dp))
            Text("Mod a running game", color = pal.ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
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
                        status = "Root is ready. Pick your game and tap Add mods."
                        fire(SoundKind.OK)
                    } else {
                        failed = true
                        status = when (Root.status.value) {
                            Root.St.READY -> "App root is off. Open Root and tap Turn on app root."
                            Root.St.DENIED -> "Root was denied. Allow Goldeneyes in your root app."
                            else -> "No root found. You can still build a patched copy under More options."
                        }
                        fire(SoundKind.BAD)
                    }
                }
            }, onOpenRoot, rootOffByUser = root == Root.St.READY && !Root.ready() && TempRoot.stoppedByUser(ctx))
            Spacer(Modifier.height(12.dp))
        }

        Text(
            "Start your game first. Goldeneyes finds the open game, picks the mod made for that game, adds it, and stops it when you close the game.",
            color = pal.muted,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        Spacer(Modifier.height(14.dp))

        // Step 1: game
        Text("1. Pick your game", color = pal.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        when {
            scanning && running == null -> Text("Looking for open games...", color = pal.muted, fontSize = 11.sp)
            running.isNullOrEmpty() -> Note("No game is open right now. Start your game, then tap Scan again.")
            else -> {
                Text("Open games", color = pal.muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    running!!.forEach { t ->
                        Pill(
                            t.label,
                            target == t.pkg,
                            onClick = {
                                target = t.pkg
                                lastPid = ""
                                failed = false
                                modsTouched = false
                                chooseGameMods(t)
                            },
                            modifier = Modifier.widthIn(max = 240.dp),
                            sound = SoundKind.CLICK
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Pill(if (scanning) "Scanning..." else "Scan again", false) {
                if (!scanning && !busy) scope.launch { scanRunning() }
            }
            if (!apps.isNullOrEmpty()) {
                Pill(if (showOther) "Hide other games" else "Other games", showOther) { showOther = !showOther }
            }
        }
        if (showOther && !apps.isNullOrEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("All games on this headset", color = pal.muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
            Spacer(Modifier.height(6.dp))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                apps.forEach { t ->
                    Pill(
                        t.label,
                        target == t.pkg,
                        onClick = {
                            target = t.pkg
                            lastPid = ""
                            failed = false
                            modsTouched = false
                            chooseGameMods(t)
                        },
                        modifier = Modifier.widthIn(max = 240.dp),
                        sound = SoundKind.CLICK
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Step 2: mods
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("2. Pick your mods", color = pal.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Pill(if (showMods) "Done" else "Change mods", showMods) { showMods = !showMods }
        }
        Spacer(Modifier.height(6.dp))
        if (chosen.isEmpty()) {
            Text("No mods picked yet. Tap Change mods to pick one.", color = pal.bad, fontSize = 11.sp)
        } else {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                chosen.forEachIndexed { i, n ->
                    Pill(
                        (if (chosen.size > 1) "${i + 1}. " else "") + modName(n),
                        true,
                        onClick = { chosen = chosen - n; modsTouched = true },
                        modifier = Modifier.widthIn(max = 240.dp)
                    )
                }
            }
            if (!showMods) {
                Spacer(Modifier.height(4.dp))
                Text("Tap a mod to remove it.", color = pal.muted, fontSize = 10.sp)
            }
        }
        if (showMods) {
            Spacer(Modifier.height(8.dp))
            if (presets.isEmpty()) {
                Text("No mods yet. Add one on the Mods page.", color = pal.muted, fontSize = 11.sp)
            } else {
                Text("Tap mods in the order they should run. The mod built for this game is picked for you.", color = pal.muted, fontSize = 10.sp)
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    presets.forEach { f ->
                        val idx = chosen.indexOf(f.name)
                        val on = idx >= 0
                        Pill(
                            if (on) "${idx + 1}. ${modName(f.name)}" else modName(f.name),
                            on,
                            onClick = {
                                chosen = if (on) chosen - f.name else chosen + f.name
                                lastPid = ""
                                modsTouched = true
                            },
                            modifier = Modifier.widthIn(max = 240.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (busy) pal.line else pal.gold)
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .tap(SoundKind.OK) { injectOnce() }
        ) {
            Text(
                when {
                    busy && !patching -> "Adding mods..."
                    else -> "3. Add mods to running game"
                },
                color = if (busy) pal.muted else pal.bg,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (auto) pal.gold else pal.panel)
                    .border(1.dp, if (auto) pal.gold else pal.line, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .tap(SoundKind.TOGGLE) { toggleAuto() }
            ) {
                Text(
                    if (auto) "Keep mods on: ON" else "Keep mods on",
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
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .tap(SoundKind.CLOSE) {
                        stopWatch()
                        injectedPkg = ""
                        scope.launch {
                            lock.withLock { runCatching { Runtime.detach() } }
                            lastPid = ""
                            status = "All mods stopped."
                            failed = false
                        }
                    }
            ) { Text("Stop mods", color = pal.muted, fontSize = 11.sp) }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            "Keep mods on adds them again if the game restarts. Stop mods removes them right now. Closing the game always stops them.",
            color = pal.muted,
            fontSize = 10.sp,
            lineHeight = 15.sp
        )

        Spacer(Modifier.height(12.dp))
        val edge by animateColorAsState(if (failed) pal.bad else pal.line, tween(200), label = "statusedge")
        val ink by animateColorAsState(if (failed) pal.bad else pal.ink, tween(200), label = "statusink")
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(11.dp))
                .background(pal.panel)
                .border(1.dp, edge, RoundedCornerShape(11.dp))
                .padding(12.dp)
        ) {
            Column {
                if (busy) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(3.dp)),
                        color = pal.gold,
                        trackColor = pal.line
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Text(status, color = ink, fontSize = 12.sp, lineHeight = 17.sp)
                if (injectedPkg.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text("When you close the game, Goldeneyes stops all mods for you.", color = pal.muted, fontSize = 10.sp)
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Pill(if (showMore) "Hide more options" else "More options", showMore) { showMore = !showMore }
        if (showMore) {
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = target,
                onValueChange = { v ->
                    target = v.filter { c -> c.isLetterOrDigit() || c in "._:@-" }.take(128)
                    lastPid = ""
                },
                label = { Text("Game package, process or pid (advanced)", color = pal.muted, fontSize = 11.sp) },
                singleLine = true,
                interactionSource = targetSrc,
                modifier = Modifier.fillMaxWidth(),
                textStyle = TextStyle(color = pal.ink, fontSize = 13.sp),
                colors = fieldColors(pal)
            )
            Spacer(Modifier.height(5.dp))
            Text("Most people do not need this. Pick the game from the list above.", color = pal.muted, fontSize = 10.sp)

            if (dlls.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text("DLL mods (patched games only)", color = pal.muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(5.dp))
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

            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(pal.panel)
                    .border(1.dp, pal.line, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .tap(SoundKind.CLICK) { patchOnce() }
            ) {
                Text(
                    if (patching) "Building modded copy..." else "Build modded copy (no root needed)",
                    color = if (busy) pal.muted else pal.ink,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(5.dp))
            Text(
                "Builds and installs a separate copy of the game with your mods inside. It works without root. The game can be closed while it builds.",
                color = pal.muted,
                fontSize = 10.sp,
                lineHeight = 15.sp
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Adding mods to a running game needs root. Mods from one game stop on their own when that game closes or another app takes over the screen.",
                color = pal.muted,
                fontSize = 10.sp,
                lineHeight = 15.sp
            )
        }
        Spacer(Modifier.height(20.dp))
    }
}
