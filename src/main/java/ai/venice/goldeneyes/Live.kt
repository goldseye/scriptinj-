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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val LBg = Color(0xFF141414)
private val LCard = Color(0xFF242424)
private val LInk = Color(0xFFEDEDED)
private val LMuted = Color(0xFF8A8A8A)
private val LGold = Color(0xFFD4AF37)
private val LBad = Color(0xFFCF6679)

/** Stock-game mode: nothing is patched, the injector is attached to the running process instead. */
@Composable
fun Stock(ctx: Context, apps: List<Target>?, onBack: () -> Unit) {
    var port by remember { mutableStateOf("27043") }
    var status by remember { mutableStateOf("idle") }
    var failed by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Target?>(null) }
    val scope = rememberCoroutineScope()
    val fire = LocalSound.current
    val portSrc = remember { MutableInteractionSource() }
    val portHeld by portSrc.collectIsPressedAsState()
    LaunchedEffect(portHeld) { if (portHeld) fire(SoundKind.CLICK) }

    // read inline, not remembered, so a preset dropped into the folder shows up on the next redraw
    val presets = presetDir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".js") }
        ?.sortedBy { it.name.lowercase() } ?: emptyList()

    suspend fun up() {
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
            status = Runtime.start(port.toIntOrNull() ?: 27043)
            failed = !status.startsWith("server pid")
            if (failed) {
                fire(SoundKind.BAD)
                return
            }
        }
        failed = false
    }

    suspend fun open(t: Target) {
        status = "launching ${t.label}"
        status = Runtime.launch(t.pkg)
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
        val pid = Runtime.pidOf(t.pkg)
        if (pid.isBlank()) {
            failed = true
            status = "the game is not running"
            fire(SoundKind.BAD)
            return
        }
        // a patched install already carries the guard, a store copy does not
        if (!patchedInstalled(ctx, t.pkg)) {
            failed = true
            status = "this is the store copy, the guard will not arm, build the apk instead"
            fire(SoundKind.BAD)
            return
        }
        status = Runtime.attach(pid, body, port.toIntOrNull() ?: 27043)
        failed = !status.startsWith("attached")
        fire(if (failed) SoundKind.BAD else SoundKind.OK)
    }

    Column(
        Modifier.fillMaxSize().background(LBg)
            .verticalScroll(rememberScrollState()).padding(18.dp)
    ) {
        Text("stock game", color = LGold, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(
            "no patch, no reinstall. the game keeps running while scripts come and go.",
            color = LMuted, fontSize = 10.sp
        )
        Spacer(Modifier.height(10.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = port,
                onValueChange = { port = it.filter(Char::isDigit).take(5) },
                label = { Text("port", fontSize = 10.sp) },
                singleLine = true,
                interactionSource = portSrc,
                modifier = Modifier.width(110.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = LGold, unfocusedBorderColor = LCard,
                    focusedTextColor = LInk, unfocusedTextColor = LInk,
                    focusedLabelColor = LGold, unfocusedLabelColor = LMuted
                )
            )
            Spacer(Modifier.width(8.dp))
            LBtn("arm") {
                scope.launch {
                    status = "preparing"
                    up()
                    if (!failed) {
                        status = "armed"
                        fire(SoundKind.OK)
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            LBtn("disarm") {
                scope.launch {
                    status = Runtime.stop()
                    failed = false
                    fire(SoundKind.CLOSE)
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            status,
            color = if (failed) LBad
            else if (status.startsWith("attached") || status.startsWith("pid")) LGold else LMuted,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(12.dp))

        Text("pick a game", color = LGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        val list = apps
        if (list.isNullOrEmpty()) {
            Text("nothing with arm64 unity found", color = LMuted, fontSize = 11.sp)
        } else {
            list.forEach { t ->
                Row(
                    Modifier.fillMaxWidth()
                        .then(rememberTap(SoundKind.CLICK) {
                            picked = t
                            scope.launch {
                                status = "preparing"
                                up()
                                if (!failed) open(t)
                            }
                        })
                        .padding(vertical = 8.dp)
                ) {
                    Text(t.label, color = LInk, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text(t.runtime, color = LMuted, fontSize = 10.sp)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Text("send to what is running", color = LGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Text(picked?.label ?: "nothing picked", color = LMuted, fontSize = 10.sp)
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            presets.forEach { f ->
                LBtn(f.name.removeSuffix(".js")) { scope.launch { send(f.readText()) } }
            }
            LBtn("detach") {
                scope.launch {
                    status = Runtime.detach()
                    fire(SoundKind.CLOSE)
                }
            }
            LBtn("reload list") { status = "${presets.size} scripts" }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            "the script is written into the game's own process, so swapping one kills the old injector " +
                "first and starts clean. the game is never restarted and the install is never touched.",
            color = LMuted, fontSize = 9.sp
        )
        Spacer(Modifier.height(14.dp))
        LBtn("back") { onBack() }
    }
}

@Composable
private fun LBtn(text: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier
            .clip(shape)
            .background(LCard)
            .border(1.dp, LCard, shape)
            .then(rememberTap(SoundKind.CLICK) { onClick() })
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(text, color = LGold, fontSize = 12.sp)
    }
}
