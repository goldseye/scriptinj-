package ai.venice.goldeneyes

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

private val LBg = Color(0xFF141414)
private val LCard = Color(0xFF242424)
private val LInk = Color(0xFFEDEDED)
private val LMuted = Color(0xFF8A8A8A)
private val LGold = Color(0xFFD4AF37)
private val LBad = Color(0xFFCF6679)

/** The guard needs the store certificate in hex form; a missing one just means no guard. */
private fun armed(ctx: Context, pkg: String, script: String): String {
    if (Prefs.stealth(ctx) == 0) return script
    val hex = runCatching { certFile(ctx, pkg).readText() }.getOrNull()
        ?: runCatching { File(ctx.filesDir, "origcert.hex").readText() }.getOrNull()
    val cert = hex?.let { h ->
        runCatching { h.trim().chunked(2).map { c -> c.toInt(16).toByte() }.toByteArray() }.getOrNull()
    }
    return if (cert != null) guardScript(pkg, cert, Prefs.delay(ctx)) + "\n" + script else script
}

/** Stock-game mode: nothing is patched, the injector is attached to the running process instead. */
@Composable
fun Stock(ctx: Context, apps: List<Target>?, onBack: () -> Unit) {
    var port by remember { mutableStateOf(Runtime.port.toString()) }
    var status by remember { mutableStateOf("idle") }
    var failed by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Target?>(null) }
    var arming by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val fire = LocalSound.current
    val link by Wireless.state.collectAsState()
    val portSrc = remember { MutableInteractionSource() }
    val portHeld by portSrc.collectIsPressedAsState()
    LaunchedEffect(portHeld) { if (portHeld) fire(SoundKind.CLICK) }

    // read inline, not remembered, so a preset dropped into the folder shows up on the next redraw
    val presets = presetDir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".js") }
        ?.sortedBy { it.name.lowercase() } ?: emptyList()

    suspend fun up() {
        arming = true
        try {
            if (!Wireless.live()) {
                status = "connecting"
                Wireless.arm(ctx)
                if (!Wireless.live()) {
                    failed = true
                    status = Wireless.state.value.note
                    fire(SoundKind.BAD)
                    return
                }
            }
            val (s, i) = Runtime.installed()
            if (!s) {
                status = Runtime.pushAsset(ctx, "frida-server", Runtime.SERVER)
                failed = !status.contains("pushed")
                if (failed) {
                    fire(SoundKind.BAD)
                    return
                }
            }
            if (!i) {
                status = Runtime.pushAsset(ctx, "frida-inject", Runtime.INJECT)
                failed = !status.contains("pushed")
                if (failed) {
                    status = "$status - the build has no frida-inject"
                    fire(SoundKind.BAD)
                    return
                }
            }
            if (Runtime.serverPid().isBlank()) {
                status = Runtime.start(port.toIntOrNull() ?: Runtime.port)
                failed = !status.startsWith("server pid")
                if (failed) {
                    fire(SoundKind.BAD)
                    return
                }
            } else {
                // already up: keep the port the listener is actually on
                port = Runtime.port.toString()
            }
            failed = false
            status = "ready, pick a game"
            fire(SoundKind.OK)
        } finally {
            arming = false
        }
    }

    suspend fun open(t: Target) {
        if (!Wireless.live()) {
            failed = true
            status = "not connected"
            fire(SoundKind.BAD)
            return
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
        failed = false
        status = "pid $pid, pick a script below"
        fire(SoundKind.OK)
    }

    suspend fun send(body: String) {
        val t = picked
        if (t == null) {
            failed = true
            status = "pick a game first"
            fire(SoundKind.BAD)
            return
        }
        if (!Wireless.live()) {
            failed = true
            status = "not connected"
            fire(SoundKind.BAD)
            return
        }
        val pid = Runtime.pidOf(t.pkg)
        if (pid.isBlank()) {
            failed = true
            status = "the game is not running, open it first"
            fire(SoundKind.BAD)
            return
        }
        status = "pushing the script"
        val res = Runtime.attach(pid, armed(ctx, t.pkg, body))
        failed = !res.startsWith("attached")
        status = res
        fire(if (failed) SoundKind.BAD else SoundKind.OK)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(LBg)
            .verticalScroll(rememberScrollState())
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(LCard)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .rememberTap(SoundKind.CLOSE) {
                        scope.launch {
                            runCatching { Runtime.detach() }
                            runCatching { Runtime.stop() }
                        }
                        onBack()
                    }
            ) { Text("back", color = LMuted, fontSize = 11.sp) }
            Spacer(Modifier.width(10.dp))
            Text("live", color = LInk, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(7.dp).clip(CircleShape).background(if (link.connected) LGold else LBad))
            Spacer(Modifier.width(6.dp))
            Text(if (link.connected) "linked" else "off", color = if (link.connected) LGold else LBad, fontSize = 10.sp)
        }

        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = port,
                onValueChange = { v -> port = v.filter { c -> c.isDigit() }.take(5) },
                label = { Text("port", color = LMuted, fontSize = 11.sp) },
                singleLine = true,
                interactionSource = portSrc,
                modifier = Modifier.weight(1f),
                textStyle = TextStyle(color = LInk, fontSize = 13.sp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = LGold,
                    unfocusedBorderColor = LCard,
                    cursorColor = LGold
                )
            )
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(LCard)
                    .border(1.dp, LGold, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 15.dp)
                    .rememberTap(SoundKind.OK) { if (!arming) scope.launch { up() } }
            ) { Text(if (arming) "arming" else "arm", color = LGold, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
        }

        Spacer(Modifier.height(10.dp))
        Text(status, color = if (failed) LBad else LInk, fontSize = 11.sp)

        Spacer(Modifier.height(16.dp))
        Text("game", color = LMuted, fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        if (apps.isNullOrEmpty()) {
            Text("no game found", color = LMuted, fontSize = 11.sp)
        } else {
            apps.forEach { t ->
                val on = t.pkg == picked?.pkg
                // one tap handler: select, then launch, so the two do not race each other
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (on) LCard else Color.Transparent)
                        .border(1.dp, if (on) LGold else LCard, RoundedCornerShape(11.dp))
                        .padding(10.dp)
                        .rememberTap(SoundKind.OPEN) {
                            picked = t
                            scope.launch { open(t) }
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        t.label,
                        color = LInk,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(if (on) "running" else "launch", color = LGold, fontSize = 10.sp)
                }
                Spacer(Modifier.height(7.dp))
            }
        }

        Spacer(Modifier.height(16.dp))
        Text("script", color = LMuted, fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        if (presets.isEmpty()) {
            Text("no presets in the folder", color = LMuted, fontSize = 11.sp)
        } else {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                presets.forEach { f ->
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(LCard)
                            .border(1.dp, LCard, RoundedCornerShape(9.dp))
                            .padding(horizontal = 11.dp, vertical = 7.dp)
                            .rememberTap(SoundKind.CLICK) {
                                val body = runCatching { f.readText() }.getOrDefault("")
                                if (body.isBlank()) {
                                    failed = true
                                    status = f.name + " is empty"
                                    fire(SoundKind.BAD)
                                } else {
                                    scope.launch { send(body) }
                                }
                            }
                    ) { Text(f.name, color = LInk, fontSize = 11.sp) }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Row {
            Box(
                Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(LCard)
                    .border(1.dp, LCard, RoundedCornerShape(9.dp))
                    .padding(horizontal = 11.dp, vertical = 7.dp)
                    .rememberTap(SoundKind.BAD) {
                        scope.launch {
                            status = runCatching { Runtime.detach() }.getOrElse { "nothing attached" }
                            failed = false
                            fire(SoundKind.CLOSE)
                        }
                    }
            ) { Text("stop script", color = LBad, fontSize = 11.sp) }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(LCard)
                    .border(1.dp, LCard, RoundedCornerShape(9.dp))
                    .padding(horizontal = 11.dp, vertical = 7.dp)
                    .rememberTap(SoundKind.CLOSE) {
                        scope.launch {
                            runCatching { Runtime.detach() }
                            status = runCatching { Runtime.stop() }.getOrElse { "helper already down" }
                            failed = false
                        }
                    }
            ) { Text("stop helper", color = LMuted, fontSize = 11.sp) }
        }
        Spacer(Modifier.height(20.dp))
    }
}
