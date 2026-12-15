package ai.venice.goldeneyes

import android.content.Context
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class Pg { HOME, PICK, SCRIPTS, DEF, LOG, WORK, LIVE }

// Sounds.rememberTap is a plain function, not an extension, so this makes it
// chainable. Every control in the app goes through it.
@Composable
fun Modifier.tap(kind: SoundKind = SoundKind.CLICK, onClick: () -> Unit): Modifier =
    then(rememberTap(kind, onClick))

fun presetDir(ctx: Context): File = File(ctx.filesDir, "presets").apply { mkdirs() }

// First run puts the shipped presets on disk, so the editor and the default
// picker have something to work with.
fun seedPresets(ctx: Context) {
    val dir = presetDir(ctx)
    val names = runCatching { ctx.assets.list("presets")?.toList() }.getOrNull() ?: return
    for (n in names) {
        val f = File(dir, n)
        if (f.exists() && f.length() > 0L) continue
        runCatching {
            ctx.assets.open("presets/$n").use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        }
    }
}

@Composable
fun App(ctx: Context) {
    var dark by remember { mutableStateOf(Prefs.dark(ctx)) }
    var sound by remember { mutableStateOf(Prefs.sound(ctx)) }
    var stealth by remember { mutableStateOf(Prefs.stealth(ctx)) }
    var armDelay by remember { mutableStateOf(Prefs.delay(ctx)) }
    var scr by remember { mutableStateOf(Pg.HOME) }
    var mode by remember { mutableStateOf(1) }
    var settings by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<Target>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var armNote by remember { mutableStateOf("") }
    var prog by remember { mutableStateOf<Progress?>(null) }
    var toastOn by remember { mutableStateOf(false) }
    var toastText by remember { mutableStateOf("") }
    var toastGood by remember { mutableStateOf(true) }
    var toastSeq by remember { mutableStateOf(0) }
    var defaultName by remember { mutableStateOf(Prefs.defaultScript(ctx)) }
    val link by Wireless.state.collectAsState()
    val logs by Log.lines.collectAsState()
    val scope = rememberCoroutineScope()
    // Pairing has to outlive the sheet, and a remembered scope dies with the
    // composable that owns it, so this one belongs to the whole app.
    val work = remember { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    val clip = LocalClipboardManager.current
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun fire(kind: SoundKind) { if (sound) Sounds.play(ctx, kind) }

    fun say(text: String, good: Boolean = true) {
        toastText = text
        toastGood = good
        toastSeq++
        fire(if (good) SoundKind.OK else SoundKind.BAD)
    }

    fun copy(text: String) {
        if (text.isBlank()) {
            say("nothing to copy", false)
            return
        }
        clip.setText(AnnotatedString(text))
        say("copied")
    }

    fun paste(into: (String) -> Unit) {
        val t = clip.getText()?.text
        if (t.isNullOrBlank()) {
            say("clipboard is empty", false)
            return
        }
        into(t)
        say("pasted")
    }

    // A package manager read can throw on its own, and an unguarded throw inside
    // the launch would cancel the coroutine and leave the picker stuck on the
    // loading line for good. Fall back to an empty list so the screen resolves.
    fun load() {
        scope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching { listApps(ctx) }.getOrElse {
                    Log.d("app scan failed: ${it.message}")
                    emptyList()
                }
            }
            apps = list
        }
    }

    LaunchedEffect(Unit) { load() }
    // the list goes stale while the user installs or uninstalls something
    LaunchedEffect(scr) {
        if (scr == Pg.PICK) {
            apps = null
            load()
        }
    }
    LaunchedEffect(toastSeq) {
        if (toastSeq == 0) return@LaunchedEffect
        toastOn = true
        delay(1700)
        toastOn = false
    }
    DisposableEffect(Unit) {
        onDispose {
            Sounds.release()
            work.cancel()
        }
    }

    val sheetOpen = settings || help

    fun leaveLive() {
        scope.launch {
            runCatching { Wireless.close() }
            LiveService.stop(ctx)
            runCatching { Runtime.stop() }
            Log.clear()
        }
    }

    BackHandler(enabled = sheetOpen) {
        if (help) help = false else settings = false
    }
    BackHandler(enabled = !sheetOpen && scr != Pg.HOME) {
        if (scr == Pg.LIVE) leaveLive()
        scr = Pg.HOME
        prog = null
        note = ""
    }

    GeTheme(dark) {
        CompositionLocalProvider(LocalSound provides ::fire) {
            val pal = LocalPal.current
            Box(Modifier.fillMaxSize().background(pal.bg)) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    TopBar(
                        connected = link.connected,
                        note = link.note,
                        onSettings = {
                            armNote = ""
                            settings = true
                        },
                        onLink = {
                            if (link.connected) {
                                scope.launch { Wireless.close() }
                            } else {
                                armNote = ""
                                settings = true
                            }
                        }
                    )
                    Spacer(Modifier.height(14.dp))

                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        key(scr) {
                            Rise {
                                when (scr) {
                                    Pg.HOME -> Home(
                                        connected = link.connected,
                                        defaultName = defaultName,
                                        onTile = { which ->
                                            when (which) {
                                                1 -> { mode = 1; scr = Pg.PICK }
                                                2 -> {
                                                    if (!link.connected) {
                                                        armNote = ""
                                                        settings = true
                                                    } else {
                                                        LiveService.start(ctx)
                                                        if (Build.VERSION.SDK_INT >= 33) {
                                                            notifPerm.launch("android.permission.POST_NOTIFICATIONS")
                                                        }
                                                        note = ""
                                                        scr = Pg.LIVE
                                                    }
                                                }
                                                3 -> scr = Pg.SCRIPTS
                                                4 -> {
                                                    if (!link.connected) {
                                                        armNote = ""
                                                        settings = true
                                                    } else {
                                                        mode = 2
                                                        scr = Pg.PICK
                                                    }
                                                }
                                                5 -> scr = Pg.DEF
                                                else -> scr = Pg.LOG
                                            }
                                        },
                                        onHelp = { help = true }
                                    )

                                    Pg.PICK -> Picker(
                                        apps = apps,
                                        title = if (mode == 1) "patch which game?" else "spawn into which game?",
                                        onBack = { scr = Pg.HOME },
                                        onRefresh = { apps = null; load() },
                                        onPick = { t ->
                                            note = ""
                                            prog = null
                                            scr = Pg.WORK
                                            scope.launch {
                                                busy = true
                                                val script = runCatching {
                                                    File(presetDir(ctx), defaultName).readText()
                                                }.getOrDefault("")
                                                if (mode == 1) {
                                                    runCatching {
                                                        pipeline(ctx, Options(t, script, false, stealth > 0, armDelay))
                                                            .collect { p -> prog = p; if (p.note.isNotBlank()) note = p.note }
                                                    }.onFailure { note = it.message ?: "failed" }
                                                } else {
                                                    note = spawnAndHide(ctx, t, script)
                                                }
                                                busy = false
                                            }
                                        }
                                    )

                                    Pg.SCRIPTS -> Scripts(
                                        onBack = { scr = Pg.HOME },
                                        onPaste = ::paste,
                                        onSay = ::say
                                    )

                                    Pg.DEF -> Defaults(
                                        current = defaultName,
                                        onBack = { scr = Pg.HOME },
                                        onPick = { name ->
                                            defaultName = name
                                            Prefs.setDefaultScript(ctx, name)
                                            say("$name is the default")
                                        }
                                    )

                                    Pg.LOG -> Logs(
                                        logs = logs,
                                        onBack = { scr = Pg.HOME },
                                        onCopy = { copy(logs.joinToString("\n")) },
                                        onClear = {
                                            Log.clear()
                                            say("log cleared")
                                        }
                                    )

                                    Pg.WORK -> Work(
                                        mode = mode,
                                        busy = busy,
                                        note = note,
                                        prog = prog,
                                        logs = logs,
                                        onBack = { scr = Pg.HOME; prog = null; note = "" },
                                        onCopy = { copy(logs.joinToString("\n")) }
                                    )

                                    Pg.LIVE -> Stock(ctx, apps) {
                                        leaveLive()
                                        scr = Pg.HOME
                                    }
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = settings,
                    enter = slideInVertically(tween(260)) { it } + fadeIn(tween(180)),
                    exit = slideOutVertically(tween(220)) { it } + fadeOut(tween(160)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Sheet({ settings = false }) {
                        Settings(
                            ctx = ctx,
                            dark = dark,
                            sound = sound,
                            stealth = stealth,
                            armDelay = armDelay,
                            connected = link.connected,
                            phase = link.phase,
                            note = armNote,
                            work = work,
                            onDark = { dark = it; Prefs.setDark(ctx, it) },
                            onSound = { sound = it; Prefs.setSound(ctx, it) },
                            onStealth = { stealth = it; Prefs.setStealth(ctx, it) },
                            onDelay = { armDelay = it; Prefs.setDelay(ctx, it) },
                            onNote = { armNote = it },
                            onForget = {
                                work.launch {
                                    runCatching { Wireless.forget(ctx) }
                                    armNote = "forgotten, pair again"
                                }
                            },
                            onClose = { settings = false }
                        )
                    }
                }

                AnimatedVisibility(
                    visible = help,
                    enter = slideInVertically(tween(260)) { it } + fadeIn(tween(180)),
                    exit = slideOutVertically(tween(220)) { it } + fadeOut(tween(160)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Sheet({ help = false }) { Help() }
                }

                AnimatedVisibility(
                    visible = toastOn,
                    enter = fadeIn(tween(120)),
                    exit = fadeOut(tween(220)),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(18.dp)
                ) {
                    val p2 = LocalPal.current
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (toastGood) p2.panel else p2.bad)
                            .border(1.dp, if (toastGood) p2.line else p2.bad, RoundedCornerShape(14.dp))
                            .padding(horizontal = 16.dp, vertical = 11.dp)
                    ) {
                        Text(
                            toastText,
                            color = if (toastGood) p2.ink else Color.White,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ bits

@Composable
private fun Dot(on: Boolean, good: Color, off: Color) {
    Box(Modifier.size(7.dp).clip(CircleShape).background(if (on) good else off))
}

@Composable
private fun TapIcon(kind: Ic, tint: Color, onClick: () -> Unit) {
    val pal = LocalPal.current
    Box(
        Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(pal.panel)
            .border(1.dp, pal.line, RoundedCornerShape(11.dp))
            .tap(SoundKind.CLICK, onClick),
        contentAlignment = Alignment.Center
    ) { Ic(kind, tint, 17.dp) }
}

@Composable
private fun Pill(text: String, on: Boolean, onClick: () -> Unit) {
    val pal = LocalPal.current
    Box(
        Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (on) pal.gold else pal.panel)
            .border(1.dp, if (on) pal.gold else pal.line, RoundedCornerShape(9.dp))
            .padding(horizontal = 12.dp, vertical = 7.dp)
            .tap(SoundKind.TOGGLE, onClick)
    ) {
        Text(
            text,
            color = if (on) pal.bg else pal.muted,
            fontSize = 11.sp,
            fontWeight = if (on) FontWeight.Bold else FontWeight.Normal
        )
    }
}

@Composable
private fun Head(title: String, onBack: () -> Unit, onAction: (@Composable RowScope.() -> Unit)? = null) {
    val pal = LocalPal.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .clip(RoundedCornerShape(9.dp))
                .background(pal.panel)
                .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .tap(SoundKind.CLOSE, onBack)
        ) { Text("back", color = pal.muted, fontSize = 11.sp) }
        Spacer(Modifier.width(10.dp))
        Text(title, color = pal.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        onAction?.invoke(this)
    }
}

@Composable
private fun Empty(text: String) {
    val pal = LocalPal.current
    Box(Modifier.fillMaxWidth().padding(vertical = 30.dp), contentAlignment = Alignment.Center) {
        Text(text, color = pal.muted, fontSize = 12.sp)
    }
}

@Composable
private fun Note(text: String, bad: Boolean = false) {
    val pal = LocalPal.current
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(pal.panel)
            .border(1.dp, if (bad) pal.bad else pal.line, RoundedCornerShape(11.dp))
            .padding(11.dp)
    ) {
        Text(text, color = if (bad) pal.bad else pal.ink, fontSize = 12.sp)
    }
}

// ------------------------------------------------------------------ chrome

@Composable
private fun TopBar(connected: Boolean, note: String, onSettings: () -> Unit, onLink: () -> Unit) {
    val pal = LocalPal.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(pal.panel)
                .border(1.dp, pal.line, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) { Ic(Ic.GHOST, pal.gold, 18.dp) }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "GOLDENEYE",
                color = pal.ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.8.sp
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(connected, pal.good, pal.muted)
                Spacer(Modifier.width(5.dp))
                Text(
                    if (connected) "linked" else note.ifBlank { "not linked" },
                    color = if (connected) pal.good else pal.muted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        TapIcon(Ic.LINK, if (connected) pal.gold else pal.muted, onLink)
        Spacer(Modifier.width(7.dp))
        TapIcon(Ic.GEAR, pal.muted, onSettings)
    }
}

@Composable
private fun Rise(content: @Composable () -> Unit) {
    var on by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { on = true }
    val a by animateFloatAsState(if (on) 1f else 0f, tween(240), label = "rise")
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            alpha = a
            translationY = (1f - a) * 26f
        }
    ) { content() }
}

@Composable
private fun Sheet(onClose: () -> Unit, content: @Composable () -> Unit) {
    val pal = LocalPal.current
    val scrim = remember { MutableInteractionSource() }
    val inner = remember { MutableInteractionSource() }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(interactionSource = scrim, indication = null) { onClose() }
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.93f)
                .align(Alignment.BottomCenter)
                .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                .background(pal.bg)
                .border(1.dp, pal.line, RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                .clickable(interactionSource = inner, indication = null) {}
                .verticalScroll(rememberScrollState())
                .padding(18.dp)
        ) { content() }
    }
}

