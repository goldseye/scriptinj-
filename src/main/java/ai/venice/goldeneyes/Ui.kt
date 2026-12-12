package ai.venice.goldeneyes

import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class Pg { HOME, PICK, SCRIPTS, DEF, LOG, WORK, LIVE }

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

    fun load() {
        scope.launch {
            val list = withContext(Dispatchers.IO) { listApps(ctx) }
            withContext(Dispatchers.IO) { Thumbs.preload(ctx, list.map { it.pkg }) }
            apps = list
        }
    }

    LaunchedEffect(Unit) { load() }
    LaunchedEffect(toastSeq) {
        if (toastSeq == 0) return@LaunchedEffect
        toastOn = true
        delay(1700)
        toastOn = false
    }
    DisposableEffect(Unit) { onDispose { Sounds.release() } }

    GeTheme(dark) {
        CompositionLocalProvider(LocalSound provides ::fire) {
            val pal = LocalPal.current
            Box(Modifier.fillMaxSize().background(pal.bg)) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    TopBar(
                        connected = link.connected,
                        note = link.note,
                        onSettings = { settings = true },
                        onLink = {
                            if (link.connected) scope.launch { Wireless.close() } else settings = true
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
                                                    if (!link.connected) {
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
                                        Wireless.close()
                                        LiveService.stop(ctx)
                                        scr = Pg.HOME
                                        Log.clear()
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
                            onDark = { dark = it; Prefs.setDark(ctx, it) },
                            onSound = { sound = it; Prefs.setSound(ctx, it) },
                            onStealth = { stealth = it; Prefs.setStealth(ctx, it) },
                            onDelay = { armDelay = it },
                            onArm = { scope.launch { armNote = arm(ctx) } },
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

                Box(Modifier.align(Alignment.TopCenter).padding(top = 62.dp)) {
                    AnimatedVisibility(
                        visible = toastOn,
                        enter = slideInVertically(tween(200)) { -it } + fadeIn(tween(150)),
                        exit = slideOutVertically(tween(180)) { -it } + fadeOut(tween(140))
                    ) {
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(pal.panel)
                                .border(1.dp, if (toastGood) pal.good else pal.bad, RoundedCornerShape(99.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (toastGood) {
                                Tick(pal.good)
                            } else {
                                Ic(Ic.INFO, pal.bad, 12.dp)
                            }
                            Spacer(Modifier.width(7.dp))
                            Text(toastText, color = pal.ink, fontSize = 10.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Rise(content: @Composable () -> Unit) {
    var on by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { on = true }
    val a by animateFloatAsState(if (on) 1f else 0f, tween(230), label = "rise")
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = a; translationY = (1f - a) * 16f }) { content() }
}

@Composable
private fun Tick(color: Color, size: Dp = 12.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.14f, h * 0.54f)
            lineTo(w * 0.40f, h * 0.80f)
            lineTo(w * 0.88f, h * 0.24f)
        }
        drawPath(p, color, style = Stroke(width = h * 0.17f, cap = StrokeCap.Round))
    }
}

@Composable
private fun TopBar(connected: Boolean, note: String, onSettings: () -> Unit, onLink: () -> Unit) {
    val pal = LocalPal.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        EyeMark(pal.gold)
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text("GOLDENEYE'S", color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.6.sp)
            Text("SCRIPT INJECTOR", color = pal.muted, fontSize = 9.sp, letterSpacing = 1.6.sp)
        }
        Box(
            Modifier
                .clip(RoundedCornerShape(9.dp))
                .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                .then(rememberTap(SoundKind.OPEN) { onLink() })
                .padding(7.dp)
        ) {
            Ic(if (connected) Ic.LINK else Ic.LOCK, if (connected) pal.good else pal.muted, 14.dp)
        }
        Spacer(Modifier.width(7.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(9.dp))
                .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                .then(rememberTap(SoundKind.OPEN) { onSettings() })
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
        Box(Modifier.size(6.dp).clip(RoundedCornerShape(99.dp)).background(if (connected) pal.good else pal.bad))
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
private fun EyeMark(color: Color, size: Dp = 22.dp) {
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
private fun Home(
    connected: Boolean,
    defaultName: String,
    onTile: (Int) -> Unit,
    onHelp: () -> Unit
) {
    val pal = LocalPal.current

    // Keep all home content in one vertical layout. A Box would stack these
    // rows on top of each other, hiding all but the last items.
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        Row(Modifier.fillMaxWidth()) {
            Tile(Ic.SHIELD, "Patch Apk", "rebuild and sign a copy", false, Modifier.weight(1f)) { onTile(1) }
            Spacer(Modifier.width(9.dp))
            Tile(Ic.PLAY, "Run A Vanilla Game", "attach to a game already running", !connected, Modifier.weight(1f)) { onTile(2) }
        }
        Spacer(Modifier.height(9.dp))
        Row(Modifier.fillMaxWidth()) {
            Tile(Ic.CODE, "Add Your Own Scripts", "paste one and name it", false, Modifier.weight(1f)) { onTile(3) }
            Spacer(Modifier.width(9.dp))
            Tile(Ic.GHOST, "Spawn & Hide", "hooks while the game loads", !connected, Modifier.weight(1f)) { onTile(4) }
        }
        Spacer(Modifier.height(9.dp))
        Row(Modifier.fillMaxWidth()) {
            Tile(Ic.CODE, "Default Script", defaultName, false, Modifier.weight(1f)) { onTile(5) }
            Spacer(Modifier.width(9.dp))
            Tile(Ic.INFO, "Log", "copy errors from here", false, Modifier.weight(1f)) { onTile(6) }
        }
        Spacer(Modifier.height(11.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(11.dp))
                .border(1.dp, pal.line, RoundedCornerShape(11.dp))
                .then(rememberTap(SoundKind.OPEN) { onHelp() })
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Ic(Ic.INFO, pal.muted, 13.dp)
            Spacer(Modifier.width(7.dp))
            Text("what do these do?", color = pal.muted, fontSize = 10.sp)
        }
        Spacer(Modifier.height(10.dp))
        Text("v2.0 · golds.script.inj", color = pal.muted.copy(alpha = 0.65f), fontSize = 8.sp, letterSpacing = 0.4.sp)
    }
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
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .clip(shape)
            .background(pal.panel.copy(alpha = if (locked) 0.55f else 1f))
            .border(1.dp, pal.line, shape)
            .then(rememberTap(SoundKind.CLICK) { onClick() })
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
        Text(sub, color = pal.muted, fontSize = 9.sp, lineHeight = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
        SmallBtn("back", onBack = onBack)
        Spacer(Modifier.width(9.dp))
        Text(title, color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        SmallBtn("refresh", onBack = onRefresh)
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
                    .then(rememberTap(SoundKind.CLICK) { onPick(t) })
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
private fun Scripts(
    onBack: () -> Unit,
    onPaste: ((String) -> Unit) -> Unit,
    onSay: (String, Boolean) -> Unit
) {
    val ctx = LocalContext.current
    val pal = LocalPal.current
    val dir = remember { presetDir(ctx).also { runCatching { it.mkdirs() } } }
    var files by remember { mutableStateOf(dir.listFiles()?.filter { it.isFile && it.name.endsWith(".js") } ?: emptyList()) }
    var name by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf("") }

    fun reread() {
        files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".js") } ?: emptyList()
    }

    fun clean(v: String) = v.trim().replace(Regex("[^A-Za-z0-9_-]"), "-").trim('-')

    fun save() {
        val n = clean(name)
        if (n.isBlank()) {
            onSay("give it a name first", false)
            return
        }
        if (draft.isBlank()) {
            onSay("the script is empty", false)
            return
        }
        val target = File(dir, "$n.js")
        val existed = target.exists()
        runCatching { target.writeText(draft) }
            .onSuccess {
                onSay(if (existed) "overwrote $n.js" else "saved $n.js", true)
                reread()
            }
            .onFailure { onSay(it.message ?: "save failed", false) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
        SmallBtn("back", onBack = onBack)
        Spacer(Modifier.width(9.dp))
        Text("your scripts", color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        SmallBtn("refresh", onBack = ::reread)
    }
    Spacer(Modifier.height(8.dp))
    Text(dir.absolutePath, color = pal.muted, fontSize = 8.5.sp)
    Spacer(Modifier.height(10.dp))
    Row {
        Field(name, "name", Modifier.weight(1f)) { name = it }
        Spacer(Modifier.width(6.dp))
        SmallBtn("paste", onBack = { onPaste { draft = it } })
        Spacer(Modifier.width(6.dp))
        SmallBtn("save", SoundKind.OK) { save() }
    }
    Spacer(Modifier.height(8.dp))
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 150.dp)
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, pal.line, RoundedCornerShape(10.dp))
            .padding(9.dp)
    ) {
        if (draft.isEmpty()) Text("paste a script, or type it here", color = pal.muted, fontSize = 9.5.sp)
        BasicTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            textStyle = TextStyle(color = pal.ink, fontSize = 9.5.sp, lineHeight = 13.sp),
            cursorBrush = SolidColor(pal.gold)
        )
    }
    Spacer(Modifier.height(10.dp))
    Column {
        files.forEach { f ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, pal.line, RoundedCornerShape(10.dp))
                    .then(rememberTap(SoundKind.CLICK) {
                        draft = runCatching { f.readText() }.getOrDefault("")
                        name = f.name.removeSuffix(".js")
                    })
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Ic(Ic.CODE, pal.gold, 14.dp)
                Spacer(Modifier.width(9.dp))
                Text(f.name, color = pal.ink, fontSize = 10.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${f.length() / 1024} kb", color = pal.muted, fontSize = 8.5.sp)
            }
            Spacer(Modifier.height(6.dp))
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(
        "tap a script to load it into the editor. the default one is what patch and spawn load.",
        color = pal.muted, fontSize = 9.sp, lineHeight = 13.sp
    )
    }
}

@Composable
private fun Defaults(current: String, onBack: () -> Unit, onPick: (String) -> Unit) {
    val ctx = LocalContext.current
    val pal = LocalPal.current
    val files = remember {
        presetDir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".js") }?.sortedBy { it.name } ?: emptyList()
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        SmallBtn("back", onBack = onBack)
        Spacer(Modifier.width(9.dp))
        Text("default script", color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
    Spacer(Modifier.height(6.dp))
    Text("the patch and spawn screens load this one without asking.", color = pal.muted, fontSize = 9.sp)
    Spacer(Modifier.height(10.dp))
    if (files.isEmpty()) {
        Text("no scripts yet, add one first", color = pal.muted, fontSize = 10.sp)
        return
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        files.forEach { f ->
            val on = f.name == current
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (on) pal.panel else Color.Transparent)
                    .border(1.dp, if (on) pal.gold else pal.line, RoundedCornerShape(10.dp))
                    .then(rememberTap(SoundKind.CLICK) { onPick(f.name) })
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    f.name,
                    color = if (on) pal.gold else pal.ink,
                    fontSize = 10.sp,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (on) Tick(pal.gold)
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun Logs(logs: List<String>, onBack: () -> Unit, onCopy: () -> Unit, onClear: () -> Unit) {
    val pal = LocalPal.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        SmallBtn("back", onBack = onBack)
        Spacer(Modifier.width(9.dp))
        Text("log", color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        SmallBtn("copy", onBack = onCopy)
        Spacer(Modifier.width(6.dp))
        SmallBtn("clear", onBack = onClear)
    }
    Spacer(Modifier.height(8.dp))
    Text("copy sends the whole log to the clipboard so you can paste it.", color = pal.muted, fontSize = 9.sp)
    Spacer(Modifier.height(10.dp))
    Column(Modifier.verticalScroll(rememberScrollState())) {
        if (logs.isEmpty()) Text("nothing logged yet", color = pal.muted, fontSize = 10.sp)
        logs.forEach { Text(it, color = pal.ink, fontSize = 9.5.sp, lineHeight = 13.sp) }
    }
}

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
    Row(verticalAlignment = Alignment.CenterVertically) {
        SmallBtn("back", onBack = onBack)
        Spacer(Modifier.width(9.dp))
        Text(if (mode == 2) "spawn & hide" else "patch", color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        SmallBtn("copy log", onBack = onCopy)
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
        logs.takeLast(60).forEach { Text(it, color = pal.muted, fontSize = 9.sp, lineHeight = 13.sp) }
    }
}

@Composable
private fun Help() {
    val pal = LocalPal.current
    Text("what each button does", color = pal.ink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(10.dp))
    HelpRow(Ic.SHIELD, "Patch Apk", "Copies the game, patches its manifest, injects the loader, embeds the gadget, signs the result and opens the installer. Nothing stays on the device while you play, so there is nothing to detect. You lose the store copy.")
    HelpRow(Ic.PLAY, "Run A Vanilla Game", "Pushes a script into a game that is already running. Fast, but the anti cheat has already done its first sweep, so this is the weakest option. Needs the link.")
    HelpRow(Ic.CODE, "Add Your Own Scripts", "Paste a script, give it a name, save. Anything ending in .js can be loaded by the patch and spawn screens.")
    HelpRow(Ic.GHOST, "Spawn & Hide", "Launches the game and attaches during the loading screen, before the first anti cheat check, with the signature guard armed and no overlay. Best live option. Needs the link.")
    HelpRow(Ic.CODE, "Default Script", "Picks the one script that patch and spawn load without asking. Tap a name to make it the default.")
    HelpRow(Ic.INFO, "Log", "Everything the build and the link did. Copy sends it to the clipboard so you can paste it for help.")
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
    armDelay: Int,
    connected: Boolean,
    phase: String,
    note: String,
    onDark: (Boolean) -> Unit,
    onSound: (Boolean) -> Unit,
    onStealth: (Int) -> Unit,
    onDelay: (Int) -> Unit,
    onArm: () -> Unit,
    onClose: () -> Unit
) {
    val pal = LocalPal.current
    var code by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var pairNote by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val fire = LocalSound.current

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("SETTINGS", color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.2.sp)
        Spacer(Modifier.weight(1f))
        SmallBtn("close", SoundKind.CLOSE, onClose)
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
                    .then(rememberTap(SoundKind.CLICK) { onStealth(i) })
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

    Spacer(Modifier.height(12.dp))
    Text("load delay", color = pal.ink, fontSize = 10.sp)
    Text(
        if (armDelay == 0) "arms the moment the game starts"
        else "${armDelay / 1000}s after launch, past the first sweep",
        color = pal.muted, fontSize = 8.5.sp
    )
    Spacer(Modifier.height(2.dp))
    Slider(
        value = armDelay.coerceIn(0, 60_000).toFloat(),
        onValueChange = { onDelay((it / 500f).toInt() * 500) },
        onValueChangeFinished = {
            Prefs.setDelay(ctx, armDelay)
            fire(SoundKind.SLIDER)
        },
        valueRange = 0f..60_000f,
        colors = SliderDefaults.colors(
            thumbColor = pal.gold,
            activeTrackColor = pal.gold,
            inactiveTrackColor = pal.line
        )
    )

    Spacer(Modifier.height(12.dp))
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
                .then(rememberTap(SoundKind.OK) {
                    if (code.isBlank()) {
                        pairNote = "enter the code first"
                        fire(SoundKind.BAD)
                    } else {
                        pairNote = "pairing"
                        scope.launch { Wireless.pair(ctx, code, port.toIntOrNull() ?: 0) }
                    }
                })
                .padding(horizontal = 12.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center
        ) {
            Text("pair", color = pal.bg, fontSize = 9.5.sp, fontWeight = FontWeight.Medium)
        }
    }
    Spacer(Modifier.height(7.dp))
    Row {
        SmallBtn(if (connected) "reconnect" else "connect", onBack = {
            scope.launch { Wireless.connect(ctx, port.toIntOrNull() ?: 0) }
        })
        Spacer(Modifier.width(6.dp))
        SmallBtn("arm helper", onBack = onArm)
        Spacer(Modifier.width(6.dp))
        SmallBtn("forget", onBack = { Wireless.forget(ctx) })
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
    val fire = LocalSound.current
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = pal.ink, fontSize = 10.sp)
        Spacer(Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = { fire(SoundKind.TOGGLE); change(it) })
    }
}

@Composable
private fun Field(value: String, hint: String, modifier: Modifier, change: (String) -> Unit) {
    val pal = LocalPal.current
    val fire = LocalSound.current
    val src = remember { MutableInteractionSource() }
    val held by src.collectIsPressedAsState()
    LaunchedEffect(held) { if (held) fire(SoundKind.CLICK) }
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, pal.line, RoundedCornerShape(8.dp))
            .padding(horizontal = 9.dp, vertical = 8.dp)
    ) {
        if (value.isEmpty()) Text(hint, color = pal.muted, fontSize = 9.5.sp)
        BasicTextField(
            value = value,
            onValueChange = change,
            singleLine = true,
            interactionSource = src,
            modifier = Modifier.fillMaxWidth(),
            textStyle = TextStyle(color = pal.ink, fontSize = 9.5.sp),
            cursorBrush = SolidColor(pal.gold)
        )
    }
}

@Composable
private fun SmallBtn(
    text: String,
    kind: SoundKind = SoundKind.CLICK,
    onBack: () -> Unit
) {
    val pal = LocalPal.current
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, pal.line, RoundedCornerShape(8.dp))
            .then(rememberTap(kind) { onBack() })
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
