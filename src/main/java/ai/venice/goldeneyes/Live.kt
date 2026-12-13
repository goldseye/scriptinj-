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
    var port by remember { mutableStateOf(Runtime.port.toString()) }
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
