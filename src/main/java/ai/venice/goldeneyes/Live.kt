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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Stock-game mode: nothing is patched, the injector is attached to the running
// process instead. With root this needs no wireless debugging link.
@Composable
fun Stock(ctx: Context, apps: List<Target>?, error: String = "", hideRoot: Boolean = false, onOpenRoot: () -> Unit = {}, onBack: () -> Unit) {
    var status by remember { mutableStateOf("Pick a game to open, then tap a mod to send it.") }
    var failed by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Target?>(null) }
    var runningPkg by remember { mutableStateOf<String?>(null) }
    var arming by remember { mutableStateOf(false) }
    var launching by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    var patching by remember { mutableStateOf(false) }
    var lastBody by remember { mutableStateOf("") }
    var lastPreset by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val fire = LocalSound.current
    val pal = LocalPal.current
    val link by Wireless.state.collectAsState()
    val root by Root.status.collectAsState()

    // read inline, not remembered, so a preset dropped into the folder shows up
    // on the next redraw
    val presets = presetDir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".js") }
        ?.sortedBy { it.name.lowercase() } ?: emptyList()

    fun rootWhy(): String = when (Root.status.value) {
        Root.St.READY -> "App root is off. Open the root page and tap Turn on app root, then try again."
        Root.St.DENIED -> "Root was denied. Allow Goldeneyes in your root app, then try again."
        Root.St.ABSENT -> "No root found. Adding mods to a running game needs root. Mod a game works without root."
        else -> "Root is not ready yet. Try again in a moment."
    }

    // Says why adding mods cannot run without root, and what else can be tried.
    fun rootMessage(): String = when (Root.status.value) {
        Root.St.READY -> "App root is off. Open the root page and tap Turn on app root, then try again."
        Root.St.DENIED -> "Root was denied. Allow Goldeneyes in your root app, then try again, or pair wireless debugging with the chain link icon at the top."
        Root.St.UNKNOWN -> "Root is not ready yet. Try again in a moment, or pair wireless debugging with the chain link icon at the top."
        else -> "Wireless debugging is not linked. Tap the chain link icon at the top to pair it, or tap Build modded copy (no root needed)."
    }

    fun grant() {
        if (arming) return
        arming = true
        failed = false
        status = "Checking root access..."
        scope.launch {
            try {
                val ok = withContext(Dispatchers.IO) { runCatching { Root.check(ctx) }.getOrDefault(false) }
                if (ok) {
                    failed = false
                    status = "Root is ready."
                    fire(SoundKind.OK)
                } else {
                    failed = true
                    status = rootWhy()
                    fire(SoundKind.BAD)
                }
            } finally {
                arming = false
            }
        }
    }

    suspend fun up() {
        arming = true
        failed = false
        try {
            if (Root.status.value != Root.St.READY) {
                status = "Checking your connection. Allow Goldeneyes if a root prompt appears."
                val ok = withContext(Dispatchers.IO) { runCatching { Root.check(ctx) }.getOrDefault(false) }
                if (!ok) {
                    val live = withContext(Dispatchers.IO) { runCatching { Runtime.wirelessOnly(ctx) }.getOrDefault(false) }
                    if (live) {
                        failed = false
                        status = "Wireless debugging is linked. Pick a modded game and a mod, or build a modded copy below."
                        fire(SoundKind.OK)
                    } else {
                        failed = true
                        status = rootWhy()
                        fire(SoundKind.BAD)
                    }
                    return
                }
            }
            status = "Checking root access..."
            val res = Runtime.ensure(ctx)
            if (res.startsWith("ready")) {
                failed = false
                status = "Ready. Pick a game below."
                fire(SoundKind.OK)
            } else {
                failed = true
                status = res
                fire(SoundKind.BAD)
            }
        } finally {
            arming = false
        }
    }

    suspend fun open(t: Target) {
        if (launching != null) return
        launching = t.pkg
        failed = false
        runningPkg = null
        try {
            // Open the game first with its own launcher entry. That needs no root
            // or wireless shell, so a root problem cannot stop the game opening.
            status = "Opening ${t.label}..."
            val launched = Runtime.launch(t.pkg)
            Log.d("launch said: ${launched.take(160)}")
            val launchOk = launched.startsWith("started")
            if (!launchOk) {
                failed = true
                status = "Could not open ${t.label}: ${launched.take(160)}"
                fire(SoundKind.BAD)
                return
            }
            if (Root.status.value == Root.St.READY) {
                val why = withContext(Dispatchers.IO) { Runtime.prepare(ctx) }
                if (why != null) {
                    failed = true
                    status = "${t.label} was opened, but mods cannot be added: $why"
                    fire(SoundKind.BAD)
                    return
                }
            } else {
                val live = withContext(Dispatchers.IO) { runCatching { Runtime.wirelessOnly(ctx) }.getOrDefault(false) }
                if (!live) {
                    failed = true
                    status = "${t.label} was opened. Mods need root or wireless debugging: " + rootMessage()
                    fire(SoundKind.BAD)
                    return
                }
            }
            var pid = ""
            var n = 0
            while (n < 40 && pid.isBlank()) {
                delay(500)
                pid = Runtime.pidOf(t.pkg)
                n++
            }
            if (pid.isBlank()) {
                failed = true
                status = "The game did not open. Try again."
                fire(SoundKind.BAD)
                return
            }
            runningPkg = t.pkg
            failed = false
            status = "${t.label} is open. Tap a mod to send it."
            fire(SoundKind.OK)
        } finally {
            launching = null
        }
    }

    suspend fun send(body: String) {
        if (sending) return
        sending = true
        try {
            val t = picked
            if (t == null) {
                failed = true
                status = "Pick a game first."
                fire(SoundKind.BAD)
                return
            }
            if (Root.status.value != Root.St.READY) {
                val live = withContext(Dispatchers.IO) { runCatching { Runtime.wirelessOnly(ctx) }.getOrDefault(false) }
                if (!live) {
                    failed = true
                    status = "root is not ready. " + rootMessage()
                    fire(SoundKind.BAD)
                    return
                }
                val patched = withContext(Dispatchers.IO) { runCatching { patchedInstalled(ctx, t.pkg) }.getOrDefault(false) }
                if (!patched) {
                    failed = true
                    status = "${t.label} needs a modded copy first. Tap Build modded copy below, then try again."
                    fire(SoundKind.BAD)
                    return
                }
                status = "Sending " + (if (lastPreset.isNotBlank()) modName(lastPreset) else "the mod") + " to ${t.label}..."
                val res = withContext(Dispatchers.IO) {
                    Runtime.pushLive(ctx, t.pkg, antiBanWrap(ctx, body))
                }
                failed = !res.startsWith("sent")
                if (!failed) {
                    val pid = runCatching { Runtime.pidOf(t.pkg) }.getOrDefault("")
                    if (pid.isNotBlank()) runningPkg = t.pkg
                    status = if (pid.isBlank()) "${t.label} has the mod. It loads when the game starts." else "Mods are on ${t.label}. Close the game to stop them."
                } else {
                    status = "Could not send the mod: $res"
                }
                LastRun.save(ctx, "live", t.label + if (lastPreset.isNotBlank()) "  ·  $lastPreset" else "", !failed, status)
                fire(if (failed) SoundKind.BAD else SoundKind.OK)
                return
            }
            val why = withContext(Dispatchers.IO) { Runtime.prepare(ctx) }
            if (why != null) {
                failed = true
                status = why
                fire(SoundKind.BAD)
                return
            }
            val pid = Runtime.pidOf(t.pkg)
            if (pid.isBlank()) {
                runningPkg = null
                failed = true
                status = "The game is not open. Tap it above to open it."
                fire(SoundKind.BAD)
                return
            }
            runningPkg = t.pkg
            status = "Preparing your mods..."
            val prepared = withContext(Dispatchers.IO) {
                runCatching {
                    val base = guardFor(ctx, t.pkg, t.apk, body, Prefs.delay(ctx), Prefs.stealth(ctx), false)
                    withJavaBridge(ctx, base)
                }
            }
            val guarded = prepared.getOrElse {
                failed = true
                status = "Could not prepare the mods: ${it.message ?: it.javaClass.simpleName}"
                fire(SoundKind.BAD)
                return
            }
            val armed = Runtime.ensure(ctx)
            if (!armed.startsWith("ready")) {
                failed = true
                status = armed
                fire(SoundKind.BAD)
                return
            }
            status = "Adding mods to ${t.label}..."
            val res = Runtime.attach(pid, guarded, protectStockGuard = true, pkg = t.pkg)
            failed = !res.startsWith("attached")
            status = if (failed) "Could not add mods: $res" else "Mods are on ${t.label}. Close the game to stop them."
            LastRun.save(ctx, "live", t.label + if (lastPreset.isNotBlank()) "  ·  $lastPreset" else "", !failed, status)
            fire(if (failed) SoundKind.BAD else SoundKind.OK)
        } finally {
            sending = false
        }
    }

    // No-root path: put the guard and the last tapped script into a copy of
    // the picked apk and open the system installer.
    suspend fun patchCopy() {
        if (patching) return
        val t = picked
        if (t == null) {
            failed = true
            status = "Pick a game first."
            fire(SoundKind.BAD)
            return
        }
        if (lastBody.isBlank()) {
            failed = true
            status = "Tap a mod first, then build a modded copy."
            fire(SoundKind.BAD)
            return
        }
        patching = true
        failed = false
        status = "Building a modded copy of ${t.label}..."
        try {
            var doneNote = ""
            var ok = false
            pipeline(ctx, Options(t, lastBody, Prefs.stealth(ctx), Prefs.delay(ctx), true)).collect { p ->
                if (p.note.isNotBlank()) status = p.note
                if (p.stage == Stage.DONE) { doneNote = p.note; ok = p.ok == true }
            }
            failed = !ok
            status = doneNote.ifBlank { if (ok) "Done. ${t.label} now has a modded copy." else "Could not build the copy: no reason given" }
            LastRun.save(ctx, "patch", t.label, ok, doneNote + if (lastPreset.isNotBlank()) "  ·  $lastPreset" else "")
            fire(if (ok) SoundKind.OK else SoundKind.BAD)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failed = true
            status = "patch: ${e.message ?: e.javaClass.simpleName}"
            fire(SoundKind.BAD)
        } finally {
            patching = false
        }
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
            Text("Send mods while you play", color = pal.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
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
            RootBanner(
                root, { grant() }, onOpenRoot,
                rootOffByUser = root == Root.St.READY && !Root.ready() && TempRoot.stoppedByUser(ctx)
            )
            Spacer(Modifier.height(12.dp))
        }

        if (!hideRoot && root != Root.St.READY) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(pal.gold)
                    .padding(horizontal = 18.dp, vertical = 12.dp)
                    .tap(SoundKind.OK) { if (!arming) scope.launch { up() } }
            ) { Text(if (arming) "Connecting..." else "Connect headset", color = pal.bg, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.height(8.dp))
            Pill("Open Android settings", false) {
                val res = openAndroidSettings(ctx)
                if (res.isNotEmpty()) {
                    failed = true
                    status = res
                }
            }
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

        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Game", color = pal.muted, fontSize = 11.sp)
            Spacer(Modifier.width(8.dp))
            Text("Tap a game to open it", color = pal.muted, fontSize = 10.sp)
        }
        Spacer(Modifier.height(6.dp))
        if (apps == null) {
            Empty("Looking for games...", pulse = true)
        } else if (apps.isEmpty()) {
            Text(
                if (error.isNotBlank()) "Could not scan games: $error" else "No supported game found.",
                color = pal.muted,
                fontSize = 11.sp
            )
        } else {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                apps.forEach { t ->
                    val selected = t.pkg == picked?.pkg
                    val live = t.pkg == runningPkg
                    val starting = t.pkg == launching
                    Pill(
                        t.label + if (live) " - running" else if (starting) " - launching" else "",
                        selected,
                        onClick = {
                            if (launching == null) {
                                picked = t
                                lastBody = ""
                                lastPreset = ""
                                scope.launch { open(t) }
                            }
                        },
                        modifier = Modifier.widthIn(max = 240.dp),
                        sound = SoundKind.OPEN
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Mods", color = pal.muted, fontSize = 11.sp)
            Spacer(Modifier.width(8.dp))
            Text("Tap a mod to send it to the open game", color = pal.muted, fontSize = 10.sp)
        }
        Spacer(Modifier.height(6.dp))
        if (presets.isEmpty()) {
            Text("No mods yet. Add one on the Mods page.", color = pal.muted, fontSize = 11.sp)
        } else {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                presets.forEach { f ->
                    val on = f.name == lastPreset
                    Pill(
                        modName(f.name),
                        on,
                        onClick = {
                            if (arming) {
                                status = "Please wait a moment."
                                failed = false
                            } else if (launching != null) {
                                status = "Please wait for the game to open."
                                failed = false
                            } else if (!sending) {
                                val body = runCatching { f.readText() }.getOrDefault("")
                                if (body.isBlank()) {
                                    failed = true
                                    status = modName(f.name) + " is empty."
                                    fire(SoundKind.BAD)
                                } else {
                                    lastBody = body
                                    lastPreset = f.name
                                    scope.launch { send(body) }
                                }
                            }
                        },
                        modifier = Modifier.widthIn(max = 240.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(9.dp))
                .background(pal.panel)
                .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                .padding(horizontal = 11.dp, vertical = 8.dp)
                .tap(SoundKind.CLICK) {
                    if (arming) {
                        status = "Please wait a moment."
                        failed = false
                    } else if (launching != null) {
                        status = "Please wait for the game to open."
                        failed = false
                    } else if (sending) {
                        status = "Please wait for the mods to finish."
                        failed = false
                    } else if (!patching) {
                        scope.launch { patchCopy() }
                    }
                }
        ) {
            Text(
                if (patching) "Building modded copy..."
                else "Build modded copy (no root needed)" + if (lastPreset.isNotBlank()) " (${modName(lastPreset)})" else "",
                color = if (patching) pal.muted else pal.ink,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(Modifier.height(16.dp))
        Row {
            Box(
                Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(pal.panel)
                    .border(1.dp, pal.bad, RoundedCornerShape(9.dp))
                    .padding(horizontal = 11.dp, vertical = 7.dp)
                    .tap(SoundKind.CLOSE) {
                        scope.launch {
                            val t = picked
                            if (Root.status.value != Root.St.READY && t != null) {
                                val live = withContext(Dispatchers.IO) { runCatching { Runtime.wirelessOnly(ctx) }.getOrDefault(false) }
                                if (live) {
                                    val res = withContext(Dispatchers.IO) { Runtime.pushLive(ctx, t.pkg, Runtime.LIVE_STOP) }
                                    status = if (res.startsWith("sent")) "All mods stopped." else "Could not stop the mods: $res"
                                    failed = !res.startsWith("sent")
                                    lastPreset = ""
                                    lastBody = ""
                                    fire(if (failed) SoundKind.BAD else SoundKind.CLOSE)
                                    return@launch
                                }
                            }
                            if (Root.status.value == Root.St.READY) {
                                withContext(Dispatchers.IO) { runCatching { Runtime.prepare(ctx) } }
                            }
                            if (!Runtime.linked()) {
                                failed = true
                                status = "The headset is not linked, so there is nothing to stop."
                                fire(SoundKind.BAD)
                                return@launch
                            }
                            runCatching { Runtime.detach() }
                            val left = withContext(Dispatchers.IO) { runCatching { Runtime.userInjectorAlive() }.getOrDefault(false) }
                            lastPreset = ""
                            lastBody = ""
                            failed = left
                            status = if (left) "Mods did not stop. Try Stop mods again." else "All mods stopped."
                            fire(if (failed) SoundKind.BAD else SoundKind.CLOSE)
                        }
                    }
            ) { Text("Stop mods", color = pal.bad, fontSize = 11.sp) }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "This keeps the game unchanged. With root, allow the prompt on screen. Without root, link Wireless debugging " +
                "and tap Build modded copy first. Then tap a mod to send it to the open game. Closing the game stops all mods.",
            color = pal.muted,
            fontSize = 10.sp
        )
        Spacer(Modifier.height(20.dp))
    }
}