// ------------------------------------------------------------------ home

@Composable
private fun Home(connected: Boolean, defaultName: String, onTile: (Int) -> Unit, onHelp: () -> Unit) {
    val pal = LocalPal.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text("what are we doing", color = pal.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "patch a copy of a game, or attach to the one already running",
            color = pal.muted,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(16.dp))

        Tile(1, Ic.SHIELD, "patch a game", "rebuild, sign and install a copy with the gadget hidden inside", true, onTile)
        Spacer(Modifier.height(9.dp))
        Tile(2, Ic.LINK, "go live", "attach to a running stock game, no install", connected, onTile)
        Spacer(Modifier.height(9.dp))
        Tile(3, Ic.CODE, "scripts", "write, paste and keep your scripts", true, onTile)
        Spacer(Modifier.height(9.dp))
        Tile(4, Ic.PLAY, "spawn and hide", "launch the game and attach before the first sweep", connected, onTile)
        Spacer(Modifier.height(9.dp))
        Tile(5, Ic.GHOST, "default script", "the one the patch and spawn use", true, onTile)
        Spacer(Modifier.height(9.dp))
        Tile(6, Ic.INFO, "log", "what the last run said", true, onTile)

        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("default", color = pal.muted, fontSize = 11.sp)
            Spacer(Modifier.width(6.dp))
            Text(defaultName, color = pal.gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Box(
                Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(pal.panel)
                    .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .tap(SoundKind.OPEN, onHelp)
            ) { Text("how it works", color = pal.muted, fontSize = 11.sp) }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun Tile(index: Int, icon: Ic, title: String, sub: String, enabled: Boolean, onTile: (Int) -> Unit) {
    val pal = LocalPal.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(pal.panel)
            .border(1.dp, pal.line, RoundedCornerShape(14.dp))
            .padding(13.dp)
            .tap(SoundKind.CLICK) { onTile(index) },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(pal.bg),
            contentAlignment = Alignment.Center
        ) { Ic(icon, if (enabled) pal.gold else pal.muted, 18.dp) }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = pal.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(sub, color = pal.muted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(6.dp))
        Text(">", color = pal.muted, fontSize = 15.sp)
    }
}

