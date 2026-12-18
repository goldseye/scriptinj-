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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Stock-game mode: nothing is patched, the injector is attached to the running
// process instead. With root this needs no wireless debugging link.
@Composable
fun Stock(ctx: Context, apps: List<Target>?, error: String = "", hideRoot: Boolean = false, onBack: () -> Unit) {
    var port by remember { mutableStateOf(Runtime.port.toString()) }
    var status by remember { mutableStateOf("pick a game to launch, then tap a script to send it") }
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
    val portSrc = rememberFieldSound()

    // read inline, not remembered, so a preset dropped into the folder shows up
    // on the next redraw
    val presets = presetDir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".js") }
        ?.sortedBy { it.name.lowercase() } ?: emptyList()

    fun rootWhy(): String = when (Root.status.value) {
        Root.St.DENIED -> "root was denied; allow this app in your root manager, then try again"
        Root.St.ABSENT -> "no root found; live attach needs root. patch a game works without root"
        else -> "root is not ready; try again"
    }

    // Says why live attach cannot run without root, and what else can be tried.
    fun rootMessage(): String = when (Root.status.value) {
        Root.St.DENIED -> "root was denied; allow this app in your root manager, then try again, or pair wireless debugging in settings"
        Root.St.UNKNOWN -> "root is not ready yet; try again in a moment, or pair wireless debugging in settings"
        else -> "wireless debugging is not linked. pair it in settings, or use build patched copy (no root)."
    }

    fun grant() {
        if (arming) return
        arming = true
        failed = false
        status = "asking the root manager"
        scope.launch {
            try {
                val ok = withContext(Dispatchers.IO) { runCatching { Root.probe(true) }.getOrDefault(false) }
                if (ok) {
                    failed = false
                    status = "root ready, tap arm to start the helper"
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
                status = "asking the root manager, accept the prompt on screen"
                val ok = withContext(Dispatchers.IO) { runCatching { Root.probe(true) }.getOrDefault(false) }
                if (!ok) {
                    val live = withContext(Dispatchers.IO) { runCatching { Runtime.wirelessOnly(ctx) }.getOrDefault(false) }
                    if (live) {
                        failed = false
                        status = "wireless debugging linked. tap a patched game and a script to swap it live. arm is only needed for root attach."
                        fire(SoundKind.OK)
                    } else {
                        failed = true
                        status = rootWhy()
                        fire(SoundKind.BAD)
                    }
                    return
                }
            }
            val typed = port.toIntOrNull() ?: Runtime.port
            status = "starting the helper"
            val res = Runtime.ensure(ctx, typed)
            if (res.startsWith("server")) {
                // show the port the listener is actually on
                port = Runtime.port.toString()
                failed = false
                status = "ready, pick a game"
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
            if (Root.status.value == Root.St.READY) {
                val why = withContext(Dispatchers.IO) { Runtime.prepare(ctx) }
                if (why != null) {
                    failed = true
                    status = why
                    fire(SoundKind.BAD)
                    return
                }
            } else {
                val live = withContext(Dispatchers.IO) { runCatching { Runtime.wirelessOnly(ctx) }.getOrDefault(false) }
                if (!live) {
                    failed = true
                    status = rootMessage()
                    fire(SoundKind.BAD)
                    return
                }
            }
            status = "launching ${t.label}"
            val launched = Runtime.launch(t.pkg)
            if (!launched.contains("Events injected") && !launched.contains(":Monkey")) {
                Log.d("launch said: ${launched.take(160)}")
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
                status = "the game never showed up"
                fire(SoundKind.BAD)
                return
            }
            runningPkg = t.pkg
            failed = false
            status = "pid $pid, tap a script to send it"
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
                status = "pick a game first"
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
                    status = "${t.label} is a stock copy. live swap needs a patched copy; tap build patched copy below first (no root)."
                    fire(SoundKind.BAD)
                    return
                }
                status = "sending " + (if (lastPreset.isNotBlank()) lastPreset else "the script") + " to ${t.label}"
                val res = withContext(Dispatchers.IO) { Runtime.pushLive(ctx, t.pkg, body) }
                failed = !res.startsWith("sent")
                if (!failed) {
                    val pid = runCatching { Runtime.pidOf(t.pkg) }.getOrDefault("")
                    if (pid.isNotBlank()) runningPkg = t.pkg
                    status = if (pid.isBlank()) "$res. it loads when the game starts" else "$res. ${t.label} is running"
                } else {
                    status = res
                }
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
                status = "the game is not running, tap it above to launch it"
                fire(SoundKind.BAD)
                return
            }
            runningPkg = t.pkg
            status = "pushing the script"
            val prepared = withContext(Dispatchers.IO) {
                runCatching {
                    val base = guardFor(ctx, t.pkg, t.apk, body, Prefs.delay(ctx), Prefs.stealth(ctx), false)
                    withJavaBridge(ctx, base)
                }
            }
            val guarded = prepared.getOrElse {
                failed = true
                status = "could not prepare the script: ${it.message ?: it.javaClass.simpleName}"
                fire(SoundKind.BAD)
                return
            }
            val armed = Runtime.ensure(ctx, Runtime.port)
            if (!armed.startsWith("server")) {
                failed = true
                status = armed
                fire(SoundKind.BAD)
                return
            }
            if (port.toIntOrNull() != Runtime.port) port = Runtime.port.toString()
            status = "attaching to ${t.label}"
            val res = Runtime.attach(pid, guarded)
            failed = !res.startsWith("attached")
            status = res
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
            status = "pick a game first"
            fire(SoundKind.BAD)
            return
        }
        if (lastBody.isBlank()) {
            failed = true
            status = "tap a script first, then build patched copy"
            fire(SoundKind.BAD)
            return
        }
        patching = true
        failed = false
        status = "patch: preparing ${t.label}"
        try {
            var doneNote = ""
            pipeline(ctx, Options(t, lastBody, Prefs.stealth(ctx), Prefs.delay(ctx), true)).collect { p ->
                if (p.note.isNotBlank()) status = "patch: ${p.note}"
                if (p.stage == Stage.DONE) doneNote = p.note
            }
            val ok = doneNote.startsWith("done")
            failed = !ok
            status = "patch: ${doneNote.ifBlank { "finished" }}"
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
            ) { Text("back", color = pal.muted, fontSize = 11.sp) }
            Spacer(Modifier.width(10.dp))
            Text("live", color = pal.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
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
            RootBanner(root) { grant() }
            Spacer(Modifier.height(12.dp))
        }

        if (!hideRoot) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = port,
                    onValueChange = { v -> port = v.filter { c -> c in '0'..'9' }.take(5) },
                    label = { Text("helper port", color = pal.muted, fontSize = 11.sp) },
                    singleLine = true,
                    interactionSource = portSrc,
                    modifier = Modifier.weight(1f),
                    textStyle = TextStyle(color = pal.ink, fontSize = 13.sp),
                    colors = fieldColors(pal)
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(pal.panel)
                        .border(1.dp, pal.gold, RoundedCornerShape(10.dp))
                        .padding(horizontal = 14.dp, vertical = 15.dp)
                        .tap(SoundKind.OK) { if (!arming) scope.launch { up() } }
                ) { Text(if (arming) "arming" else "arm", color = pal.gold, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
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
            Text("game", color = pal.muted, fontSize = 11.sp)
            Spacer(Modifier.width(8.dp))
            Text("tap one to launch it", color = pal.muted, fontSize = 10.sp)
        }
        Spacer(Modifier.height(6.dp))
        if (apps == null) {
            Empty("scanning games...", pulse = true)
        } else if (apps.isEmpty()) {
            Text(
                if (error.isNotBlank()) "could not scan games: $error" else "no game found",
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
            Text("script", color = pal.muted, fontSize = 11.sp)
            Spacer(Modifier.width(8.dp))
            Text("tap one to send it to the running game", color = pal.muted, fontSize = 10.sp)
        }
        Spacer(Modifier.height(6.dp))
        if (presets.isEmpty()) {
            Text("no presets in the folder", color = pal.muted, fontSize = 11.sp)
        } else {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                presets.forEach { f ->
                    val on = f.name == lastPreset
                    Pill(
                        f.name,
                        on,
                        onClick = {
                            if (arming) {
                                status = "wait for arm to finish"
                                failed = false
                            } else if (launching != null) {
                                status = "wait for the launch"
                                failed = false
                            } else if (!sending) {
                                val body = runCatching { f.readText() }.getOrDefault("")
                                if (body.isBlank()) {
                                    failed = true
                                    status = f.name + " is empty"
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
                        status = "wait for arm to finish"
                        failed = false
                    } else if (launching != null) {
                        status = "wait for the launch"
                        failed = false
                    } else if (sending) {
                        status = "wait for the script to finish"
                        failed = false
                    } else if (!patching) {
                        scope.launch { patchCopy() }
                    }
                }
        ) {
            Text(
                if (patching) "building patched copy..."
                else "build patched copy (no root)" + if (lastPreset.isNotBlank()) " ($lastPreset)" else "",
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
                                    status = if (res.startsWith("sent")) "script stopped in the patched game" else res
                                    failed = !res.startsWith("sent")
                                    lastPreset = ""
                                    lastBody = ""
                                    fire(if (failed) SoundKind.BAD else SoundKind.CLOSE)
                                    return@launch
                                }
                            }
                            runCatching { Runtime.detach() }
                            lastPreset = ""
                            lastBody = ""
                            status = "script stopped"
                            failed = false
                        }
                    }
            ) { Text("stop script", color = pal.bad, fontSize = 11.sp) }
            if (!hideRoot) {
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(pal.panel)
                        .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                        .padding(horizontal = 11.dp, vertical = 7.dp)
                        .tap(SoundKind.CLOSE) {
                            scope.launch {
                                runCatching { Runtime.detach() }
                                val res = runCatching { Runtime.stop() }.getOrElse { it.message ?: "could not stop the helper" }
                                status = res
                                failed = res != "helper stopped" && res != "the helper is not running"
                                fire(if (failed) SoundKind.BAD else SoundKind.CLOSE)
                            }
                        }
                ) { Text("stop helper", color = pal.muted, fontSize = 11.sp) }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "live attach leaves the game untouched. with root, accept the prompt on screen. without root, link wireless " +
                "debugging and use a patched copy: build patched copy below makes one, then tap a script to swap it in the " +
                "running game live.",
            color = pal.muted,
            fontSize = 10.sp
        )
        Spacer(Modifier.height(20.dp))
    }
}
