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

    /**
     * A package manager read can throw on its own, and an unguarded throw inside
     * the launch would cancel the coroutine and leave the picker stuck on the
     * loading line for good. Fall back to an empty list so the screen resolves.
     */
    fun load() {
        scope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching { listApps(ctx) }.getOrElse {
                    Log.d("app scan failed: ${it.message}")
                    emptyList()
                }
            }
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

    val sheetOpen = settings || help

    BackHandler(enabled = sheetOpen) {
        if (help) help = false else settings = false
    }
    BackHandler(enabled = !sheetOpen && scr != Pg.HOME) {
        if (scr == Pg.LIVE) {
            Wireless.close()
            LiveService.stop(ctx)
            Log.clear()
        }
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
