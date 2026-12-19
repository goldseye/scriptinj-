@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package ai.venice.goldeneyes

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * App page for the Goldeneyes game menu (a script menu, not an ADB-only tool). Every feature can be switched and
 * bound here, and the menu open key can be chosen here. The in-game overlay
 * is optional: turn it on and off from this page.
 */
@Composable
fun AdbMenuPage(
    onBack: () -> Unit,
    onPatch: () -> Unit = {},
    onSay: (String, Boolean) -> Unit = { _, _ -> }
) {
    val ctx = LocalContext.current
    val pal = LocalPal.current
    val scope = rememberCoroutineScope()
    val shState by AdbSh.state.collectAsState()
    val rev by AdbMenu.rev.collectAsState()
    val enabled by AdbMenu.enabledFlow.collectAsState()
    val overlay by AdbMenu.overlayVisible.collectAsState()
    var tab by remember { mutableStateOf(0) }
    var keyEdit by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }
    var statusBad by remember { mutableStateOf(false) }
    var live by remember { mutableStateOf(0) }
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun setStatus(msg: String, bad: Boolean = false, toast: Boolean = true) {
        if (msg.isBlank()) return
        status = msg
        statusBad = bad
        if (toast) onSay(msg, !bad)
    }

    LaunchedEffect(Unit) {
        AdbMenu.restore(ctx)
        AdbMenu.notices.collect { msg ->
            if (msg.isNotBlank() && msg != status) {
                status = msg
                statusBad = false
            }
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            live++
        }
    }
    live.let { }
    rev.let { }

    fun toggleMaster() {
        if (enabled) {
            AdbMenu.disable(ctx)
            setStatus("Goldeneyes game menu is off")
        } else {
            if (Build.VERSION.SDK_INT >= 33) {
                runCatching { notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
            }
            setStatus("starting shell...")
            scope.launch {
                val ok = AdbMenu.enable(ctx, true)
                setStatus(if (ok) "on: " + AdbSh.state.value.note else AdbSh.state.value.note, !ok)
            }
        }
    }

    val canOverlay = Settings.canDrawOverlays(ctx)
    fun overlayTap() {
        if (!enabled) {
            setStatus("turn Goldeneyes game menu on first", true)
            return
        }
        if (!canOverlay) {
            setStatus("grant display over other apps, then come back", true)
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return
        }
        AdbMenuService.start(ctx)
        val nowOn = !AdbMenu.overlayVisible.value
        AdbMenu.overlayVisible.value = nowOn
        setStatus(if (nowOn) "overlay shown" else "overlay hidden")
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill("‹ back", false, onClick = onBack)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Goldeneyes game menu", color = pal.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(
                    "a script menu for Unity IL2CPP games, not an ADB-only tool. it injects goldeneyes.js (or gtagmenu.js on Gorilla Tag) into the game. the root or wireless ADB shell carries the script and sets display props; the gameplay mods run as the injected script, so head tracking and hands stay normal.",
                    color = pal.muted,
                    fontSize = 11.sp
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        // master switch
        Box2 {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("menu power", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (enabled) "on. it injects its script when a Unity game is running and starts the shell for display props. no headlock." else "off. turn on to start the shell, find the game and inject the menu script.",
                        color = pal.muted,
                        fontSize = 10.sp
                    )
                }
                Spacer(Modifier.width(8.dp))
                Pill(if (enabled) "on" else "off", enabled, onClick = { toggleMaster() })
            }
        }
        Spacer(Modifier.height(8.dp))

        // shell status
        Box2 {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("shell  ·  " + AdbMenu.shellModeLabel(), color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (shState.connected) "connected" else "offline",
                        color = if (shState.connected) pal.good else pal.muted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(shState.note, color = pal.muted, fontSize = 10.sp)
                Spacer(Modifier.height(3.dp))
                Text(AdbMenu.activeSummary() + "  ·  " + AdbMenu.linkLabel(), color = pal.gold, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.height(3.dp))
                Text("attached: " + AdbMenu.infoValue("st_i_attach"), color = pal.muted, fontSize = 10.sp)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Pill("reconnect", false, onClick = { AdbMenu.action(ctx, AdbMenu.ST_RECONNECT) })
                    Pill("attach menu now", false, onClick = {
                        AdbMenu.action(ctx, AdbMenu.ST_ATTACH)
                        setStatus("attaching the menu to the running game...")
                    })
                    Pill("Ocular Migraine ADB", AdbSh.state.value.mode == AdbSh.Mode.OCULAR) {
                        AdbMenu.action(ctx, AdbMenu.ST_OCULAR)
                        setStatus("connecting to Ocular Migraine on port 5555...")
                    }
                    Pill("patch a game", false) { onPatch() }
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        // overlay (optional)
        Box2 {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("in-game overlay (optional)", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            when {
                                !canOverlay -> "not allowed yet. tap grant, allow display over other apps, then come back."
                                overlay -> "shown. it is a flat panel in your own app, never a headlock."
                                else -> "hidden. the in-game world panel (open key in the game) has the gameplay features; the Display, Ocular Migraine and 60 Hz tools are on this page."
                            },
                            color = pal.muted,
                            fontSize = 10.sp
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Pill(
                        when {
                            !canOverlay -> "grant"
                            overlay -> "hide"
                            else -> "show"
                        },
                        overlay,
                        onClick = { overlayTap() }
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text("menu open key  ·  " + AdbInput.label(AdbMenu.openKey), color = pal.gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(5.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    val openChoices = listOf(AdbInput.A, AdbInput.B, AdbInput.X, AdbInput.Y, AdbInput.RG, AdbInput.LG, AdbInput.RSTICK, AdbInput.LSTICK)
                    for (k in openChoices) {
                        Pill(AdbInput.chip(k), AdbMenu.openKey == k, onClick = {
                            AdbMenu.setOpenKey(k)
                            setStatus("open key set to " + AdbInput.label(k))
                        })
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "default is A. in the game it opens the in-game Goldeneyes panel. on Gorilla Tag the game menu injects gtagmenu.js instead: open it with X or Start (WRIST FLY + LONG ARMS). headlock props are cleared on connect and when Gorilla Tag opens; Fix Stuck Headlock clears them again.",
                    color = pal.muted,
                    fontSize = 10.sp,
                    lineHeight = 15.sp
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            AdbMenu.TAB_NAMES.forEachIndexed { i, name ->
                Pill(name, tab == i, onClick = { tab = i; keyEdit = null })
            }
        }
        Spacer(Modifier.height(8.dp))

        if (status.isNotBlank()) {
            Note(status, bad = statusBad)
            Spacer(Modifier.height(8.dp))
        }

        if (!enabled) {
            Text(
                "turn menu power on to use these features. you can still pick keybinds and see every option now.",
                color = pal.muted,
                fontSize = 10.sp
            )
            Spacer(Modifier.height(6.dp))
        }

        for (f in AdbMenu.TABS[tab]) {
            AdbFeatureCard(
                f = f,
                keyEdit = keyEdit,
                onKeyEdit = { keyEdit = it },
                ctx = ctx,
                onAction = { msg, bad ->
                    if (msg.isNotBlank()) setStatus(msg, bad)
                }
            )
        }
        Spacer(Modifier.height(12.dp))

        // what works where
        Box2 {
            Column {
                Text("what works where", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                AboutBlock(
                    "no headlock",
                    "nothing in this menu sets a headlock. stale headlock props are cleared when the shell connects and when Gorilla Tag comes to the front. Fix Stuck Headlock in the Settings tab clears them again."
                )
                AboutBlock(
                    "Gorilla Tag",
                    "the game menu injects gtagmenu.js instead of goldeneyes.js. WRIST FLY pushes your body with velocity (no transform flight, head free), and LONG ARMS stretches the real controllers. The Long Arms, Velocity Flight and Noclip switches on this page drive gtagmenu.js too; open its own panel with X or Start for the rest. Orbit, teleport, flips and chaos spin are turned off on Gorilla Tag, so nothing there fights head tracking."
                )
                AboutBlock(
                    "other Unity games",
                    "Flight moves the player rig, not the camera. Long arms tries the game's own arm length method (PlayerArms), then the real controller transforms (Gorilla Tag / gtagmenu way, frame synced), then hand stretch. Pull is best effort: a server controlled player can snap back."
                )
                AboutBlock(
                    "how the script loads",
                    "the menu is an injected script, not just ADB shell props. with root it injects the script by itself when a Unity game comes to the front (gtagmenu.js for Gorilla Tag, goldeneyes.js for the rest), or you can patch a game with goldeneyes.js from patch a game above. You can also patch Gorilla Tag from its Scripts list entry with gtagmenu.js. Without root, patch the game with this menu. Live attach is skipped for patched copies that lack goldeneyes.js: patch them again with this menu."
                )
                AboutBlock(
                    "Ocular Migraine",
                    "opens ADB on port 5555: open Ocular Migraine, tap Ocular Migraine ADB, and accept the headset prompt once."
                )
                Column {
                    Text("60 Hz", color = pal.gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "on Quest 1 or 2 tap 60 Hz Display. on Quest 3 or Pro tap 60 Hz Split (Swap x2): 120 Hz with swap interval 2 records and runs at 60, the same trick as Ocular Migraine's swap interval. Recording FPS and eye are on the Display tab too.",
                        color = pal.muted,
                        fontSize = 10.sp,
                        lineHeight = 15.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Box2(content: @Composable () -> Unit) {
    val pal = LocalPal.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(pal.panel)
            .border(1.dp, pal.line, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) { content() }
}

@Composable
private fun AboutBlock(title: String, body: String) {
    val pal = LocalPal.current
    Text(title, color = pal.gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(2.dp))
    Text(body, color = pal.muted, fontSize = 10.sp, lineHeight = 15.sp)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun AdbFeatureCard(
    f: AdbFeature,
    keyEdit: String?,
    onKeyEdit: (String?) -> Unit,
    ctx: Context,
    onAction: (String, Boolean) -> Unit
) {
    val pal = LocalPal.current
    when (f.type) {
        AdbType.SECTION -> {
            Spacer(Modifier.height(6.dp))
            Text(
                f.title,
                color = pal.gold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp,
                modifier = Modifier.padding(start = 2.dp, bottom = 4.dp)
            )
        }
        AdbType.INFO -> {
            Box2 {
                Column {
                    Text(f.title, color = pal.muted, fontSize = 11.sp)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        AdbMenu.infoValue(f.id),
                        color = pal.gold,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(Modifier.height(5.dp))
        }
        AdbType.PROP_TOGGLE, AdbType.MOD_TOGGLE -> {
            val isMod = f.type == AdbType.MOD_TOGGLE
            val on = if (isMod) AdbMenu.isOn(f.id) else AdbMenu.propOn(f)
            Box2 {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.title, color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(2.dp))
                            Text(f.desc, color = pal.muted, fontSize = 10.sp, lineHeight = 15.sp)
                        }
                        if (isMod) {
                            Spacer(Modifier.width(7.dp))
                            Pill(
                                "key " + AdbInput.chip(AdbMenu.keyOf(f)),
                                keyEdit == f.id,
                                onClick = {
                                    onKeyEdit(if (keyEdit == f.id) null else f.id)
                                }
                            )
                        }
                        Spacer(Modifier.width(7.dp))
                        Pill(if (on) "on" else "off", on) {
                            if (isMod) AdbMenu.setMod(f, !on) else AdbMenu.setProp(f, !on)
                            onAction(if (isMod) f.title + if (!on) " armed" else " disarmed" else f.title + if (!on) " on" else " off", false)
                        }
                    }
                    if (isMod && keyEdit == f.id) {
                        KeyChooser(f, onKeyEdit, onAction)
                    }
                }
            }
            Spacer(Modifier.height(5.dp))
        }
        AdbType.PROP_CHOICE, AdbType.MOD_CHOICE -> {
            val isMod = f.type == AdbType.MOD_CHOICE
            val cur = if (isMod) AdbMenu.choice(f.id, f.def) else AdbMenu.propChoice(f)
            Box2 {
                Column {
                    Text(f.title, color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(2.dp))
                    Text(f.desc, color = pal.muted, fontSize = 10.sp, lineHeight = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    if (isMod && f.id != AdbMenu.C_DIR && f.labels.size > 1) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                f.labels.getOrNull(cur) ?: "",
                                color = pal.gold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.width(86.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Slider(
                                value = cur.toFloat(),
                                onValueChange = { v ->
                                    val i = v.roundToInt().coerceIn(0, f.labels.size - 1)
                                    if (i != AdbMenu.choice(f.id, f.def)) AdbMenu.setModChoice(f, i)
                                },
                                valueRange = 0f..(f.labels.size - 1).toFloat(),
                                steps = (f.labels.size - 2).coerceAtLeast(0),
                                colors = SliderDefaults.colors(
                                    thumbColor = pal.gold,
                                    activeTrackColor = pal.gold,
                                    inactiveTrackColor = pal.line,
                                    activeTickColor = pal.bg,
                                    inactiveTickColor = pal.muted.copy(alpha = 0.5f)
                                ),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            f.labels.forEachIndexed { i, lab ->
                                Pill(lab, cur == i, onClick = {
                                    if (isMod) AdbMenu.setModChoice(f, i) else AdbMenu.setPropChoice(f, i)
                                })
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(5.dp))
        }
        AdbType.ACTION -> {
            Box2 {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(f.title, color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(2.dp))
                            Text(f.desc, color = pal.muted, fontSize = 10.sp, lineHeight = 15.sp)
                        }
                        if (f.inGame) {
                            Spacer(Modifier.width(7.dp))
                            Pill(
                                "key " + AdbInput.chip(AdbMenu.keyOf(f)),
                                keyEdit == f.id,
                                onClick = { onKeyEdit(if (keyEdit == f.id) null else f.id) }
                            )
                        }
                        Spacer(Modifier.width(7.dp))
                        Pill("run", false, onClick = {
                            AdbMenu.action(ctx, f.id)
                            onAction(f.title, false)
                        })
                    }
                    if (f.inGame && keyEdit == f.id) {
                        KeyChooser(f, onKeyEdit, onAction)
                    }
                }
            }
            Spacer(Modifier.height(5.dp))
        }
    }
}

@Composable
private fun KeyChooser(f: AdbFeature, onKeyEdit: (String?) -> Unit, onAction: (String, Boolean) -> Unit) {
    val pal = LocalPal.current
    Spacer(Modifier.height(8.dp))
    Text("choose a keybind for " + f.title, color = pal.muted, fontSize = 10.sp)
    Spacer(Modifier.height(5.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        val cur = AdbMenu.keyOf(f)
        Pill(AdbInput.chip(AdbInput.NONE), cur == AdbInput.NONE, onClick = {
            AdbMenu.setKey(f, AdbInput.NONE)
            onKeyEdit(null)
            onAction("keybind for " + f.title + " cleared", false)
        })
        for (k in AdbInput.KEYS) {
            Pill(AdbInput.chip(k), cur == k, onClick = {
                AdbMenu.setKey(f, k)
                onKeyEdit(null)
                onAction(f.title + " keybind set to " + AdbInput.label(k), false)
            })
        }
    }
}
