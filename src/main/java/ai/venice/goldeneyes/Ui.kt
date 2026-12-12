package ai.venice.goldeneyes

import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class Pg { HOME, PICK, SCRIPTS, WORK, LIVE }

@Composable
fun App(ctx: Context) {
    var dark by remember { mutableStateOf(Prefs.dark(ctx)) }
    var sound by remember { mutableStateOf(Prefs.sound(ctx)) }
    var stealth by remember { mutableStateOf(Prefs.stealth(ctx)) }
    var scr by remember { mutableStateOf(Pg.HOME) }
    var mode by remember { mutableStateOf(1) }
    var settings by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<Target>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var armNote by remember { mutableStateOf("") }
    var prog by remember { mutableStateOf<Progress?>(null) }
    val link by Wireless.state.collectAsState()
    val logs by Log.lines.collectAsState()
    val scope = rememberCoroutineScope()
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun tick() { if (sound) Sounds.click(ctx) }

    fun load() {
        scope.launch {
            val list = withContext(Dispatchers.IO) { listApps(ctx) }
            withContext(Dispatchers.IO) { Thumbs.preload(ctx, list.map { it.pkg }) }
            apps = list
        }
    }

    LaunchedEffect(Unit) { load() }
    DisposableEffect(Unit) { onDispose { Sounds.release() } }

    val delay = when (stealth) { 2 -> 0; 0 -> 25; else -> 6 }

    GeTheme(dark) {
        val pal = LocalPal.current
        Box(Modifier.fillMaxSize().background(pal.bg)) {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
                TopBar(
                    connected = link.connected,
                    note = link.note,
                    onSettings = { tick(); settings = true },
                    onLink = { tick(); if (link.connected) scope.launch { Wireless.close() } else settings = true }
                )
                Spacer(Modifier.height(14.dp))

                when (scr) {
                    Pg.HOME -> Home(
                        connected = link.connected,
                        onTile = { which ->
                            tick()
                            when (which) {
                                1 -> { mode = 1; scr = Pg.PICK }
                                2 -> {
                                    if (!link.connected) {
                                        settings = true
                                    } else {
                                        if (Build.VERSION.SDK_INT >= 33) {
                                            notifPerm.launch("android.permission.POST_NOTIFICATIONS")
                                        }
                                        LiveService.start(ctx)
                                        note = ""
                                        scr = Pg.LIVE
                                    }
                                }
                                3 -> scr = Pg.SCRIPTS
                                4 -> {
                                    if (!link.connected) { settings = true } else { mode = 2; scr = Pg.PICK }
                                }
                            }
                        },
                        onHelp = { tick(); help = true }
                    )

                    Pg.PICK -> Picker(
                        apps = apps,
                        title = if (mode == 1) "patch which game?" else "spawn into which game?",
                        onBack = { scr = Pg.HOME },
                        onRefresh = { tick(); apps = null; load() },
                        onPick = { t ->
                            tick()
                            note = ""
                            prog = null
                            scr = Pg.WORK
                            scope.launch {
                                busy = true
                                val script = runCatching {
                                    File(presetDir(ctx), "tomahawk.js").readText()
                                }.getOrDefault("")
                                if (mode == 1) {
                                    runCatching {
                                        pipeline(ctx, Options(t, script, false, stealth > 0, delay))
                                            .collect { p -> prog = p; if (p.note.isNotBlank()) note = p.note }
                                    }.onFailure { note = it.message ?: "failed" }
                                } else {
                                    note = spawnAndHide(ctx, t, script)
                                }
                                busy = false
                            }
                        }
                    )

                    Pg.SCRIPTS -> Scripts(onBack = { scr = Pg.HOME }, tick = ::tick)

                    Pg.WORK -> Work(
                        mode = mode,
                        busy = busy,
                        note = note,
                        prog = prog,
                        logs = logs,
                        onBack = { scr = Pg.HOME; prog = null; note = "" }
                    )

                    Pg.LIVE -> Stock(ctx, apps) {
                        Wireless.close()
                        LiveService.stop(ctx)
                        scr = Pg.HOME
                        Log.clear()
                    }
                }
            }

            if (settings) Sheet({ settings = false }) {
                Settings(
                    ctx = ctx,
                    dark = dark,
                    sound = sound,
                    stealth = stealth,
                    connected = link.connected,
                    phase = link.phase,
                    note = armNote,
                    onDark = { dark = it; Prefs.setDark(ctx, it) },
                    onSound = { sound = it; Prefs.setSound(ctx, it) },
                    onStealth = { stealth = it; Prefs.setStealth(ctx, it) },
                    onArm = { scope.launch { armNote = arm(ctx) } },
                    onClose = { settings = false }
                )
            }
            if (help) Sheet({ help = false }) { Help() }
        }
    }
}