// ------------------------------------------------------------------ picker

@Composable
private fun Picker(
    apps: List<Target>?,
    title: String,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onPick: (Target) -> Unit
) {
    val pal = LocalPal.current
    val ctx = LocalContext.current
    val icons = remember { mutableStateMapOf<String, ImageBitmap?>() }

    LaunchedEffect(apps) {
        apps?.forEach { t ->
            if (!icons.containsKey(t.pkg)) {
                icons[t.pkg] = runCatching {
                    ctx.packageManager.getApplicationIcon(t.pkg).toBitmap(72, 72).asImageBitmap()
                }.getOrNull()
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Head(title, onBack) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(pal.panel)
                    .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .tap(SoundKind.SLIDER, onRefresh)
            ) { Text("refresh", color = pal.muted, fontSize = 11.sp) }
        }
        Spacer(Modifier.height(12.dp))
        when {
            apps == null -> Empty("scanning...")
            apps.isEmpty() -> Empty("no unity game found on this device")
            else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                apps.forEach { t ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, pal.line, RoundedCornerShape(12.dp))
                            .padding(10.dp)
                            .tap(SoundKind.CLICK) { onPick(t) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val thumb = icons[t.pkg]
                        if (thumb != null) {
                            Image(
                                bitmap = thumb,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(34.dp).clip(RoundedCornerShape(9.dp))
                            )
                        } else {
                            Box(
                                Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(pal.panel),
                                contentAlignment = Alignment.Center
                            ) { Ic(Ic.PLAY, pal.muted, 15.dp) }
                        }
                        Spacer(Modifier.width(11.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                t.label,
                                color = pal.ink,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(t.pkg, color = pal.muted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

// ------------------------------------------------------------------ scripts

@Composable
private fun Scripts(onBack: () -> Unit, onPaste: ((String) -> Unit) -> Unit, onSay: (String, Boolean) -> Unit) {
    val pal = LocalPal.current
    val ctx = LocalContext.current
    var files by remember { mutableStateOf(listOf<File>()) }
    var opened by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }

    fun refresh() {
        files = presetDir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".js") }
            ?.sortedBy { it.name.lowercase() } ?: emptyList()
    }

    LaunchedEffect(Unit) { refresh() }

    Column(Modifier.fillMaxSize()) {
        if (opened == null) {
            Head("scripts", onBack) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(pal.panel)
                        .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .tap(SoundKind.OPEN) {
                            val name = "new-" + (System.currentTimeMillis() / 1000) + ".js"
                            runCatching { File(presetDir(ctx), name).writeText("// " + name + "\n") }
                            opened = name
                            text = "// " + name + "\n"
                            refresh()
                        }
                ) { Text("new", color = pal.muted, fontSize = 11.sp) }
            }
            Spacer(Modifier.height(12.dp))
            if (files.isEmpty()) {
                Empty("no scripts yet, tap new")
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    files.forEach { f ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.dp, pal.line, RoundedCornerShape(12.dp))
                                .padding(11.dp)
                                .tap(SoundKind.OPEN) {
                                    opened = f.name
                                    text = runCatching { f.readText() }.getOrDefault("")
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Ic(Ic.CODE, pal.gold, 16.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f.name, color = pal.ink, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(f.length().toString() + " bytes", color = pal.muted, fontSize = 10.sp)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        } else {
            Head(opened ?: "", { opened = null; refresh() }) {
                Row {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(pal.panel)
                            .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                            .padding(horizontal = 9.dp, vertical = 6.dp)
                            .tap(SoundKind.SLIDER) { onPaste { text = it } }
                    ) { Text("paste", color = pal.muted, fontSize = 11.sp) }
                    Spacer(Modifier.width(7.dp))
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(pal.gold)
                            .padding(horizontal = 9.dp, vertical = 6.dp)
                            .tap(SoundKind.OK) {
                                val name = opened
                                if (name != null) {
                                    runCatching { File(presetDir(ctx), name).writeText(text) }
                                        .onSuccess { onSay("saved " + name, true) }
                                        .onFailure { onSay("could not save: " + it.message, false) }
                                }
                            }
                    ) { Text("save", color = pal.bg, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                    Spacer(Modifier.width(7.dp))
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(pal.panel)
                            .border(1.dp, pal.bad, RoundedCornerShape(9.dp))
                            .padding(horizontal = 9.dp, vertical = 6.dp)
                            .tap(SoundKind.BAD) {
                                val name = opened
                                if (name != null) {
                                    File(presetDir(ctx), name).delete()
                                    onSay("deleted " + name, true)
                                    opened = null
                                    refresh()
                                }
                            }
                    ) { Text("delete", color = pal.bad, fontSize = 11.sp) }
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(12.dp))
                    .background(pal.panel)
                    .border(1.dp, pal.line, RoundedCornerShape(12.dp))
                    .padding(11.dp)
            ) {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    textStyle = TextStyle(
                        color = pal.ink,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    cursorBrush = SolidColor(pal.gold)
                )
            }
        }
    }
}

// ------------------------------------------------------------------ defaults

@Composable
private fun Defaults(current: String, onBack: () -> Unit, onPick: (String) -> Unit) {
    val pal = LocalPal.current
    val ctx = LocalContext.current
    var files by remember { mutableStateOf(listOf<File>()) }
    LaunchedEffect(Unit) {
        files = presetDir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".js") }
            ?.sortedBy { it.name.lowercase() } ?: emptyList()
    }
    Column(Modifier.fillMaxSize()) {
        Head("default script", onBack)
        Spacer(Modifier.height(12.dp))
        if (files.isEmpty()) {
            Empty("no scripts yet, add one on the scripts screen")
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                files.forEach { f ->
                    val on = f.name == current
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (on) pal.panel else Color.Transparent)
                            .border(1.dp, if (on) pal.gold else pal.line, RoundedCornerShape(12.dp))
                            .padding(11.dp)
                            .tap(SoundKind.TOGGLE) { onPick(f.name) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Ic(if (on) Ic.SHIELD else Ic.CODE, if (on) pal.gold else pal.muted, 16.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(f.name, color = pal.ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        if (on) Text("in use", color = pal.gold, fontSize = 10.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

// ------------------------------------------------------------------ log

@Composable
private fun Logs(logs: List<String>, onBack: () -> Unit, onCopy: () -> Unit, onClear: () -> Unit) {
    val pal = LocalPal.current
    Column(Modifier.fillMaxSize()) {
        Head("log", onBack) {
            Row {
                Pill("copy", false, onCopy)
                Spacer(Modifier.width(7.dp))
                Pill("clear", false, onClear)
            }
        }
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(12.dp))
                .background(pal.panel)
                .border(1.dp, pal.line, RoundedCornerShape(12.dp))
                .verticalScroll(rememberScrollState())
                .padding(11.dp)
        ) {
            Text(
                logs.joinToString("\n").ifBlank { "nothing logged yet" },
                color = if (logs.isEmpty()) pal.muted else pal.ink,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

// ------------------------------------------------------------------ work

@Composable
private fun Work(
    mode: Int,
    busy: Boolean,
    note: String,
    prog: Progress?,
    logs: List<String>,
    onBack: () -> Unit,
    onCopy: () -> Unit
) {
    val pal = LocalPal.current
    Column(Modifier.fillMaxSize()) {
        Head(if (mode == 1) "patching" else "spawning", onBack) { Pill("copy log", false, onCopy) }
        Spacer(Modifier.height(14.dp))
        if (prog != null) {
            Text(prog.stage.label, color = pal.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { prog.fraction },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                color = pal.gold,
                trackColor = pal.panel
            )
            Spacer(Modifier.height(12.dp))
        } else if (busy) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                color = pal.gold,
                trackColor = pal.panel
            )
            Spacer(Modifier.height(12.dp))
        }
        if (note.isNotBlank()) {
            Note(note, bad = !busy && prog == null)
            Spacer(Modifier.height(12.dp))
        }
        Box(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(12.dp))
                .background(pal.panel)
                .border(1.dp, pal.line, RoundedCornerShape(12.dp))
                .verticalScroll(rememberScrollState())
                .padding(11.dp)
        ) {
            Text(
                logs.joinToString("\n").ifBlank { "waiting for output" },
                color = pal.muted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

// ------------------------------------------------------------------ help

@Composable
private fun Help() {
    val pal = LocalPal.current
    Column(Modifier.fillMaxWidth()) {
        Text("how this works", color = pal.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Note("this is short on purpose. it is the whole thing.")
        Spacer(Modifier.height(14.dp))
        Text("patch a game", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(
            "a copy of the game is rebuilt with a hidden loader and a renamed gadget inside. it is signed " +
                "with a key that copies the store certificate's name, then handed to the installer. uninstall " +
                "the store copy first, the signatures cannot match.",
            color = pal.muted,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(14.dp))
        Text("go live", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(
            "the game is left alone. a small server is pushed to the device, the game is launched, and the " +
                "injector attaches to the running process. scripts can be sent, swapped and stopped while it plays.",
            color = pal.muted,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(14.dp))
        Text("pairing", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(
            "wireless debugging has to be on. open pair with code on the headset, type the six digits in " +
                "settings, then connect. once paired it reconnects on its own.",
            color = pal.muted,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(14.dp))
        Text("guard and stealth", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(
            "the guard scrubs thread names and the memory map, and checks the installer certificate. stealth " +
                "picks how much of that runs. the delay is how long after launch the guard arms.",
            color = pal.muted,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(20.dp))
    }
}

// ------------------------------------------------------------------ settings

@Composable
private fun Settings(
    ctx: Context,
    dark: Boolean,
    sound: Boolean,
    stealth: Int,
    armDelay: Int,
    connected: Boolean,
    phase: String,
    note: String,
    work: CoroutineScope,
    onDark: (Boolean) -> Unit,
    onSound: (Boolean) -> Unit,
    onStealth: (Int) -> Unit,
    onDelay: (Int) -> Unit,
    onNote: (String) -> Unit,
    onForget: () -> Unit,
    onClose: () -> Unit
) {
    val pal = LocalPal.current
    var code by remember { mutableStateOf("") }
    var pairing by remember { mutableStateOf(false) }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("settings", color = pal.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Pill("close", false, onClose)
    }
    Spacer(Modifier.height(14.dp))

    Note(
        if (connected) "linked" else if (phase.isBlank() || phase == "idle") "not linked" else phase,
        bad = !connected
    )
    if (note.isNotBlank()) {
        Spacer(Modifier.height(8.dp))
        Text(note, color = pal.muted, fontSize = 11.sp)
    }

    Spacer(Modifier.height(16.dp))
    Text("pair this headset", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(5.dp))
    Text(
        "1. turn wireless debugging on\n2. tap pair with code on the headset and leave the dialog up\n3. type the six digits here",
        color = pal.muted,
        fontSize = 11.sp
    )
    Spacer(Modifier.height(9.dp))
    OutlinedTextField(
        value = code,
        onValueChange = { v -> code = v.filter { it.isDigit() }.take(6) },
        label = { Text("six digit code", color = pal.muted, fontSize = 11.sp) },
        singleLine = true,
        enabled = !pairing,
        modifier = Modifier.fillMaxWidth(),
        textStyle = TextStyle(color = pal.ink, fontSize = 14.sp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = pal.gold,
            unfocusedBorderColor = pal.line,
            cursorColor = pal.gold
        )
    )
    Spacer(Modifier.height(9.dp))
    Row {
        Pill(if (pairing) "pairing..." else "pair", true) {
            if (pairing) return@Pill
            if (code.length != 6) {
                onNote("the code is six digits")
                return@Pill
            }
            pairing = true
            onNote("pairing, watch the headset")
            // runs on the app scope, so closing this sheet does not abort it
            work.launch {
                runCatching { Wireless.close() }
                runCatching { Wireless.pair(ctx, code) }
                    .onFailure { onNote(it.message ?: "pair failed") }
                onNote("connecting")
                runCatching { Wireless.connect(ctx) }
                    .onFailure { onNote(it.message ?: "connect failed") }
                onNote(Wireless.state.value.note)
                pairing = false
            }
        }
        Spacer(Modifier.width(8.dp))
        Pill("connect", false) {
            work.launch {
                onNote("connecting")
                runCatching { Wireless.connect(ctx) }
                    .onFailure { onNote(it.message ?: "connect failed") }
                onNote(Wireless.state.value.note)
            }
        }
        Spacer(Modifier.width(8.dp))
        Pill("forget", false) { onForget() }
    }

    Spacer(Modifier.height(20.dp))
    Text("stealth", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    Row {
        Pill("off", stealth == 0) { onStealth(0) }
        Spacer(Modifier.width(8.dp))
        Pill("balanced", stealth == 1) { onStealth(1) }
        Spacer(Modifier.width(8.dp))
        Pill("max", stealth == 2) { onStealth(2) }
    }
    Spacer(Modifier.height(16.dp))
    Text("guard delay: " + armDelay + " ms", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Slider(
        value = armDelay.toFloat(),
        onValueChange = { onDelay(it.toInt()) },
        valueRange = 0f..20000f,
        steps = 19,
        colors = SliderDefaults.colors(
            thumbColor = pal.gold,
            activeTrackColor = pal.gold,
            inactiveTrackColor = pal.panel
        )
    )

    Spacer(Modifier.height(12.dp))
    Text("look", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    Row {
        Pill(if (dark) "dark" else "light", true) { onDark(!dark) }
        Spacer(Modifier.width(8.dp))
        Pill(if (sound) "sound on" else "sound off", sound) { onSound(!sound) }
    }

    Spacer(Modifier.height(20.dp))
    Note("the guard only matters when the game checks who signed it. leave stealth on balanced unless something fights back.")
    Spacer(Modifier.height(24.dp))
}