@Composable
private fun TopBar(
    connected: Boolean,
    note: String,
    onSettings: () -> Unit,
    onLink: () -> Unit
) {
    val pal = LocalPal.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        EyeMark(pal.gold)
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "GOLDENEYE'S",
                color = pal.ink,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.6.sp
            )
            Text(
                "SCRIPT INJECTOR",
                color = pal.muted,
                fontSize = 9.sp,
                letterSpacing = 1.6.sp
            )
        }
        Box(
            Modifier
                .clip(RoundedCornerShape(9.dp))
                .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onLink() }
                .padding(7.dp)
        ) {
            Ic(if (connected) Ic.LINK else Ic.LOCK, if (connected) pal.good else pal.muted, 14.dp)
        }
        Spacer(Modifier.width(7.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(9.dp))
                .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onSettings() }
                .padding(7.dp)
        ) {
            Ic(Ic.GEAR, pal.muted, 14.dp)
        }
    }
    Spacer(Modifier.height(10.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(pal.panel)
            .border(1.dp, pal.line, RoundedCornerShape(11.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(if (connected) pal.good else pal.bad)
        )
        Spacer(Modifier.width(7.dp))
        Text(
            if (connected) "wireless debugging connected" else note.ifBlank { "wireless debugging off" },
            color = if (connected) pal.ink else pal.muted,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(if (connected) "drop" else "pair", color = pal.gold, fontSize = 10.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun EyeMark(color: Color, size: androidx.compose.ui.unit.Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.05f, h * 0.5f)
            cubicTo(w * 0.30f, h * 0.12f, w * 0.70f, h * 0.12f, w * 0.95f, h * 0.5f)
            cubicTo(w * 0.70f, h * 0.88f, w * 0.30f, h * 0.88f, w * 0.05f, h * 0.5f)
            close()
        }
        val st = Stroke(width = h * 0.075f, cap = StrokeCap.Round)
        drawPath(p, color, style = st)
        drawCircle(color, radius = h * 0.15f, center = Offset(w / 2, h / 2), style = st)
        drawCircle(color, radius = h * 0.055f, center = Offset(w / 2, h / 2))
    }
}

@Composable
private fun Home(connected: Boolean, onTile: (Int) -> Unit, onHelp: () -> Unit) {
    val pal = LocalPal.current
    Row(Modifier.fillMaxWidth()) {
        Tile(Ic.SHIELD, "Patch Apk", "rebuild and sign a copy", false, Modifier.weight(1f)) { onTile(1) }
        Spacer(Modifier.width(9.dp))
        Tile(Ic.PLAY, "Run A Vanilla Game", "attach to a game already running", !connected, Modifier.weight(1f)) { onTile(2) }
    }
    Spacer(Modifier.height(9.dp))
    Row(Modifier.fillMaxWidth()) {
        Tile(Ic.CODE, "Add Your Own Scripts", "drop .js in the folder", false, Modifier.weight(1f)) { onTile(3) }
        Spacer(Modifier.width(9.dp))
        Tile(Ic.GHOST, "Spawn & Hide", "hooks while the game loads", !connected, Modifier.weight(1f)) { onTile(4) }
    }
    Spacer(Modifier.height(11.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .border(1.dp, pal.line, RoundedCornerShape(11.dp))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onHelp() }
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Ic(Ic.INFO, pal.muted, 13.dp)
        Spacer(Modifier.width(7.dp))
        Text("what do these do?", color = pal.muted, fontSize = 10.sp)
    }
    Spacer(Modifier.height(10.dp))
    Text("v1.9 · golds.script.inj", color = pal.muted.copy(alpha = 0.65f), fontSize = 8.sp, letterSpacing = 0.4.sp)
}

@Composable
private fun Tile(
    icon: Ic,
    title: String,
    sub: String,
    locked: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val pal = LocalPal.current
    val src = remember { MutableInteractionSource() }
    val held by src.collectIsPressedAsState()
    val scale by animateFloatAsState(if (held) 0.965f else 1f, label = "tile")
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(pal.panel.copy(alpha = if (locked) 0.55f else 1f))
            .border(1.dp, pal.line, shape)
            .clickable(interactionSource = src, indication = null) { onClick() }
            .padding(11.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Ic(icon, if (locked) pal.muted else pal.gold, 19.dp)
            if (locked) {
                Spacer(Modifier.weight(1f))
                Ic(Ic.LOCK, pal.muted, 11.dp)
            }
        }
        Spacer(Modifier.height(9.dp))
        Text(title, color = if (locked) pal.muted else pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(2.dp))
        Text(sub, color = pal.muted, fontSize = 9.sp, lineHeight = 12.sp)
    }
}

@Composable
private fun Picker(
    apps: List<Target>?,
    title: String,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onPick: (Target) -> Unit
) {
    val pal = LocalPal.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        SmallBtn("back", onBack)
        Spacer(Modifier.width(9.dp))
        Text(title, color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        SmallBtn("refresh", onRefresh)
    }
    Spacer(Modifier.height(10.dp))
    if (apps == null) {
        Text("reading the installed apps", color = pal.muted, fontSize = 10.sp)
        return
    }
    if (apps.isEmpty()) {
        Text("no Unity games found on this device", color = pal.muted, fontSize = 10.sp)
        return
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        apps.forEach { t ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(11.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onPick(t) }
                    .padding(vertical = 7.dp, horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val thumb = Thumbs.of(LocalContext.current, t.pkg)
                if (thumb != null) {
                    Image(
                        thumb,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                    )
                } else {
                    Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(pal.panel))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.label, color = pal.ink, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(t.pkg, color = pal.muted, fontSize = 8.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun Scripts(onBack: () -> Unit, tick: () -> Unit) {
    val ctx = LocalContext.current
    val pal = LocalPal.current
    val dir = remember { presetDir(ctx).also { runCatching { it.mkdirs() } } }
    var files by remember { mutableStateOf(dir.listFiles()?.filter { it.isFile && it.name.endsWith(".js") } ?: emptyList()) }

    fun reread() {
        files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".js") } ?: emptyList()
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        SmallBtn("back", onBack)
        Spacer(Modifier.width(9.dp))
        Text("your scripts", color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        SmallBtn("refresh") { tick(); reread() }
    }
    Spacer(Modifier.height(8.dp))
    Text(dir.absolutePath, color = pal.muted, fontSize = 8.5.sp)
    Spacer(Modifier.height(10.dp))
    Column(Modifier.verticalScroll(rememberScrollState())) {
        files.forEach { f ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, pal.line, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Ic(Ic.CODE, pal.gold, 14.dp)
                Spacer(Modifier.width(9.dp))
                Text(f.name, color = pal.ink, fontSize = 10.sp, modifier = Modifier.weight(1f), maxLines = 1)
                Text("${f.length() / 1024} kb", color = pal.muted, fontSize = 8.5.sp)
            }
            Spacer(Modifier.height(6.dp))
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(
        "scripts in this folder are offered on the patch and spawn screens. tomahawk.js is the one loaded by default.",
        color = pal.muted,
        fontSize = 9.sp,
        lineHeight = 13.sp
    )
}

@Composable
private fun Work(
    mode: Int,
    busy: Boolean,
    note: String,
    prog: Progress?,
    logs: List<String>,
    onBack: () -> Unit
) {
    val pal = LocalPal.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        SmallBtn("back", onBack)
        Spacer(Modifier.width(9.dp))
        Text(if (mode == 2) "spawn & hide" else "patch", color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
    Spacer(Modifier.height(12.dp))
    if (prog != null) {
        Text(prog.stage.label, color = pal.gold, fontSize = 10.sp)
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { prog.fraction },
            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(99.dp)),
            color = pal.gold,
            trackColor = pal.line
        )
        Spacer(Modifier.height(10.dp))
    } else if (busy) {
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(99.dp)),
            color = pal.gold,
            trackColor = pal.line
        )
        Spacer(Modifier.height(10.dp))
    }
    if (note.isNotBlank()) {
        val bad = note.contains("fail", true) || note.contains("not ", true)
        Text(note, color = if (bad) pal.bad else pal.muted, fontSize = 10.sp, lineHeight = 14.sp)
        Spacer(Modifier.height(10.dp))
    }
    if (mode == 2) {
        Text(
            "the game launches, then the guard attaches while it is still loading. no overlay is drawn, so there is nothing on screen to find.",
            color = pal.muted, fontSize = 9.sp, lineHeight = 13.sp
        )
        Spacer(Modifier.height(10.dp))
    }
    Text("log", color = pal.gold, fontSize = 10.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(4.dp))
    Column(Modifier.verticalScroll(rememberScrollState())) {
        logs.takeLast(40).forEach { Text(it, color = pal.muted, fontSize = 9.sp, lineHeight = 13.sp) }
    }
}

@Composable
private fun Help() {
    val pal = LocalPal.current
    Text("what each button does", color = pal.ink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(10.dp))
    HelpRow(Ic.SHIELD, "Patch Apk", "Copies the game, patches its manifest, injects the loader, embeds the gadget, signs the result and opens the installer. Nothing stays on the device while you play, so there is nothing to detect. You lose the store copy.")
    HelpRow(Ic.PLAY, "Run A Vanilla Game", "Pushes a script into a game that is already running. Fast, but the anti cheat has already done its first sweep, so this is the weakest option. Needs the link.")
    HelpRow(Ic.CODE, "Add Your Own Scripts", "Shows the folder your scripts live in. Anything ending in .js can be loaded by the patch and spawn screens. tomahawk.js is the default.")
    HelpRow(Ic.GHOST, "Spawn & Hide", "Launches the game and attaches during the loading screen, before the first anti cheat check, with the signature guard armed at zero delay and no overlay. Best live option. Needs the link.")
}

@Composable
private fun HelpRow(icon: Ic, title: String, text: String) {
    val pal = LocalPal.current
    Row(Modifier.padding(vertical = 7.dp)) {
        Ic(icon, pal.gold, 15.dp)
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, color = pal.ink, fontSize = 10.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            Text(text, color = pal.muted, fontSize = 9.5.sp, lineHeight = 14.sp)
        }
    }
}

@Composable
private fun Settings(
    ctx: Context,
    dark: Boolean,
    sound: Boolean,
    stealth: Int,
    connected: Boolean,
    phase: String,
    note: String,
    onDark: (Boolean) -> Unit,
    onSound: (Boolean) -> Unit,
    onStealth: (Int) -> Unit,
    onArm: () -> Unit,
    onClose: () -> Unit
) {
    val pal = LocalPal.current
    var code by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var pairNote by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("SETTINGS", color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.2.sp)
        Spacer(Modifier.weight(1f))
        SmallBtn("close", onClose)
    }
    Spacer(Modifier.height(6.dp))

    SwitchRow("dark mode", dark) { onDark(it) }
    SwitchRow("click sound", sound) { onSound(it) }

    Spacer(Modifier.height(8.dp))
    Text("stealth level", color = pal.ink, fontSize = 10.sp)
    Spacer(Modifier.height(6.dp))
    Row {
        listOf("off", "balanced", "max").forEachIndexed { i, label ->
            val on = stealth == i
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (on) pal.gold else Color.Transparent)
                    .border(1.dp, if (on) pal.gold else pal.line, RoundedCornerShape(8.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onStealth(i) }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(label, color = if (on) pal.bg else pal.muted, fontSize = 9.5.sp, fontWeight = FontWeight.Medium)
            }
            if (i < 2) Spacer(Modifier.width(6.dp))
        }
    }
    Spacer(Modifier.height(4.dp))
    Text(
        when (stealth) {
            0 -> "signature spoof only"
            2 -> "every layer, plus thread and process hiding"
            else -> "signatures, maps and debug flags"
        },
        color = pal.muted, fontSize = 8.5.sp
    )

    Spacer(Modifier.height(14.dp))
    Text("wireless debugging", color = pal.ink, fontSize = 10.sp)
    Spacer(Modifier.height(3.dp))
    Text(
        if (connected) "connected · $phase"
        else "not paired. in the headset open settings, developer, wireless debugging, pair with code.",
        color = pal.muted, fontSize = 8.5.sp, lineHeight = 12.sp
    )
    Spacer(Modifier.height(7.dp))
    Row {
        Field(code, "6-digit code", Modifier.weight(1f)) { code = it.filter(Char::isDigit).take(6) }
        Spacer(Modifier.width(6.dp))
        Field(port, "port", Modifier.width(78.dp)) { port = it.filter(Char::isDigit).take(5) }
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(pal.gold)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    if (code.isBlank()) {
                        pairNote = "enter the code first"
                    } else {
                        pairNote = "pairing"
                        scope.launch { Wireless.pair(ctx, code, port.toIntOrNull() ?: 0) }
                    }
                }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center
        ) {
            Text("pair", color = pal.bg, fontSize = 9.5.sp, fontWeight = FontWeight.Medium)
        }
    }
    Spacer(Modifier.height(7.dp))
    Row {
        SmallBtn(if (connected) "reconnect" else "connect") {
            scope.launch { Wireless.connect(ctx, port.toIntOrNull() ?: 0) }
        }
        Spacer(Modifier.width(6.dp))
        SmallBtn("arm helper") { onArm() }
        Spacer(Modifier.width(6.dp))
        SmallBtn("forget") { Wireless.forget(ctx) }
    }
    if (pairNote.isNotBlank() || note.isNotBlank()) {
        Spacer(Modifier.height(7.dp))
        Text(pairNote.ifBlank { note }, color = pal.muted, fontSize = 9.sp, lineHeight = 13.sp)
    }
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun SwitchRow(label: String, on: Boolean, change: (Boolean) -> Unit) {
    val pal = LocalPal.current
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = pal.ink, fontSize = 10.sp)
        Spacer(Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = change)
    }
}

@Composable
private fun Field(value: String, hint: String, modifier: Modifier, change: (String) -> Unit) {
    val pal = LocalPal.current
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, pal.line, RoundedCornerShape(8.dp))
            .padding(horizontal = 9.dp, vertical = 8.dp)
    ) {
        if (value.isEmpty()) Text(hint, color = pal.muted, fontSize = 9.5.sp)
        androidx.compose.foundation.text.BasicTextField(
            value = value,
            onValueChange = change,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            textStyle = androidx.compose.ui.text.TextStyle(color = pal.ink, fontSize = 9.5.sp),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(pal.gold)
        )
    }
}

@Composable
private fun SmallBtn(text: String, onClick: () -> Unit) {
    val pal = LocalPal.current
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, pal.line, RoundedCornerShape(8.dp))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClick() }
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Text(text, color = pal.muted, fontSize = 9.5.sp)
    }
}

@Composable
private fun Sheet(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val pal = LocalPal.current
    val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClose() }
    ) {
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clip(shape)
                .background(pal.panel)
                .border(1.dp, pal.line, shape)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            content = content
        )
    }
}
