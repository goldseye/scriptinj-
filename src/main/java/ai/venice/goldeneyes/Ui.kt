@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package ai.venice.goldeneyes

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.io.File
import java.security.MessageDigest

private enum class Pg { HOME, PICK, SCRIPTS, DEF, LOG, WORK, LIVE, INJECT, DLLS, ADB, ROOT }

// Sounds.rememberTap is a plain function, not an extension, so this makes it
// chainable. Every control in the app goes through it.
@Composable
fun Modifier.tap(kind: SoundKind = SoundKind.CLICK, onClick: () -> Unit): Modifier =
    then(rememberTap(kind, onClick))

/** Gives a text field a soft click when it takes focus. */
@Composable
fun rememberFieldSound(): MutableInteractionSource {
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    val fire = LocalSound.current
    LaunchedEffect(focused) { if (focused) fire(SoundKind.CLICK) }
    return src
}

@Composable
fun fieldColors(pal: Pal) = OutlinedTextFieldDefaults.colors(
    focusedTextColor = pal.ink,
    unfocusedTextColor = pal.ink,
    focusedLabelColor = pal.muted,
    unfocusedLabelColor = pal.muted,
    focusedBorderColor = pal.gold,
    unfocusedBorderColor = pal.line,
    disabledTextColor = pal.muted,
    disabledBorderColor = pal.line,
    disabledLabelColor = pal.muted,
    cursorColor = pal.gold
)

fun presetDir(ctx: Context): File = File(ctx.filesDir, "presets").apply { mkdirs() }

// Copies a picked .js file into the presets folder. The name is cleaned up and
// made unique so an import never overwrites an existing script.
private fun importScript(ctx: Context, uri: Uri): Pair<String?, String?> {
    var picked = "imported.js"
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0) c.getString(i)?.takeIf { it.isNotBlank() }?.let { picked = it }
            }
        }
    }
    val raw = picked.substringAfterLast('/').substringAfterLast('\\')
    val safe = raw.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_')
    val stem = (if (safe.endsWith(".js", ignoreCase = true)) safe.dropLast(3) else safe)
        .trim('.', '_').ifBlank { "imported" }.take(60)
    var tooBig = false
    val bytes = runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > 1_000_000) {
                    tooBig = true
                    return@use null
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }.getOrNull()
    if (tooBig) return null to "the picked file is larger than 1 MB"
    if (bytes == null) return null to "could not read the picked file"
    if (bytes.isEmpty()) return null to "the picked file is empty"
    val dir = presetDir(ctx)
    var name = "$stem.js"
    var n = 1
    while (File(dir, name).exists()) {
        name = "$stem-$n.js"
        n++
    }
    val saved = runCatching { File(dir, name).writeBytes(bytes) }
    if (saved.isFailure) {
        return null to "could not save the imported script: ${saved.exceptionOrNull()?.message ?: "unknown error"}"
    }
    return name to null
}

private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

private fun pinnedFirstNames(ctx: Context, names: List<String>): List<String> {
    val pins = Prefs.pinnedMods(ctx)
    return names.sortedWith(compareBy<String>({ it !in pins }, { it.lowercase() }))
}

private fun pinnedFirstFiles(files: List<File>, pins: Set<String>): List<File> =
    files.sortedWith(compareBy<File>({ it.name !in pins }, { it.name.lowercase() }))

private fun shareLogText(ctx: Context, text: String): Boolean = runCatching {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Goldeneyes activity log")
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(send, "share activity log")
    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ctx.startActivity(chooser)
}.isSuccess

private fun shippedNames(ctx: Context): List<String> =
    runCatching { ctx.assets.list("presets")?.toList() }.getOrNull() ?: emptyList()

// Copies shipped presets that are missing. A shipped preset that the user did
// not edit is updated when the app ships a newer copy. Edited scripts stay.
fun seedPresets(ctx: Context) {
    val dir = presetDir(ctx)
    val names = shippedNames(ctx)
    if (names.isEmpty()) return
    val sp = ctx.getSharedPreferences("ge_presets", Context.MODE_PRIVATE)
    for (n in names) {
        val asset = runCatching { ctx.assets.open("presets/$n").use { it.readBytes() } }.getOrNull() ?: continue
        val assetHash = sha256(asset)
        val f = File(dir, n)
        val localHash = if (f.exists() && f.length() > 0L) runCatching { sha256(f.readBytes()) }.getOrNull() else null
        val shipped = sp.getString(n, null)
        val tracked = shipped != null && shipped != "user"
        val missing = localHash == null
        val newer = tracked && localHash == shipped && localHash != assetHash
        // A shipped script the user deleted stays deleted until restore presets.
        val deleted = missing && shipped == "user"
        if ((missing && !deleted) || newer) {
            val ok = runCatching { f.writeBytes(asset) }.isSuccess
            if (ok) sp.edit().putString(n, assetHash).apply()
        } else if (shipped == null) {
            sp.edit().putString(n, if (localHash == assetHash) assetHash else "user").apply()
        } else if (tracked && localHash != shipped) {
            sp.edit().putString(n, "user").apply()
        }
    }
    if (!Prefs.seeded(ctx)) Prefs.setSeeded(ctx)
}

// Puts the shipped copies back. It overwrites edits to shipped scripts and
// leaves scripts with other names alone.
fun restorePresets(ctx: Context): Int {
    val dir = presetDir(ctx)
    val names = shippedNames(ctx)
    val sp = ctx.getSharedPreferences("ge_presets", Context.MODE_PRIVATE)
    var count = 0
    for (n in names) {
        val asset = runCatching { ctx.assets.open("presets/$n").use { it.readBytes() } }.getOrNull() ?: continue
        val ok = runCatching { File(dir, n).writeBytes(asset) }.isSuccess
        if (ok) {
            sp.edit().putString(n, sha256(asset)).apply()
            count++
        }
    }
    return count
}

@Composable
fun App(ctx: Context) {
    var dark by remember { mutableStateOf(Prefs.dark(ctx)) }
    var sound by remember { mutableStateOf(Prefs.sound(ctx)) }
    var stealth by remember { mutableStateOf(Prefs.stealth(ctx)) }
    var armDelay by remember { mutableStateOf(Prefs.delay(ctx)) }
    var accent by remember { mutableStateOf(Prefs.accent(ctx)) }
    var textSize by remember { mutableStateOf(Prefs.textSize(ctx)) }
    var installAfter by remember { mutableStateOf(Prefs.installAfterBuild(ctx)) }
    var hideRoot by remember { mutableStateOf(Prefs.hideRoot(ctx)) }
    var scr by remember { mutableStateOf(Pg.HOME) }
    var mode by remember { mutableStateOf(1) }
    var settings by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    var linkOpen by rememberSaveable { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<Target>?>(null) }
    var scanError by remember { mutableStateOf("") }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var presetsRev by remember { mutableStateOf(0) }
    var modsReset by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var resultOk by remember { mutableStateOf(true) }
    var patchJob by remember { mutableStateOf<Job?>(null) }
    var teardown by remember { mutableStateOf<Job?>(null) }
    var note by remember { mutableStateOf("") }
    var armNote by remember { mutableStateOf("") }
    var armBad by remember { mutableStateOf(false) }
    var linkNote by remember { mutableStateOf("") }
    var linkNoteBad by remember { mutableStateOf(false) }
    var linkBusy by remember { mutableStateOf("") }
    var cleanBusy by remember { mutableStateOf("") }
    var lastRun by remember { mutableStateOf(LastRun.load(ctx)) }
    val rootLast by RootTool.lastRun.collectAsState()
    val rootTool by RootTool.state.collectAsState()
    LaunchedEffect(rootLast) {
        if (rootLast != null) lastRun = rootLast
    }
    var tempBusy by remember { mutableStateOf(false) }
    var prog by remember { mutableStateOf<Progress?>(null) }
    var toastOn by remember { mutableStateOf(false) }
    var toastText by remember { mutableStateOf("") }
    var toastGood by remember { mutableStateOf(true) }
    var toastSeq by remember { mutableStateOf(0) }
    var defaultName by remember { mutableStateOf(Prefs.defaultScript(ctx)) }
    var pickScripts by remember { mutableStateOf(listOf(defaultName)) }
    var pickMods by remember { mutableStateOf(listOf<String>()) }
    var pickAuto by remember { mutableStateOf(false) }
    var pickFilter by remember { mutableStateOf("") }
    var pickHint by remember { mutableStateOf("") }
    var injectSeed by remember { mutableStateOf<String?>(null) }
    var pickInstall by remember { mutableStateOf(true) }
    val link by Wireless.state.collectAsState()
    val root by Root.status.collectAsState()
    val temp by TempRoot.state.collectAsState()
    val stockGuardOn by StockGuard.enabledFlow.collectAsState()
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
        scanJob?.cancel()
        scanJob = scope.launch {
            scanError = ""
            var why = ""
            val list = withContext(Dispatchers.IO) {
                runCatching { listApps(ctx) }.getOrElse {
                    why = it.message ?: it.javaClass.simpleName
                    Log.d("app scan failed: $why")
                    emptyList()
                }
            }
            scanError = why
            apps = list
        }
    }

    LaunchedEffect(Unit) { load() }
    // Pick up any live mod session or staged mod from before the app closed.
    LaunchedEffect(Unit) {
        if (GameCleanup.livePackages(ctx).isNotEmpty() || GameCleanup.pendingPackages(ctx).isNotEmpty()) {
            runCatching { GameCleanupService.start(ctx) }
        }
    }
    // Ask the root manager once at start. A granted app answers with no prompt;
    // a headset without root answers at once and patch mode stays in use.
    LaunchedEffect(Unit) { runCatching { RootTool.recover(ctx) } }
    LaunchedEffect(Unit) { runCatching { Root.check(ctx) } }
    LaunchedEffect(Unit) { runCatching { TempRoot.refresh(ctx) } }
    // While root is ready and no root run is active, the stock game guard watches Gilla.
    // Gilla gets the guard before its first root check. Other games are left
    // alone so mods and normal play keep working. The guard waits for a root
    // run to finish, so rooting never closes an open app.
    val rooting = rootTool.st == RootTool.St.WORKING
    LaunchedEffect(root, temp.st, stockGuardOn, rooting) {
        if (!rooting && stockGuardOn && Root.ready()) StockGuard.start(ctx) else StockGuard.stopService(ctx)
    }
    // Root-only buttons stay hidden while no root is found. The button is on
    // by default without root, turns off as soon as root is ready, and comes
    // back on if root goes away. A manual pick stays as it is.
    var lastRoot by remember { mutableStateOf<Root.St?>(null) }
    LaunchedEffect(root) {
        val prev = lastRoot
        lastRoot = root
        if (root == Root.St.READY) {
            if (hideRoot) {
                hideRoot = false
                Prefs.setHideRoot(ctx, false)
            }
        } else if (prev == Root.St.READY && (root == Root.St.ABSENT || root == Root.St.DENIED)) {
            if (!hideRoot) {
                hideRoot = true
                Prefs.setHideRoot(ctx, true)
            }
        }
    }
    LaunchedEffect(sound) {
        if (sound) withContext(Dispatchers.IO) { runCatching { Sounds.warm() } }
    }
    // the list goes stale while the user installs or uninstalls something
    LaunchedEffect(scr) {
        if (scr == Pg.PICK || scr == Pg.INJECT || scr == Pg.LIVE) {
            apps = null
            load()
        }
    }
    // pick up a run that finished on a sub-screen, or a root result saved earlier
    LaunchedEffect(scr) {
        if (scr == Pg.HOME) lastRun = LastRun.load(ctx)
    }
    LaunchedEffect(toastSeq) {
        if (toastSeq == 0) return@LaunchedEffect
        toastOn = true
        // Long messages need more time to read, short ones stay snappy.
        delay((1300L + toastText.length * 28L).coerceIn(1700L, 4800L))
        toastOn = false
    }
    DisposableEffect(Unit) {
        onDispose {
            Sounds.release()
            work.cancel()
        }
    }

    val sheetOpen = settings || help || linkOpen

    fun leaveLive(clearLog: Boolean = true): Job {
        val job = scope.launch {
            val self = coroutineContext[Job]
            // Finish the cleanup even if the screen goes away while it runs.
            withContext(NonCancellable) {
                try {
                    teardown?.join()
                } catch (_: CancellationException) {}
                try {
                    // Stop the injector before closing the link, because shell
                    // commands cannot reach the device after the link is gone.
                    runCatching { Runtime.detach() }
                    runCatching { Wireless.close() }
                    runCatching { LiveService.stop(ctx) }
                    if (clearLog) Log.clear()
                } finally {
                    if (teardown === self) teardown = null
                }
            }
        }
        teardown = job
        return job
    }

    fun openLive() {
        scope.launch {
            teardown?.join()
            val started = runCatching { LiveService.start(ctx) }
            if (started.isFailure) say("could not start the live service", false)
            if (Build.VERSION.SDK_INT >= 33) notifPerm.launch("android.permission.POST_NOTIFICATIONS")
            note = ""
            scr = Pg.LIVE
        }
    }

    // Every path into the picker goes through here, so old picks and notes from
    // another flow never leak into a new build or launch.
    fun openPicker(
        newMode: Int,
        scripts: List<String>,
        mods: List<String>,
        auto: Boolean,
        install: Boolean,
        hint: String = ""
    ) {
        if (patchJob?.isActive == true) {
            say("A run is still going. Wait for it to finish, then start another.", false)
            scr = Pg.WORK
            return
        }
        mode = newMode
        pickScripts = scripts
        pickMods = mods
        pickAuto = auto
        pickInstall = install
        pickFilter = ""
        pickHint = hint
        scr = Pg.PICK
    }

    // Leaving the Work screen only hides it. The build job keeps running and
    // can be opened again from the card on Home.
    fun stopWork() {
        if (scr == Pg.INJECT) injectSeed = null
        if (scr == Pg.PICK) {
            pickFilter = ""
            pickHint = ""
        }
    }

    fun goHome() {
        if (scr == Pg.LIVE) leaveLive()
        stopWork()
        scr = Pg.HOME
    }

    fun showSettingsSheet() {
        help = false
        linkOpen = false
        armNote = ""
        armBad = false
        settings = true
        work.launch { runCatching { TempRoot.refresh(ctx) } }
    }

    fun showHelpSheet() {
        settings = false
        linkOpen = false
        help = true
    }

    fun showLinkSheet() {
        settings = false
        help = false
        linkNote = ""
        linkNoteBad = false
        linkOpen = true
    }

    BackHandler(enabled = sheetOpen) {
        fire(SoundKind.CLOSE)
        when {
            linkOpen -> linkOpen = false
            help -> help = false
            else -> settings = false
        }
    }
    BackHandler(enabled = !sheetOpen && scr != Pg.HOME) {
        fire(SoundKind.CLOSE)
        goHome()
    }

    GeTheme(dark, accent, textSize) {
        CompositionLocalProvider(LocalSound provides ::fire) {
            val pal = LocalPal.current
            Box(Modifier.fillMaxSize().background(pal.bg)) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    TopBar(
                        connected = link.connected,
                        root = root,
                        note = link.note,
                        onRoot = { if (scr == Pg.LIVE) leaveLive(); scr = Pg.ROOT },
                        onHelp = { showHelpSheet() },
                        onSettings = { showSettingsSheet() },
                        onLink = { showLinkSheet() }
                    )
                    Spacer(Modifier.height(14.dp))

                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        AnimatedContent(
                            targetState = scr,
                            transitionSpec = {
                                val dir = if (targetState == Pg.HOME) -1 else 1
                                (fadeIn(tween(220)) + slideInHorizontally(tween(300)) { it / 12 * dir } + scaleIn(tween(260), initialScale = 0.985f)) togetherWith
                                    (fadeOut(tween(130)) + slideOutHorizontally(tween(200)) { -it / 18 * dir })
                            },
                            label = "screen",
                            modifier = Modifier.fillMaxSize()
                        ) { page ->
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .pointerInput(page, scr) {
                                        awaitPointerEventScope {
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                                if (page != scr) event.changes.forEach { it.consume() }
                                            }
                                        }
                                    }
                            ) {
                                when (page) {
                                    Pg.HOME -> Home(
                                        connected = link.connected,
                                        root = root,
                                        hideRoot = hideRoot,
                                        defaultName = defaultName,
                                        lastRun = lastRun,
                                        building = busy && patchJob != null,
                                        buildingTitle = if (mode == 1) "Building your modded game" else "Starting your game with mods",
                                        buildingNote = if (mode == 1) {
                                            prog?.let { p -> p.note.ifBlank { p.stage.label } } ?: note.ifBlank { "Working..." }
                                        } else note.ifBlank { "Starting the game now..." },
                                        buildingFrac = prog?.fraction ?: 0f,
                                        onOpenBuild = { scr = Pg.WORK },
                                        onTile = { which ->
                                            when (which) {
                                                1 -> openPicker(1, listOf(defaultName), emptyList(), true, installAfter)
                                                2 -> openLive()
                                                3 -> scr = Pg.SCRIPTS
                                                4 -> {
                                                    if (root == Root.St.READY || link.connected) {
                                                        openPicker(2, listOf(defaultName), emptyList(), true, install = true)
                                                    } else {
                                                        say("Starting a game with mods needs root or wireless debugging. Opening live mods.", false)
                                                        openLive()
                                                    }
                                                }
                                                5 -> scr = Pg.DEF
                                                6 -> scr = Pg.LOG
                                                8 -> scr = Pg.DLLS
                                                9 -> scr = Pg.ADB
                                                10 -> scr = Pg.ROOT
                                                11 -> {
                                                    val res = openAndroidSettings(ctx)
                                                    if (res.isNotEmpty()) say(res, false)
                                                }
                                                12 -> showHelpSheet()
                                                13 -> {
                                                    val res = openQuestFiles(ctx)
                                                    if (res.isNotEmpty()) say(res, false)
                                                }
                                                else -> {
                                                    // Mod a running game picks the mod built for the game it finds.
                                                    injectSeed = null
                                                    scr = Pg.INJECT
                                                }
                                            }
                                        },
                                        onHelp = { showHelpSheet() }
                                    )

                                    Pg.PICK -> Picker(
                                        apps = apps,
                                        error = scanError,
                                        title = if (mode == 1) (if (pickScripts.isEmpty()) "Which game do you want to mod with DLL mods?" else "Which game do you want to mod?") else "Which game should start with mods?",
                                        scripts = pickScripts,
                                        onScripts = { pickAuto = false; pickScripts = it },
                                        install = pickInstall,
                                        showInstall = mode == 1,
                                        onInstall = { pickInstall = it },
                                        mods = Mods.list(ctx).map { it.name },
                                        pickedMods = pickMods,
                                        onMods = { pickMods = it },
                                        initialQuery = pickFilter,
                                        hint = pickHint,
                                        dllOnly = mode == 1 && pickScripts.isEmpty(),
                                        onSay = ::say,
                                        onBack = { pickFilter = ""; pickHint = ""; scr = Pg.HOME },
                                        onRefresh = { apps = null; load() },
                                        onPick = onPick@{ t ->
                                            if (patchJob?.isActive == true) {
                                                say("A run is still going. Wait for it to finish, then start another.", false)
                                                scr = Pg.WORK
                                                return@onPick
                                            }
                                            // The starting mod may belong to one game only. If the
                                            // user did not pick a mod for this game, use the
                                            // one built for it and never another game's mod.
                                            var runScripts = pickScripts
                                            if (pickAuto) {
                                                val gamePick = gameModFor(ctx, t.pkg, t.label)?.takeIf { File(presetDir(ctx), it).isFile }
                                                val genericSeed = (defaultName == "goldeneyes.js" || defaultName == "menu.js") && File(presetDir(ctx), defaultName).isFile
                                                val auto = when {
                                                    gamePick != null -> listOf(gamePick)
                                                    genericSeed -> listOf(defaultName)
                                                    else -> emptyList()
                                                }
                                                if (auto.isEmpty() && (mode == 2 || pickMods.isEmpty())) {
                                                    pickHint = "No mod is built for ${t.label}. Pick a mod above, then tap the game again."
                                                    say(pickHint, false)
                                                    return@onPick
                                                }
                                                runScripts = auto
                                                pickScripts = auto
                                            }
                                            val scriptsToRun = runScripts
                                            val modsToRun = if (mode == 1) pickMods else emptyList()
                                            note = ""
                                            prog = null
                                            resultOk = true
                                            busy = true
                                            scr = Pg.WORK
                                            patchJob = scope.launch {
                                                val runKind = if (mode == 1) "patch" else "spawn"
                                                val runLabel = t.label
                                                val runExtras = (scriptsToRun + modsToRun)
                                                    .joinToString(" + ")
                                                var cancelled = false
                                                val self = coroutineContext[Job]
                                                busy = true
                                                try {
                                                    val modsForPatch = modsToRun
                                                    if (scriptsToRun.isEmpty() && modsForPatch.isEmpty()) {
                                                        note = if (mode == 1) "Pick at least one mod or DLL mod." else "Pick at least one mod."
                                                        resultOk = false
                                                        Log.d(note)
                                                        return@launch
                                                    }
                                                    val parts = ArrayList<String>()
                                                    for (n in scriptsToRun) {
                                                        val scriptFile = File(presetDir(ctx), n)
                                                        if (!scriptFile.isFile) {
                                                            note = "The mod $n is missing. Pick it again."
                                                            resultOk = false
                                                            Log.d(note)
                                                            return@launch
                                                        }
                                                        val body = runCatching { scriptFile.readText() }.getOrElse {
                                                            note = "Could not read $n: ${it.message}"
                                                            resultOk = false
                                                            Log.d(note)
                                                            return@launch
                                                        }
                                                        if (body.isNotBlank()) parts += "// ---- $n ----\n" + body
                                                    }
                                                    if (parts.isEmpty() && modsForPatch.isEmpty()) {
                                                        note = "The picked mods are empty."
                                                        resultOk = false
                                                        Log.d(note)
                                                        return@launch
                                                    }
                                                    for (m in modsForPatch) {
                                                        if (!File(Mods.dir(ctx), m).isFile) {
                                                            note = "The picked DLL mod $m is missing. Pick it again."
                                                            resultOk = false
                                                            Log.d(note)
                                                            return@launch
                                                        }
                                                    }
                                                    val script = parts.joinToString("\n\n")
                                                    if (mode == 1) {
                                                        try {
                                                            pipeline(ctx, Options(t, script, stealth, armDelay, pickInstall, modsForPatch))
                                                                .collect { p ->
                                                                    prog = p
                                                                    if (p.note.isNotBlank()) note = p.note
                                                                    if (p.stage == Stage.DONE) {
                                                                        resultOk = p.ok == true
                                                                        if (!resultOk) Log.d(p.note)
                                                                    }
                                                                }
                                                        } catch (e: CancellationException) {
                                                            throw e
                                                        } catch (e: Throwable) {
                                                            note = e.message ?: "failed"
                                                            resultOk = false
                                                            prog = null
                                                            Log.d(note)
                                                        }
                                                    } else {
                                                        note = "Starting ${t.label} with the hiding guard..."
                                                        val res = try {
                                                            spawnAndHide(ctx, t, script, stealth, armDelay)
                                                        } catch (e: CancellationException) {
                                                            throw e
                                                        } catch (e: Throwable) {
                                                            "Could not start the game: ${e.message ?: e.javaClass.simpleName}"
                                                        }
                                                        note = res
                                                        resultOk = res.startsWith("attached") || res.startsWith("Mods are on")
                                                        if (!resultOk) Log.d(res)
                                                    }
                                                } catch (e: CancellationException) {
                                                    cancelled = true
                                                    throw e
                                                } finally {
                                                    if (!cancelled && note.isNotBlank()) {
                                                        lastRun = LastRun.save(
                                                            ctx, runKind, runLabel, resultOk,
                                                            note + if (runExtras.isNotBlank()) "\n" + runExtras else ""
                                                        )
                                                    }
                                                    if (patchJob === self) {
                                                        busy = false
                                                        patchJob = null
                                                    }
                                                }
                                            }
                                        }
                                    )

                                    Pg.SCRIPTS -> Scripts(
                                        defaultName = defaultName,
                                        sheetOpen = sheetOpen,
                                        active = scr == Pg.SCRIPTS,
                                        rev = presetsRev,
                                        navReset = modsReset,
                                        onBack = { scr = Pg.HOME },
                                        onPaste = ::paste,
                                        onCopy = ::copy,
                                        onSay = ::say,
                                        onDefault = { name ->
                                            defaultName = name
                                            Prefs.setDefaultScript(ctx, name)
                                            say(modName(name) + " is now the starting mod")
                                        },
                                        onRenamed = { old, name ->
                                            if (defaultName == old) {
                                                defaultName = name
                                                Prefs.setDefaultScript(ctx, name)
                                            }
                                        },
                                        onUse = { name, dest ->
                                            when (dest) {
                                                "patch" -> openPicker(1, listOf(name), emptyList(), false, installAfter)
                                                "spawn" -> {
                                                    if (root == Root.St.READY || link.connected) {
                                                        openPicker(2, listOf(name), emptyList(), false, true)
                                                    } else {
                                                        say("Starting a game with mods needs root or wireless debugging. Opening live mods.", false)
                                                        openLive()
                                                    }
                                                }
                                                else -> {
                                                    injectSeed = name
                                                    scr = Pg.INJECT
                                                }
                                            }
                                        }
                                    )

                                    Pg.DEF -> Defaults(
                                        current = defaultName,
                                        onBack = { scr = Pg.HOME },
                                        onPick = { name ->
                                            defaultName = name
                                            Prefs.setDefaultScript(ctx, name)
                                            say(modName(name) + " is now the starting mod")
                                        }
                                    )

                                    Pg.LOG -> Logs(
                                        logs = logs,
                                        onBack = { scr = Pg.HOME },
                                        onCopy = { text -> copy(text) },
                                        onSay = ::say,
                                        onClear = {
                                            Log.clear()
                                            say("log cleared")
                                        }
                                    )

                                    Pg.WORK -> Work(
                                        mode = mode,
                                        busy = busy,
                                        good = resultOk,
                                        note = note,
                                        prog = prog,
                                        logs = logs,
                                        onBack = { scr = Pg.HOME },
                                        onCopy = { copy(logs.joinToString("\n")) }
                                    )

                                    Pg.LIVE -> Stock(ctx, apps, scanError, hideRoot = hideRoot, onOpenRoot = { leaveLive(); scr = Pg.ROOT }) {
                                        leaveLive()
                                        scr = Pg.HOME
                                    }

                                    Pg.INJECT -> QuickInject(ctx, apps, initialScript = injectSeed, hideRoot = hideRoot, onOpenRoot = { scr = Pg.ROOT }, onBack = {
                                        injectSeed = null
                                        scr = Pg.HOME
                                    })

                                    Pg.DLLS -> Dlls(
                                        picked = pickMods,
                                        onPicked = { pickMods = it },
                                        onSay = ::say,
                                        onPatch = {
                                            val present = Mods.list(ctx).map { it.name }.toSet()
                                            val kept = pickMods.filter { it in present }
                                            if (kept != pickMods) pickMods = kept
                                            if (kept.isEmpty()) {
                                                say("pick at least one dll mod on the DLL mods screen first", false)
                                            } else {
                                                openPicker(1, emptyList(), kept, false, installAfter, hint = "DLL mods only")
                                            }
                                        },
                                        onBack = { scr = Pg.HOME }
                                    )

                                    Pg.ADB -> AdbMenuPage(
                                        onBack = { scr = Pg.HOME },
                                        onSay = ::say,
                                        onPatch = {
                                            openPicker(
                                                1,
                                                listOf("goldeneyes.js"),
                                                emptyList(),
                                                false,
                                                installAfter,
                                                hint = "Gorilla Tag: the game menu loads gtagmenu.js (wrist fly + long arms); goldeneyes.js GT mode works too"
                                            )
                                        }
                                    )

                                    Pg.ROOT -> RootPage(
                                        onBack = { scr = Pg.HOME },
                                        onOpenLink = { showLinkSheet() }
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    BottomNav(
                        active = when {
                            linkOpen -> -1
                            settings -> 4
                            help -> 3
                            scr == Pg.SCRIPTS || scr == Pg.DLLS || scr == Pg.DEF || scr == Pg.LOG -> 1
                            scr == Pg.ROOT -> 2
                            else -> 0
                        },
                        onHome = {
                            settings = false
                            help = false
                            linkOpen = false
                            goHome()
                        },
                        onMods = {
                            settings = false
                            help = false
                            linkOpen = false
                            if (scr == Pg.LIVE) leaveLive()
                            stopWork()
                            modsReset++
                            scr = Pg.SCRIPTS
                        },
                        onRoot = {
                            settings = false
                            help = false
                            linkOpen = false
                            if (scr == Pg.LIVE) leaveLive()
                            stopWork()
                            scr = Pg.ROOT
                        },
                        onHelp = { showHelpSheet() },
                        onSettings = { showSettingsSheet() }
                    )
                }

                AnimatedVisibility(
                    visible = settings,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(150)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Sheet({ settings = false }) {
                        Settings(
                            dark = dark,
                            sound = sound,
                            stealth = stealth,
                            armDelay = armDelay,
                            root = root,
                            hideRoot = hideRoot,
                            temp = temp,
                            tempBusy = tempBusy,
                            note = armNote,
                            noteBad = armBad,
                            busy = cleanBusy,
                            onDark = { dark = it; Prefs.setDark(ctx, it) },
                            onSound = { sound = it; Prefs.setSound(ctx, it) },
                            onStealth = { stealth = it; Prefs.setStealth(ctx, it) },
                            onDelay = { armDelay = it; Prefs.setDelay(ctx, it) },
                            accent = accent,
                            textSize = textSize,
                            installAfter = installAfter,
                            onAccent = { accent = it; Prefs.setAccent(ctx, it) },
                            onTextSize = { textSize = it; Prefs.setTextSize(ctx, it) },
                            onInstallAfter = { installAfter = it; Prefs.setInstallAfterBuild(ctx, it) },
                            onRestorePresets = {
                                work.launch {
                                    val n = withContext(Dispatchers.IO) { restorePresets(ctx) }
                                    if (n > 0) {
                                        presetsRev++
                                        say("Restored $n built-in mods")
                                    } else {
                                        say("Could not restore the built-in mods", false)
                                    }
                                }
                            },
                            onNote = { armNote = it; armBad = true },
                            onOpenLink = { showLinkSheet() },
                            onRemoveAll = { pkg ->
                                if (cleanBusy.isEmpty()) {
                                    cleanBusy = "remove"
                                    armNote = "removing $pkg for all accounts"
                                    armBad = false
                                    work.launch {
                                        try {
                                            armNote = runCatching { Installer.removeEverywhere(ctx, pkg) }
                                                .getOrElse { armBad = true; it.message ?: "could not remove $pkg" }
                                        } finally {
                                            cleanBusy = ""
                                        }
                                    }
                                }
                            },
                            onHideRoot = { hideRoot = it; Prefs.setHideRoot(ctx, it) },
                            onGrantRoot = {
                                work.launch {
                                    armNote = "asking the root manager"
                                    armBad = false
                                    val ok = runCatching { Root.check(ctx) }.getOrDefault(false)
                                    val msg = if (ok) "Root is ready. Adding mods works without wireless debugging."
                                    else when (Root.status.value) {
                                        Root.St.READY -> "App root is off. Open root headset and tap Turn on app root."
                                        Root.St.DENIED -> "Root was denied. Allow Goldeneyes in your root manager, then check again."
                                        else -> "No root yet. Open root headset for guided steps."
                                    }
                                    armNote = msg
                                    armBad = !ok
                                    say(msg, ok)
                                }
                            },
                            onTempStart = {
                                if (!tempBusy) {
                                    tempBusy = true
                                    work.launch {
                                        try {
                                            val msg = runCatching { TempRoot.start(ctx) }
                                                .getOrElse { it.message ?: "app root did not turn on" }
                                            say(if (TempRoot.active()) "App root is on until the headset restarts." else msg, TempRoot.active())
                                        } finally {
                                            tempBusy = false
                                        }
                                    }
                                }
                            },
                            onTempStop = {
                                if (!tempBusy) {
                                    tempBusy = true
                                    work.launch {
                                        try {
                                            val msg = runCatching { TempRoot.stop(ctx) }
                                                .getOrElse { it.message ?: "app root did not turn off" }
                                            say(if (!TempRoot.active()) "App root is off." else msg, !TempRoot.active())
                                        } finally {
                                            tempBusy = false
                                        }
                                    }
                                }
                            },
                            onOpenRoot = {
                                if (scr == Pg.LIVE) leaveLive()
                                armNote = ""
                                armBad = false
                                settings = false
                                scr = Pg.ROOT
                            },
                            onClose = { settings = false }
                        )
                    }
                }

                AnimatedVisibility(
                    visible = help,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(150)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Sheet({ help = false }) { Help { help = false } }
                }

                AnimatedVisibility(
                    visible = linkOpen,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(150)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Sheet({ linkOpen = false }) {
                        LinkSheet(
                            connected = link.connected,
                            phase = link.phase,
                            stateNote = link.note,
                            root = root,
                            note = linkNote,
                            noteBad = linkNoteBad,
                            busy = linkBusy,
                            onPair = { code, pPort, dPort ->
                                if (linkBusy.isEmpty()) {
                                    linkBusy = "pair"
                                    linkNote = ""
                                    linkNoteBad = false
                                    work.launch {
                                        try {
                                            runCatching { Wireless.close() }
                                            val r = runCatching { Wireless.pair(ctx, code, pPort, dPort) }
                                            val err = r.exceptionOrNull()?.message
                                            if (err != null) {
                                                linkNote = err
                                                linkNoteBad = true
                                            } else {
                                                val st = Wireless.state.value
                                                linkNote = when {
                                                    st.connected -> "Paired and connected. You can close this page."
                                                    st.note.isNotBlank() -> st.note
                                                    else -> "Pairing finished. If it did not connect, tap Connect saved link."
                                                }
                                                linkNoteBad = !st.connected
                                            }
                                        } finally {
                                            linkBusy = ""
                                        }
                                    }
                                }
                            },
                            onConnect = { dPort ->
                                if (linkBusy.isEmpty()) {
                                    linkBusy = "connect"
                                    linkNote = ""
                                    linkNoteBad = false
                                    work.launch {
                                        try {
                                            val r = runCatching { Wireless.connect(ctx, dPort) }
                                            val err = r.exceptionOrNull()?.message
                                            val st = Wireless.state.value
                                            if (err != null) {
                                                linkNote = err
                                                linkNoteBad = true
                                            } else {
                                                linkNote = if (st.connected) "Connected. You can close this page."
                                                else st.note.ifBlank { "Could not connect. Check that Wireless debugging is on." }
                                                linkNoteBad = !st.connected
                                            }
                                        } finally {
                                            linkBusy = ""
                                        }
                                    }
                                }
                            },
                            onDisconnect = {
                                if (linkBusy.isEmpty()) {
                                    val wasLive = scr == Pg.LIVE
                                    if (wasLive) scr = Pg.HOME
                                    leaveLive(clearLog = wasLive)
                                    linkNote = "Wireless debugging disconnected."
                                    linkNoteBad = false
                                    say("wireless debugging disconnected")
                                }
                            },
                            onForget = {
                                if (linkBusy.isEmpty()) {
                                    val pending = if (scr == Pg.LIVE) {
                                        scr = Pg.HOME
                                        leaveLive()
                                    } else teardown
                                    work.launch {
                                        runCatching { pending?.join() }
                                        runCatching { Wireless.forget(ctx) }
                                        linkNote = "Link forgotten. Pair again when you are ready."
                                        linkNoteBad = false
                                    }
                                }
                            },
                            onNote = { msg -> linkNote = msg; linkNoteBad = msg.isNotBlank() },
                            onClose = { linkOpen = false }
                        )
                    }
                }

                AnimatedVisibility(
                    visible = toastOn,
                    enter = slideInVertically(tween(260)) { it } + fadeIn(tween(160)) + scaleIn(tween(260), initialScale = 0.92f),
                    exit = slideOutVertically(tween(180)) { it / 2 } + fadeOut(tween(160)) + scaleOut(tween(180), targetScale = 0.96f),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(18.dp)
                ) {
                    val p2 = LocalPal.current
                    Box(
                        Modifier
                            .widthIn(max = 460.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (toastGood) p2.panel else p2.bad)
                            .border(1.dp, if (toastGood) p2.line else p2.bad, RoundedCornerShape(14.dp))
                            .padding(horizontal = 16.dp, vertical = 11.dp)
                    ) {
                        AnimatedContent(
                            targetState = toastText,
                            transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(100)) },
                            label = "toasttext"
                        ) { t ->
                            Text(
                                t,
                                color = if (toastGood) p2.ink else Color.White,
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ bits

@Composable
fun PulseDot(on: Boolean, onColor: Color, offColor: Color, size: Dp = 7.dp) {
    if (!on) {
        Box(Modifier.size(size).clip(CircleShape).background(offColor))
    } else {
        val pulse = rememberInfiniteTransition(label = "dot")
        val glow = pulse.animateFloat(
            initialValue = 0.5f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "glow"
        )
        Box(
            Modifier
                .size(size)
                .graphicsLayer {
                    val g = glow.value
                    alpha = 0.5f + 0.5f * g
                    scaleX = 0.9f + 0.2f * g
                    scaleY = 0.9f + 0.2f * g
                }
                .clip(CircleShape)
                .background(onColor)
        )
    }
}

@Composable
private fun Dot(on: Boolean, good: Color, off: Color) {
    PulseDot(on, good, off)
}

@Composable
internal fun SearchField(value: String, hint: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val pal = LocalPal.current
    Row(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(pal.panel)
            .border(1.dp, pal.line, RoundedCornerShape(10.dp))
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            modifier = Modifier.weight(1f),
            textStyle = TextStyle(color = pal.ink, fontSize = 12.sp),
            cursorBrush = SolidColor(pal.gold),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) Text(hint, color = pal.muted, fontSize = 12.sp)
                    inner()
                }
            }
        )
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(6.dp))
            Text(
                "clear",
                color = pal.muted,
                fontSize = 10.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .tap(SoundKind.TOGGLE) { onChange("") }
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun TapIcon(kind: Ic, tint: Color, onClick: () -> Unit) {
    val pal = LocalPal.current
    Box(
        Modifier
            .size(38.dp)
            .tap(SoundKind.CLICK, onClick)
            .clip(RoundedCornerShape(11.dp))
            .background(pal.panel)
            .border(1.dp, pal.line, RoundedCornerShape(11.dp))
            .semantics { contentDescription = kind.name.lowercase() },
        contentAlignment = Alignment.Center
    ) { Ic(kind, tint, 17.dp) }
}

@Composable
fun Pill(
    text: String,
    on: Boolean,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    sound: SoundKind = SoundKind.TOGGLE,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val pal = LocalPal.current
    val hot = if (danger) pal.bad else pal.gold
    val bg by animateColorAsState(if (on) hot else pal.panel, tween(180), label = "pillbg")
    val edge by animateColorAsState(if (on) hot else if (danger) pal.bad else pal.line, tween(180), label = "pillline")
    val ink by animateColorAsState(
        when {
            danger && on -> Color.White
            danger -> pal.bad
            on -> pal.bg
            else -> pal.ink
        },
        tween(180),
        label = "pillink"
    )
    Box(
        modifier
            .tap(sound, onClick)
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .border(1.dp, edge, RoundedCornerShape(9.dp))
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(
            text,
            color = ink,
            fontSize = 11.sp,
            fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun Head(title: String, onBack: () -> Unit, onAction: (@Composable RowScope.() -> Unit)? = null) {
    val pal = LocalPal.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .tap(SoundKind.CLOSE, onBack)
                .clip(RoundedCornerShape(9.dp))
                .background(pal.panel)
                .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) { Text("‹ back", color = pal.muted, fontSize = 11.sp) }
        Spacer(Modifier.width(10.dp))
        Text(
            title,
            color = pal.ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        onAction?.invoke(this)
    }
}

@Composable
fun Empty(text: String, pulse: Boolean = false) {
    val pal = LocalPal.current
    val fade = if (pulse) {
        val t = rememberInfiniteTransition(label = "empty")
        t.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "emptyalpha"
        )
    } else null
    Box(
        Modifier.fillMaxWidth().padding(vertical = 30.dp).graphicsLayer { alpha = fade?.value ?: 1f },
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = pal.muted, fontSize = 12.sp)
    }
}

@Composable
internal fun Note(text: String, bad: Boolean = false) {
    val pal = LocalPal.current
    val edge by animateColorAsState(if (bad) pal.bad else pal.line, tween(200), label = "noteedge")
    val ink by animateColorAsState(if (bad) pal.bad else pal.ink, tween(200), label = "noteink")
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(pal.panel)
            .border(1.dp, edge, RoundedCornerShape(11.dp))
            .padding(11.dp)
    ) {
        Text(text, color = ink, fontSize = 12.sp)
    }
}

/** Shows the superuser state on the live screens. */
@Composable
fun RootBanner(root: Root.St, onGrant: () -> Unit, onOpenRoot: (() -> Unit)? = null, rootOffByUser: Boolean = false) {
    val pal = LocalPal.current
    val ready = root == Root.St.READY
    val denied = root == Root.St.DENIED
    val off = ready && rootOffByUser
    val title = when (root) {
        Root.St.READY -> "Root is on until restart"
        Root.St.DENIED -> "Root was denied"
        Root.St.ABSENT -> "No root yet"
        Root.St.UNKNOWN -> "Checking root"
    }
    val sub = when {
        off -> "App root is off. Open the root page and tap Turn on app root to add mods and use root tools."
        root == Root.St.READY -> "Adding mods to games and root tools work now"
        root == Root.St.DENIED -> "Allow Goldeneyes in your root app, then tap check root"
        root == Root.St.ABSENT -> "Adding mods to a running game needs root. Mod a game works without root, or get temporary root"
        else -> "Checking root access"
    }
    val edge by animateColorAsState(
        when {
            off -> pal.gold
            ready -> pal.good
            denied -> pal.bad
            else -> pal.line
        },
        tween(220),
        label = "rootedge"
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(pal.panel)
            .border(1.dp, edge, RoundedCornerShape(14.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulseDot(ready && !off, pal.good, if (denied) pal.bad else pal.muted)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = if (off) pal.gold else if (ready) pal.good else if (denied) pal.bad else pal.ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(2.dp))
                Text(sub, color = pal.muted, fontSize = 11.sp, lineHeight = 15.sp)
            }
        }
        if (root == Root.St.DENIED || root == Root.St.ABSENT || off) {
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!off) Pill("check root", false, onClick = onGrant)
                if (onOpenRoot != null) {
                    Pill(
                        if (root == Root.St.ABSENT) "get temporary root" else "open root headset",
                        off || root == Root.St.ABSENT,
                        onClick = onOpenRoot
                    )
                } else if (off) {
                    Pill("check root", false, onClick = onGrant)
                }
            }
        }
    }
}

// ------------------------------------------------------------------ chrome

@Composable
private fun TopBar(connected: Boolean, root: Root.St, note: String, onRoot: () -> Unit, onSettings: () -> Unit, onLink: () -> Unit, onHelp: () -> Unit) {
    val pal = LocalPal.current
    val rootInfo by RootTool.state.collectAsState()
    val rooting = rootInfo.st == RootTool.St.WORKING
    val on = root == Root.St.READY || connected || rooting
    val statusInk by animateColorAsState(if (rooting) pal.gold else if (on) pal.good else pal.muted, tween(240), label = "linkink")
    val statusText = when {
        rooting -> {
            val s = rootInfo.elapsed
            "rooting headset  ·  ${s / 60}m ${s % 60}s  ·  tap to open"
        }
        root == Root.St.READY -> "root ready"
        connected -> "linked"
        root == Root.St.DENIED -> "root denied - open live to retry"
        root == Root.St.ABSENT -> "no root - modded copies only"
        else -> note.ifBlank { "checking root" }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(pal.gold.copy(alpha = 0.12f))
                .border(1.dp, pal.gold.copy(alpha = 0.35f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center
        ) { Ic(Ic.GHOST, pal.gold, 19.dp) }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "GOLDENEYE",
                color = pal.ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.8.sp
            )
            Spacer(Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = if (rooting) Modifier.tap(SoundKind.OPEN, onRoot) else Modifier
            ) {
                Dot(on, if (rooting) pal.gold else pal.good, pal.muted)
                Spacer(Modifier.width(6.dp))
                Text(
                    statusText,
                    color = statusInk,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        TapIcon(Ic.INFO, pal.muted, onHelp)
        Spacer(Modifier.width(7.dp))
        TapIcon(Ic.LINK, if (connected) pal.gold else pal.muted, onLink)
        Spacer(Modifier.width(7.dp))
        TapIcon(Ic.GEAR, pal.muted, onSettings)
    }
}

@Composable
private fun AnimatedVisibilityScope.Sheet(onClose: () -> Unit, content: @Composable () -> Unit) {
    val pal = LocalPal.current
    val fire = LocalSound.current
    val scrim = remember { MutableInteractionSource() }
    val inner = remember { MutableInteractionSource() }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(interactionSource = scrim, indication = null) {
                fire(SoundKind.CLOSE)
                onClose()
            }
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.93f)
                .align(Alignment.BottomCenter)
                .animateEnterExit(
                    enter = slideInVertically(tween(280)) { it },
                    exit = slideOutVertically(tween(220)) { it },
                    label = "sheet"
                )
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
private fun BottomNav(active: Int, onHome: () -> Unit, onMods: () -> Unit, onRoot: () -> Unit, onHelp: () -> Unit, onSettings: () -> Unit) {
    val pal = LocalPal.current
    val items = listOf(
        Triple("Home", Ic.GHOST, onHome),
        Triple("Mods", Ic.CODE, onMods),
        Triple("Root", Ic.SHIELD, onRoot),
        Triple("Help", Ic.INFO, onHelp),
        Triple("Settings", Ic.GEAR, onSettings)
    )
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(pal.panel)
            .border(1.dp, pal.line, RoundedCornerShape(16.dp))
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEachIndexed { i, (label, icon, action) ->
            val on = active == i
            Column(
                Modifier
                    .weight(1f)
                    .tap(SoundKind.OPEN) { action() }
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (on) pal.gold.copy(alpha = 0.16f) else Color.Transparent)
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Ic(icon, if (on) pal.gold else pal.muted, 17.dp)
                Spacer(Modifier.height(2.dp))
                Text(
                    label,
                    color = if (on) pal.gold else pal.muted,
                    fontSize = 10.sp,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
}

@Composable
private fun Home(
    connected: Boolean,
    root: Root.St,
    hideRoot: Boolean,
    defaultName: String,
    lastRun: LastRun.Item?,
    onTile: (Int) -> Unit,
    onHelp: () -> Unit,
    building: Boolean = false,
    buildingTitle: String = "",
    buildingNote: String = "",
    buildingFrac: Float = 0f,
    onOpenBuild: () -> Unit = {}
) {
    val pal = LocalPal.current
    var appear by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appear = true }
    val liveReady = root == Root.St.READY || connected
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text("What do you want to do?", color = pal.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "Tap one big card below. Each card says in plain words what it does. You do not need to know code.",
            color = pal.muted,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        if (building) {
            Spacer(Modifier.height(12.dp))
            val frac = buildingFrac.coerceIn(0f, 1f)
            Column(
                Modifier
                    .fillMaxWidth()
                    .tap(SoundKind.OPEN, onOpenBuild)
                    .clip(RoundedCornerShape(12.dp))
                    .background(pal.panel)
                    .border(1.dp, pal.gold, RoundedCornerShape(12.dp))
                    .padding(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(buildingTitle, color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (frac > 0f) Text("${(frac * 100).toInt()}%", color = pal.gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(3.dp))
                Text(buildingNote, color = pal.muted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                if (frac > 0f) {
                    LinearProgressIndicator(
                        progress = { frac },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                        color = pal.gold,
                        trackColor = pal.line
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                        color = pal.gold,
                        trackColor = pal.line
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text("Tap to open it again. It keeps running if you leave this screen.", color = pal.muted, fontSize = 10.sp)
            }
        }
        if (lastRun != null) {
            Spacer(Modifier.height(12.dp))
            val ok = lastRun.ok
            Row(
                Modifier
                    .fillMaxWidth()
                    .tap(SoundKind.OPEN) { onTile(6) }
                    .clip(RoundedCornerShape(12.dp))
                    .background(pal.panel)
                    .border(1.dp, if (ok) pal.line else pal.bad, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (ok) pal.good else pal.bad))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Last time  ·  " + LastRun.label(lastRun.kind),
                            color = pal.muted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp
                        )
                        Spacer(Modifier.weight(1f))
                        Text(LastRun.ago(System.currentTimeMillis(), lastRun.at), color = pal.muted, fontSize = 10.sp)
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        lastRun.title.ifBlank { LastRun.label(lastRun.kind) } + if (ok) "" else "  ·  did not work",
                        color = if (ok) pal.ink else pal.bad,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (lastRun.msg.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(lastRun.msg, color = pal.muted, fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(">", color = pal.gold, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(16.dp))
        SectionLabel("most used")
        Spacer(Modifier.height(8.dp))
        Tile(
            1, Ic.SHIELD, "Mod a game",
            "Make a modded copy of a game with your mods inside. Works without root. Pick the game and mod, then tap install.",
            true, appear, 0, onTile
        )
        Spacer(Modifier.height(9.dp))
        Tile(
            7, Ic.TARGET, "Add mods to a running game",
            "Start the game first. Goldeneyes finds it, picks the mod made for that game, adds it, and stops it when you quit. Needs root.",
            true, appear, 40, onTile
        )
        Spacer(Modifier.height(9.dp))
        Tile(
            2, Ic.LINK, "Send mods to a game while you play",
            "Open a game from here, then tap a mod to send it while the game runs. Needs root, or wireless debugging for a modded copy.",
            true, appear, 80, onTile
        )
        Spacer(Modifier.height(9.dp))
        Tile(
            10, Ic.GEAR, "Turn on root",
            if (root == Root.St.READY) "Root is on until you restart the headset. Tap to see your headset and root tools."
            else "Root lets you add mods to a running game. Guided steps: connect, check, start.",
            true, appear, 110, onTile
        )
        Spacer(Modifier.height(16.dp))
        SectionLabel("headset and help")
        Spacer(Modifier.height(8.dp))
        Tile(
            11, Ic.GEAR, "Open Android settings",
            "Open the real Android Settings app on your headset, not the Quest Settings panel. Use it for Developer options and Wireless debugging.",
            true, appear, 140, onTile
        )
        Spacer(Modifier.height(9.dp))
        Tile(
            13, Ic.BOX, "Open files",
            "Open the Quest Files app at Downloads. Use it to find saved copies and mod files.",
            true, appear, 150, onTile
        )
        Spacer(Modifier.height(9.dp))
        Tile(
            12, Ic.INFO, "How this app works",
            "A short guide in plain words. Read this first if you are new.",
            true, appear, 160, onTile
        )
        Spacer(Modifier.height(9.dp))
        Tile(
            8, Ic.BOX, "DLL mods",
            "Load extra mod files when a modded copy of a game starts. Import DLL mods, pick them, then pick a game.",
            true, appear, 180, onTile
        )

        Spacer(Modifier.height(16.dp))
        Pill(if (more) "Hide more tools" else "More tools", more) { more = !more }
        if (more) {
            Spacer(Modifier.height(8.dp))
            Tile(3, Ic.CODE, "My mods", "See your mod files, add new ones, or change one. You can read and edit the code here too.", true, appear, 0, onTile)
            Spacer(Modifier.height(9.dp))
            Tile(5, Ic.GHOST, "Choose the starting mod", "The mod picked for you when you add mods to a game.", true, appear, 0, onTile)
            Spacer(Modifier.height(9.dp))
            if (!hideRoot) {
                Tile(4, Ic.PLAY, "Start a game with mods", "Open a game with your starting mod and root hiding loaded before it starts. Needs root or wireless debugging.", liveReady, appear, 0, onTile)
                Spacer(Modifier.height(9.dp))
            }
            Tile(9, Ic.TARGET, "Goldeneyes game menu", "A mod menu for supported games with buttons and keys for flight, long arms, teleport and more.", true, appear, 0, onTile)
            Spacer(Modifier.height(9.dp))
            Tile(6, Ic.INFO, "Activity log", "See what happened the last time you tapped something.", true, appear, 0, onTile)
        }

        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Starting mod", color = pal.muted, fontSize = 11.sp)
            Spacer(Modifier.width(6.dp))
            Text(modName(defaultName), color = pal.gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Box(
                Modifier
                    .tap(SoundKind.OPEN, onHelp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(pal.panel)
                    .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) { Text("How it works", color = pal.muted, fontSize = 11.sp) }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun SectionLabel(text: String) {
    val pal = LocalPal.current
    Text(
        text.uppercase(),
        color = pal.muted,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.4.sp
    )
}

@Composable
private fun Tile(index: Int, icon: Ic, title: String, sub: String, enabled: Boolean, appear: Boolean, delayMs: Int, onTile: (Int) -> Unit) {
    val pal = LocalPal.current
    val a = animateFloatAsState(if (appear) 1f else 0f, tween(340, delayMillis = delayMs), label = "tile")
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer {
                val v = a.value
                alpha = v
                translationY = (1f - v) * 18f
            }
            .tap(SoundKind.CLICK) { onTile(index) }
            .clip(RoundedCornerShape(14.dp))
            .background(pal.panel)
            .border(1.dp, pal.line, RoundedCornerShape(14.dp))
            .padding(13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(if (enabled) pal.gold.copy(alpha = 0.13f) else pal.bg),
            contentAlignment = Alignment.Center
        ) { Ic(icon, if (enabled) pal.gold else pal.muted, 18.dp) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = pal.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(2.dp))
            Text(sub, color = pal.muted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        if (enabled) {
            Text(">", color = pal.gold, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        } else {
            Text("needs root", color = pal.muted, fontSize = 10.sp)
        }
    }
}

// ------------------------------------------------------------------ picker

@Composable
private fun Picker(
    apps: List<Target>?,
    error: String = "",
    title: String,
    scripts: List<String>,
    onScripts: (List<String>) -> Unit,
    install: Boolean,
    showInstall: Boolean,
    onInstall: (Boolean) -> Unit,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onPick: (Target) -> Unit,
    mods: List<String> = emptyList(),
    pickedMods: List<String> = emptyList(),
    onMods: (List<String>) -> Unit = {},
    initialQuery: String = "",
    hint: String = "",
    dllOnly: Boolean = false,
    onSay: (String, Boolean) -> Unit = { _, _ -> }
) {
    val pal = LocalPal.current
    val ctx = LocalContext.current
    val icons = remember { mutableStateMapOf<String, ImageBitmap?>() }
    val patched = remember { mutableStateMapOf<String, Boolean>() }
    var query by remember(initialQuery) { mutableStateOf(initialQuery) }
    var pinnedGames by remember { mutableStateOf(Prefs.pinnedGames(ctx)) }
    var onlyPinned by remember { mutableStateOf(false) }
    var onlyPatched by remember { mutableStateOf(false) }
    var savedList by remember { mutableStateOf(Prefs.savedModList(ctx)) }

    LaunchedEffect(apps) {
        val list = apps ?: return@LaunchedEffect
        val current = icons.toMap()
        val loaded = withContext(Dispatchers.IO) {
            list.associate { t -> t.pkg to (current[t.pkg] ?: Thumbs.of(ctx, t.pkg)) }
        }
        val marks = withContext(Dispatchers.IO) {
            list.associate { t -> t.pkg to patchedInstalled(ctx, t.pkg) }
        }
        icons.putAll(loaded)
        patched.clear()
        patched.putAll(marks)
    }

    val trimmed = query.trim()
    val shown = apps?.filter { t ->
        val textOk = trimmed.isEmpty() || t.label.contains(trimmed, ignoreCase = true) || t.pkg.contains(trimmed, ignoreCase = true)
        textOk && (!onlyPinned || t.pkg in pinnedGames) && (!onlyPatched || patched[t.pkg] == true)
    }?.sortedWith(compareBy<Target>({ it.pkg !in pinnedGames }, { it.label.lowercase() }))
    val shownPatched = shown?.count { patched[it.pkg] == true } ?: 0
    val shownPinned = shown?.count { it.pkg in pinnedGames } ?: 0

    Column(Modifier.fillMaxSize()) {
        Head(title, onBack) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(pal.panel)
                    .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .tap(SoundKind.SLIDER, onRefresh)
            ) { Text("Refresh", color = pal.muted, fontSize = 11.sp) }
        }
        Spacer(Modifier.height(10.dp))
        if (hint.isNotBlank()) {
            Text("$hint - pick the game below", color = pal.gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
        }
        if (dllOnly && mods.isEmpty()) {
            Text("No DLL mod files yet. Add one on the DLL mods screen, then pick it there.", color = pal.muted, fontSize = 11.sp)
            Spacer(Modifier.height(4.dp))
        }
        if (!dllOnly) {
        val names = presetDir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".js") }
            ?.map { it.name }?.let { list -> pinnedFirstNames(ctx, list) } ?: emptyList()
        // A name can stay picked after its file is gone. Show it as its own
        // chip so a tap can drop it, otherwise the pick cannot be fixed here.
        val missing = scripts.filter { it !in names }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Mods", color = pal.muted, fontSize = 11.sp)
            Spacer(Modifier.width(8.dp))
            if (missing.isNotEmpty()) {
                                Text("Tap a missing mod to remove it",
                    color = pal.bad,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            } else {
                Spacer(Modifier.weight(1f))
                Text("Tap in the order they should run", color = pal.muted, fontSize = 10.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        if (names.isEmpty() && missing.isEmpty()) {
            Text("No mods yet. Add one on the Mods page.", color = pal.muted, fontSize = 11.sp)
        } else {
            FlowRow(
                Modifier.fillMaxWidth().heightIn(max = 140.dp).verticalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                names.forEach { n ->
                    val idx = scripts.indexOf(n)
                    Pill(if (idx >= 0) "${idx + 1}. ${modName(n)}" else modName(n), idx >= 0) {
                        onScripts(if (idx >= 0) scripts - n else scripts + n)
                    }
                }
                missing.forEach { n ->
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(pal.bad.copy(alpha = 0.14f))
                            .border(1.dp, pal.bad, RoundedCornerShape(9.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                            .tap(SoundKind.TOGGLE) { onScripts(scripts - n) }
                    ) {
                        Text(
                            "${modName(n)} is missing. Tap to remove",
                            color = pal.bad,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            if (names.isNotEmpty()) {
                Spacer(Modifier.height(7.dp))
                val validSaved = savedList.filter { it in names }
                WrapRow {
                    Pill("Save mod list", false) {
                        val keep = scripts.filter { it in names }
                        if (keep.isEmpty()) {
                            onSay("Pick at least one mod first", false)
                        } else {
                            Prefs.setSavedModList(ctx, keep)
                            savedList = keep
                            onSay(if (keep.size == 1) "Saved 1 mod for later" else "Saved ${keep.size} mods for later", true)
                        }
                    }
                    if (validSaved.isNotEmpty()) {
                        Pill("Use saved list (${validSaved.size})", false) {
                            onScripts(validSaved)
                            val skipped = savedList.size - validSaved.size
                            onSay(if (skipped > 0) "Loaded ${validSaved.size} saved mods; skipped $skipped missing" else "Loaded the saved mod list", skipped == 0)
                        }
                    }
                    if (savedList.isNotEmpty()) {
                        Pill("Clear saved list", false) {
                            Prefs.clearSavedModList(ctx)
                            savedList = emptyList()
                            onSay("Saved mod list cleared", true)
                        }
                    }
                }
            }
        }
        }
        if (showInstall) {
            Spacer(Modifier.height(8.dp))
            Pill(if (install) "Install the modded copy" else "Save the copy only", install) { onInstall(!install) }
        }
        if (showInstall && (mods.isNotEmpty() || pickedMods.isNotEmpty())) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("DLL mods", color = pal.muted, fontSize = 11.sp)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (pickedMods.isEmpty()) "Optional. Tap to load them when the game starts" else "Tap in the order they should load",
                    color = pal.muted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(6.dp))
            val missingMods = pickedMods.filter { it !in mods }
            FlowRow(
                Modifier.fillMaxWidth().heightIn(max = 110.dp).verticalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                mods.forEach { n ->
                    val idx = pickedMods.indexOf(n)
                    val on = idx >= 0
                    Pill(if (on) "${idx + 1}. $n" else n, on) {
                        onMods(if (on) pickedMods - n else pickedMods + n)
                    }
                }
                missingMods.forEach { n ->
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(pal.bad.copy(alpha = 0.14f))
                            .border(1.dp, pal.bad, RoundedCornerShape(9.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                            .tap(SoundKind.TOGGLE) { onMods(pickedMods - n) }
                    ) {
                        Text(
                            "$n is missing. Tap to remove",
                            color = pal.bad,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (apps != null && apps.isNotEmpty()) {
            SearchField(query, "Search games", { query = it }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(7.dp))
            WrapRow {
                Pill("Pinned only", onlyPinned) { onlyPinned = !onlyPinned }
                Pill("Modded copies only", onlyPatched) { onlyPatched = !onlyPatched }
                if (onlyPinned || onlyPatched) {
                    Pill("Clear filters", false) { onlyPinned = false; onlyPatched = false }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "${shown?.size ?: 0} of ${apps.size} games" +
                    (if (shownPatched > 0) ", $shownPatched with a modded copy" else "") +
                    (if (shownPinned > 0) ", $shownPinned pinned" else "") +
                    (if (onlyPinned || onlyPatched) ", filters on" else ""),
                color = pal.muted,
                fontSize = 10.sp
            )
        }
        Spacer(Modifier.height(10.dp))
        when {
            apps == null -> Empty("Looking for games...", pulse = true)
            apps.isEmpty() -> Empty(
                if (error.isNotBlank()) "Could not scan games: $error" else "No supported game found on this headset"
            )
            shown == null || shown.isEmpty() -> Empty(
                when {
                    (onlyPinned || onlyPatched) && trimmed.isNotEmpty() -> "No game matches these filters and search. Tap Clear filters or change the search."
                    onlyPinned || onlyPatched -> "No game matches these filters. Tap Clear filters to see all games."
                    trimmed.isNotEmpty() -> "No game matches \"$trimmed\""
                    else -> "No supported game found on this headset"
                }
            )
            else -> Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                shown.forEach { t ->
                    val isPinned = t.pkg in pinnedGames
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, if (isPinned) pal.gold else pal.line, RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            Modifier.weight(1f).tap(SoundKind.CLICK) { onPick(t) },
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
                            if (patched[t.pkg] == true) {
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(pal.gold.copy(alpha = 0.16f))
                                        .padding(horizontal = 6.dp, vertical = 3.dp)
                                ) {
                                    Text("modded copy", color = pal.gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier
                                .tap(SoundKind.TOGGLE) {
                                    Prefs.togglePinnedGame(ctx, t.pkg)
                                    pinnedGames = Prefs.pinnedGames(ctx)
                                }
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isPinned) pal.gold.copy(alpha = 0.16f) else pal.panel)
                                .border(1.dp, if (isPinned) pal.gold else pal.line, RoundedCornerShape(8.dp))
                                .padding(horizontal = 9.dp, vertical = 6.dp)
                        ) {
                            Text(
                                if (isPinned) "Pinned" else "Pin",
                                color = if (isPinned) pal.gold else pal.muted,
                                fontSize = 10.sp,
                                fontWeight = if (isPinned) FontWeight.Bold else FontWeight.Normal
                            )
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
private fun Scripts(
    defaultName: String,
    sheetOpen: Boolean,
    active: Boolean,
    rev: Int,
    navReset: Int = 0,
    onBack: () -> Unit,
    onPaste: ((String) -> Unit) -> Unit,
    onCopy: (String) -> Unit,
    onSay: (String, Boolean) -> Unit,
    onDefault: (String) -> Unit,
    onRenamed: (String, String) -> Unit,
    onUse: (String, String) -> Unit
) {
    val pal = LocalPal.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val fire = LocalSound.current
    val renameSrc = rememberFieldSound()
    var files by remember { mutableStateOf(listOf<File>()) }
    var pinned by remember { mutableStateOf(emptySet<String>()) }
    var opened by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    var deleteArmed by remember { mutableStateOf(false) }
    LaunchedEffect(deleteArmed) {
        if (deleteArmed) {
            delay(3000)
            deleteArmed = false
        }
    }
    fun refresh() {
        pinned = Prefs.pinnedMods(ctx)
        files = presetDir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".js") }
            ?.let { pinnedFirstFiles(it, pinned) } ?: emptyList()
    }
    LaunchedEffect(sheetOpen) { if (!sheetOpen) refresh() }
    LaunchedEffect(rev) {
        refresh()
        val name = opened
        if (name != null && text == saved) {
            val loaded = runCatching { File(presetDir(ctx), name).readText() }.getOrNull()
            if (loaded != null) {
                text = loaded
                saved = loaded
            }
        }
    }

    fun writeCurrent(): Boolean {
        val name = opened ?: return false
        val err = runCatching { File(presetDir(ctx), name).writeText(text) }.exceptionOrNull()
        if (err != null) {
            onSay("could not save $name: ${err.message}", false)
            return false
        }
        saved = text
        deleteArmed = false
        return true
    }

    fun cleanName(raw: String): String {
        val base = raw.trim().substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_')
        if (base.isEmpty()) return ""
        // Always save as lowercase .js: every list filters on that suffix.
        val stem = if (base.endsWith(".js", ignoreCase = true)) base.dropLast(3).trim('.', '_') else base
        if (stem.isEmpty()) return ""
        return "$stem.js"
    }

    fun renameCurrent() {
        val from = opened ?: return
        val to = cleanName(renameText)
        if (to.isEmpty()) {
            onSay("type a file name", false)
            return
        }
        if (to == from) {
            renaming = false
            return
        }
        if (File(presetDir(ctx), to).exists()) {
            onSay("$to already exists", false)
            return
        }
        if (text != saved && !writeCurrent()) return
        val ok = runCatching { File(presetDir(ctx), from).renameTo(File(presetDir(ctx), to)) }.getOrDefault(false)
        if (!ok) {
            onSay("could not rename $from", false)
            return
        }
        // A renamed shipped script must not come back under its old name on the next launch.
        if (shippedNames(ctx).contains(from)) {
            ctx.getSharedPreferences("ge_presets", Context.MODE_PRIVATE).edit().putString(from, "user").apply()
        }
        Prefs.renamePinnedMod(ctx, from, to)
        Prefs.renameSavedMod(ctx, from, to)
        opened = to
        renaming = false
        onRenamed(from, to)
        refresh()
        onSay("renamed to $to", true)
    }

    fun shareScript(name: String, body: String) {
        runCatching {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, name)
                putExtra(Intent.EXTRA_TEXT, body)
            }
            val chooser = Intent.createChooser(send, "share $name")
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(chooser)
        }.onFailure { onSay("could not share $name", false) }
    }

    fun closeEditor() {
        val name = opened ?: return
        if (text != saved) {
            if (!writeCurrent()) return
            onSay("Saved ${modName(name)}", true)
        }
        opened = null
        renaming = false
        deleteArmed = false
        refresh()
    }

    fun openEditor(name: String) {
        val loaded = runCatching { File(presetDir(ctx), name).readText() }.getOrNull()
        if (loaded == null) {
            onSay("Could not read ${modName(name)}", false)
        } else {
            opened = name
            text = loaded
            saved = loaded
            renaming = false
            deleteArmed = false
        }
    }

    fun newMod() {
        var name = "new.js"
        var n = 2
        while (File(presetDir(ctx), name).exists()) {
            name = "new-$n.js"
            n++
        }
        val body = "// $name\n"
        val created = runCatching { File(presetDir(ctx), name).writeText(body) }.isSuccess
        if (created) {
            refresh()
            opened = name
            text = body
            saved = body
            renaming = false
            deleteArmed = false
            onSay("New mod created. Edit the code, then tap Save.", true)
        } else {
            onSay("Could not create a mod file.", false)
        }
    }

    // Tapping the Mods tab while the code editor is open returns to the list.
    LaunchedEffect(navReset) {
        if (navReset > 0 && opened != null) closeEditor()
    }
    // Save unsaved code when another bottom tab closes the Mods screen.
    val latestOpened = rememberUpdatedState(opened)
    val latestText = rememberUpdatedState(text)
    val latestSaved = rememberUpdatedState(saved)
    DisposableEffect(Unit) {
        onDispose {
            val name = latestOpened.value
            val body = latestText.value
            if (name != null && body != latestSaved.value) {
                runCatching { File(presetDir(ctx), name).writeText(body) }
            }
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val res = withContext(Dispatchers.IO) { uris.map { importScript(ctx, it) } }
                refresh()
                var good = 0
                var bad = 0
                var firstName: String? = null
                var firstWhy: String? = null
                for ((name, why) in res) {
                    if (name != null) {
                        good++
                        if (firstName == null) firstName = name
                    } else {
                        bad++
                        if (firstWhy == null && why != null) firstWhy = why
                    }
                }
                when {
                    good > 0 && bad == 0 -> onSay(if (good == 1) "Added ${modName(firstName ?: "new mod")}" else "Added $good mod files", true)
                    good > 0 -> onSay("Added $good, skipped $bad: ${firstWhy ?: "not a mod file"}", false)
                    else -> onSay(firstWhy ?: "Could not add the mod file.", false)
                }
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }
    BackHandler(enabled = opened != null && !sheetOpen && active) {
        fire(SoundKind.CLOSE)
        if (renaming) renaming = false
        else if (deleteArmed) deleteArmed = false
        else closeEditor()
    }

    Column(Modifier.fillMaxSize()) {
        if (opened == null) {
            Head("My mods", onBack) {
                Pill("Add mod files", false) { importer.launch(arrayOf("*/*")) }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "These are your mods. Tap a button to use one. You do not need to edit code. To change code, tap Advanced on a mod.",
                color = pal.muted,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
            Spacer(Modifier.height(10.dp))
            val trimmed = query.trim()
            val shown = files.filter { trimmed.isEmpty() || it.name.contains(trimmed, ignoreCase = true) || modName(it.name).contains(trimmed, ignoreCase = true) }
            if (files.isNotEmpty()) {
                SearchField(query, "Search mods", { query = it }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
            }
            if (files.isEmpty()) {
                Empty("No mods yet. Tap Add mod files to add one from this headset.")
            } else if (shown.isEmpty()) {
                Empty("No mod matches \"$trimmed\"")
            } else {
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                    shown.forEach { f ->
                        val isDef = f.name == defaultName
                        val isPinned = f.name in pinned
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(pal.panel)
                                .border(1.dp, if (isDef) pal.gold else pal.line, RoundedCornerShape(12.dp))
                                .padding(11.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Ic(if (isDef) Ic.SHIELD else Ic.CODE, if (isDef) pal.gold else pal.muted, 16.dp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(modName(f.name), color = pal.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        (if (isDef) "Picked for you by default" else "Ready to use") + (if (isPinned) " · pinned" else ""),
                                        color = if (isDef || isPinned) pal.gold else pal.muted,
                                        fontSize = 10.sp
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            FlowRow(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Pill("Use to mod a game", false) { onUse(f.name, "patch") }
                                Pill("Use on a running game", false) { onUse(f.name, "inject") }
                                Pill(if (isDef) "Starting mod" else "Make starting mod", isDef) {
                                    if (!isDef) onDefault(f.name)
                                }
                                Pill(if (isPinned) "Pinned" else "Pin to top", isPinned) {
                                    Prefs.togglePinnedMod(ctx, f.name)
                                    refresh()
                                }
                                Pill("Advanced: edit code", false) { openEditor(f.name) }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Pill("Advanced: new mod with code", false) { newMod() }
        } else {
            val dirtyEdit = text != saved
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .tap(SoundKind.CLOSE) { closeEditor() }
                        .clip(RoundedCornerShape(9.dp))
                        .background(pal.panel)
                        .border(1.dp, pal.line, RoundedCornerShape(9.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) { Text("‹ My mods", color = pal.muted, fontSize = 11.sp) }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        modName(opened ?: ""),
                        color = pal.ink,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "Advanced code editor  ·  ${opened ?: ""}",
                        color = pal.muted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    val editLines = text.count { it == '\n' } + 1
                    val mark by animateColorAsState(if (dirtyEdit) pal.gold else pal.good, tween(200), label = "saved")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "$editLines lines, ${text.length} chars  ·  ",
                            color = pal.muted,
                            fontSize = 10.sp
                        )
                        Text(
                            if (dirtyEdit) "unsaved changes" else "saved",
                            color = mark,
                            fontSize = 10.sp,
                            fontWeight = if (dirtyEdit) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Pill(if (dirtyEdit) "Save" else "Saved", dirtyEdit) {
                    val name = opened
                    if (name != null && writeCurrent()) onSay("Saved ${modName(name)}", true)
                }
            }
            if (renaming) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { v -> renameText = v.filter { c -> c.isLetterOrDigit() || c in "._-" }.take(64) },
                        label = { Text("new name, .js is added", color = pal.muted, fontSize = 11.sp) },
                        singleLine = true,
                        interactionSource = renameSrc,
                        modifier = Modifier.weight(1f),
                        textStyle = TextStyle(color = pal.ink, fontSize = 14.sp),
                        colors = fieldColors(pal)
                    )
                    Spacer(Modifier.width(7.dp))
                    Pill("OK", true) { renameCurrent() }
                    Spacer(Modifier.width(7.dp))
                    Pill("Cancel", false) { renaming = false }
                }
            }
            Spacer(Modifier.height(10.dp))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Pill("Use to mod a game", false) {
                    val name = opened
                    if (name != null && writeCurrent()) onUse(name, "patch")
                }
                Pill("Use to start a game with mods", false) {
                    val name = opened
                    if (name != null && writeCurrent()) onUse(name, "spawn")
                }
                Pill("Use on a running game", false) {
                    val name = opened
                    if (name != null && writeCurrent()) onUse(name, "inject")
                }
            }
            Spacer(Modifier.height(7.dp))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Pill("Paste", false) { onPaste { text = it } }
                val isDefault = opened == defaultName
                Pill(if (isDefault) "Starting mod" else "Make starting mod", isDefault) {
                    val name = opened
                    if (name != null) onDefault(name)
                }
                val pinName = opened
                val isPinned = pinName != null && pinName in pinned
                Pill(if (isPinned) "Unpin" else "Pin to top", isPinned) {
                    if (pinName != null) {
                        val now = Prefs.togglePinnedMod(ctx, pinName)
                        pinned = Prefs.pinnedMods(ctx)
                        onSay(if (now) "Pinned ${modName(pinName)}" else "Unpinned ${modName(pinName)}", true)
                    }
                }
                Pill("Rename", renaming) {
                    renameText = opened ?: ""
                    renaming = !renaming
                }
                Pill("Duplicate", false) {
                    val name = opened
                    if (name != null && writeCurrent()) {
                        val stem = name.removeSuffix(".js")
                        var copy = "$stem-copy.js"
                        var n = 2
                        while (File(presetDir(ctx), copy).exists()) {
                            copy = "$stem-copy-${n++}.js"
                        }
                        val ok = runCatching { File(presetDir(ctx), copy).writeText(text) }.isSuccess
                        if (ok) {
                            refresh()
                            onSay("copied to $copy", true)
                        } else {
                            onSay("could not copy $name", false)
                        }
                    }
                }
                Pill("Copy code", false) { onCopy(text) }
                Pill("Share", false) {
                    val name = opened
                    if (name != null && writeCurrent()) shareScript(name, text)
                }
                Pill(if (deleteArmed) "Tap again to delete" else "Delete", deleteArmed, sound = SoundKind.BAD, danger = true) {
                    val name = opened
                    if (name != null) {
                        if (name == defaultName) {
                            onSay("This is the starting mod. Make another mod the starting mod first.", false)
                        } else if (!deleteArmed) {
                            deleteArmed = true
                        } else if (File(presetDir(ctx), name).delete()) {
                            // Remember the delete so seedPresets does not put a shipped script back.
                            if (shippedNames(ctx).contains(name)) {
                                ctx.getSharedPreferences("ge_presets", Context.MODE_PRIVATE)
                                    .edit().putString(name, "user").apply()
                            }
                            Prefs.removePinnedMod(ctx, name)
                            Prefs.removeSavedMod(ctx, name)
                            onSay("deleted $name", true)
                            deleteArmed = false
                            opened = null
                            refresh()
                        } else {
                            onSay("could not delete $name", false)
                            deleteArmed = false
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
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
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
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
    var pins by remember { mutableStateOf(Prefs.pinnedMods(ctx)) }
    var files by remember { mutableStateOf(listOf<File>()) }
    LaunchedEffect(Unit) {
        pins = Prefs.pinnedMods(ctx)
        files = presetDir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".js") }
            ?.let { pinnedFirstFiles(it, pins) } ?: emptyList()
    }
    Column(Modifier.fillMaxSize()) {
        Head("Starting mod", onBack)
        Spacer(Modifier.height(6.dp))
        Text("This is the mod picked for you when you mod a game, start a game or add mods to a running game. Tap one to use it. Pinned mods show first.", color = pal.muted, fontSize = 11.sp, lineHeight = 16.sp)
        Spacer(Modifier.height(10.dp))
        if (files.isEmpty()) {
            Empty("No mods yet. Add one on the Mods page.")
        } else {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                files.forEach { f ->
                    val on = f.name == current
                    val isPinned = f.name in pins
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (on) pal.panel else Color.Transparent)
                            .border(1.dp, if (on) pal.gold else pal.line, RoundedCornerShape(12.dp))
                            .padding(11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            Modifier.weight(1f).tap(SoundKind.TOGGLE) { onPick(f.name) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Ic(if (on) Ic.SHIELD else Ic.CODE, if (on) pal.gold else pal.muted, 16.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(modName(f.name), color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text((if (isPinned) "pinned · " else "") + f.name, color = if (isPinned) pal.gold else pal.muted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (on) {
                            Spacer(Modifier.width(6.dp))
                            Text("In use", color = pal.gold, fontSize = 10.sp)
                        }
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier
                                .tap(SoundKind.TOGGLE) {
                                    Prefs.togglePinnedMod(ctx, f.name)
                                    val fresh = Prefs.pinnedMods(ctx)
                                    pins = fresh
                                    files = pinnedFirstFiles(files, fresh)
                                }
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isPinned) pal.gold.copy(alpha = 0.16f) else pal.panel)
                                .border(1.dp, if (isPinned) pal.gold else pal.line, RoundedCornerShape(8.dp))
                                .padding(horizontal = 9.dp, vertical = 6.dp)
                        ) {
                            Text(
                                if (isPinned) "Unpin" else "Pin",
                                color = if (isPinned) pal.gold else pal.muted,
                                fontSize = 10.sp,
                                fontWeight = if (isPinned) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

// ------------------------------------------------------------------ log

@Composable
private fun Logs(
    logs: List<String>,
    onBack: () -> Unit,
    onCopy: (String) -> Unit,
    onClear: () -> Unit,
    onSay: (String, Boolean) -> Unit = { _, _ -> }
) {
    val pal = LocalPal.current
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    val trimmed = query.trim()
    val shown = if (trimmed.isEmpty()) logs else logs.filter { it.contains(trimmed, ignoreCase = true) }
    val scroll = rememberScrollState()
    LaunchedEffect(shown, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Column(Modifier.fillMaxSize()) {
        Head("Activity log", onBack) {
            Row {
                if (logs.isNotEmpty()) {
                    Pill("Share", false) {
                        val body = shown.joinToString("\n")
                        if (body.isBlank()) {
                            onSay("No log lines to share. Clear the search first.", false)
                        } else if (!shareLogText(ctx, body)) {
                            onSay("No app found to share the log", false)
                        }
                    }
                    Spacer(Modifier.width(7.dp))
                }
                Pill("Copy", false) { onCopy(shown.joinToString("\n")) }
                Spacer(Modifier.width(7.dp))
                Pill("Clear", false, onClick = onClear)
            }
        }
        Spacer(Modifier.height(10.dp))
        if (logs.isNotEmpty()) {
            SearchField(query, "Search the log", { query = it }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            Text(
                if (trimmed.isEmpty()) "${logs.size} lines" else "${shown.size} of ${logs.size} lines",
                color = pal.muted,
                fontSize = 10.sp
            )
            Spacer(Modifier.height(6.dp))
        }
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(pal.panel)
                .border(1.dp, pal.line, RoundedCornerShape(12.dp))
                .verticalScroll(scroll)
                .padding(11.dp)
        ) {
            Text(
                shown.joinToString("\n").ifBlank {
                    if (logs.isEmpty()) "Nothing logged yet. Activity will show here after you tap something." else "No line matches \"$trimmed\""
                },
                color = if (shown.isEmpty()) pal.muted else pal.ink,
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
    good: Boolean,
    note: String,
    prog: Progress?,
    logs: List<String>,
    onBack: () -> Unit,
    onCopy: () -> Unit
) {
    val pal = LocalPal.current
    val ctx = LocalContext.current
    val scroll = rememberScrollState()
    LaunchedEffect(logs, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    var elapsed by remember { mutableStateOf(0) }
    var fileError by remember { mutableStateOf("") }
    LaunchedEffect(busy) {
        if (!busy) return@LaunchedEffect
        elapsed = 0
        while (busy) {
            delay(1000)
            elapsed++
        }
    }
    Column(Modifier.fillMaxSize()) {
        Head(if (mode == 1) "Building your modded game" else "Starting your game with mods", onBack) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (elapsed > 0) {
                    Text(
                        if (busy) "${elapsed}s" else "took ${elapsed}s",
                        color = pal.muted,
                        fontSize = 10.sp
                    )
                    Spacer(Modifier.width(8.dp))
                }
                if (mode == 1 && !busy) {
                    Pill("Open files", false) { fileError = openQuestFiles(ctx) }
                    Spacer(Modifier.width(7.dp))
                }
                Pill("Copy log", false, onClick = onCopy)
            }
        }
        Spacer(Modifier.height(14.dp))
        if (prog != null) {
            val frac by animateFloatAsState(prog.fraction.coerceIn(0f, 1f), tween(420), label = "fraction")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    prog.stage.label,
                    color = pal.ink,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Text("${(frac * 100).toInt()}%", color = pal.gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { frac },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                color = pal.gold,
                trackColor = pal.line
            )
            Spacer(Modifier.height(10.dp))
            StageStrip(prog.stage)
            Spacer(Modifier.height(12.dp))
        } else if (busy) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                color = pal.gold,
                trackColor = pal.line
            )
            Spacer(Modifier.height(12.dp))
        }
        if (note.isNotBlank()) {
            Note(note, bad = !busy && !good)
            Spacer(Modifier.height(12.dp))
        }
        if (fileError.isNotBlank()) {
            Note(fileError, bad = true)
            Spacer(Modifier.height(12.dp))
        }
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(pal.panel)
                .border(1.dp, pal.line, RoundedCornerShape(12.dp))
                .verticalScroll(scroll)
                .padding(11.dp)
        ) {
            Text(
                logs.joinToString("\n").ifBlank { "Waiting for progress..." },
                color = pal.muted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
private fun StageStrip(current: Stage) {
    val pal = LocalPal.current
    val stages = Stage.values().toList()
    val pulse = rememberInfiniteTransition(label = "stage")
    val glow = pulse.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
        label = "stageglow"
    )
    val cur = stages.indexOf(current)
    // Wrap, not sideways scroll, so every step stays visible while the run
    // moves through them.
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        stages.forEachIndexed { i, st ->
            val done = cur >= 0 && i < cur
            val now = st == current
            val bg by animateColorAsState(
                when {
                    now -> pal.gold
                    done -> pal.gold.copy(alpha = 0.22f)
                    else -> pal.panel
                },
                tween(220),
                label = "stagebg"
            )
            val fg by animateColorAsState(
                when {
                    now -> pal.bg
                    done -> pal.gold
                    else -> pal.muted
                },
                tween(220),
                label = "stagefg"
            )
            Box(
                Modifier
                    .graphicsLayer {
                        if (now) {
                            val g = glow.value
                            alpha = 0.65f + 0.35f * g
                            scaleX = 0.97f + 0.04f * g
                            scaleY = 0.97f + 0.04f * g
                        }
                    }
                    .clip(RoundedCornerShape(7.dp))
                    .background(bg)
                    .border(1.dp, if (now) pal.gold else pal.line, RoundedCornerShape(7.dp))
                    .padding(horizontal = 7.dp, vertical = 4.dp)
            ) {
                Text(
                    st.label,
                    color = fg,
                    fontSize = 10.sp,
                    fontWeight = if (now) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1
                )
            }
        }
    }
}

// ------------------------------------------------------------------ help

@Composable
private fun HelpSection(title: String, body: String) {
    val pal = LocalPal.current
    Text(title, color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(5.dp))
    Text(body, color = pal.muted, fontSize = 11.sp, lineHeight = 17.sp)
}

@Composable
private fun Help(onClose: () -> Unit) {
    val pal = LocalPal.current
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    val sections = remember {
        listOf(
            "start here" to ("New here? Use the big cards on the Home page. Each card says in plain words what it does.\n\n" +
                "• Mod a game makes a separate modded copy of a game. Works without root. Pick the game, keep your mod, and tap install.\n" +
                "• Add mods to a running game finds a game that is already open, adds your mods while it plays, and stops them when you quit the game. Needs root.\n" +
                "• Send mods to a game while you play opens a game and lets you add or change mods while it runs. Needs root, or wireless debugging for a modded copy.\n" +
                "• Turn on root gives the headset temporary root until the next restart. The root page guides you step by step.\n\n" +
                "Wireless debugging pairing is under the chain link icon at the top of the app. Tap the link icon for a step-by-step tutorial, a How Do I Get The Code? button, and a button that opens the real Android Settings app (not the Quest Settings panel). No other app is needed.\n\n" +
                "When you close a game or open another app, Goldeneyes stops that game's mods for you. That keeps the next game safe to start. The bar at the bottom is always there: Home, Mods, Root, Help and Settings. More tools on the Home page holds extra tools for advanced users. The Starting mod is the mod picked for you by default."),
            "patch a game" to ("Mod a game builds a second copy of a game with your mods inside. Pick one or more mods to put in it, or pick save only to keep the modded copy in Downloads. Search the game list and look for the modded mark on copies made here.\n\n" +
                "Android needs a different app signature for a changed copy, so Goldeneyes gives the copy its own signature. Inside the copy, the hiding guard (the app's hiding layer) lets the game's signature check see the original signature. The new signing key stays in this app and is never put in the game file.\n\n" +
                "The app removes the old copy first, waits until it is gone, then installs the modded copy. The old copy's saved data is removed too. With root or wireless debugging on, it also removes the old copy on other accounts on the headset. If this app may not install apps, the headset installer opens and you tap install there. This works without root or wireless debugging."),
            "live" to ("Live mods adds mods to a game that is already open, without changing the game. The first time, allow the root prompt on screen, or turn on temporary root on the root page. After that, Goldeneyes can add mods straight from root, so no wireless debugging link is needed. You can send, swap and stop mods while the game plays.\n\n" +
                "Without root, link wireless debugging and use a modded copy: tap a mod to swap it in the running game. The Hide root features setting hides the root-only buttons while no root is found."),
            "running game" to ("Open Mod a running game from the Home page. Goldeneyes looks for games that are open and picks the first one. Your starting mod is picked for you. If the game is not open, start it and tap Scan again. Tap the big button to add the mods. This needs root; allow the root prompt once.\n\n" +
                "Keep mods on adds the mods again if the game restarts. Stop mods removes them right now. When you close the game or open another app, Goldeneyes stops all mods for that game by itself, so the next game starts clean.\n\n" +
                "Build modded copy under More options is the no-root path. It needs the installed game. If the Files app says the app conflicts with an existing app, the old copy is still on another account of the headset. Remove it for all accounts in Settings, or link wireless debugging and install from here."),
            "mods" to ("open My mods from the bottom bar. The list shows each mod by name, with simple buttons. Use to mod a game and Use on a running game jump straight to that flow with the mod picked. Make starting mod picks the mod Goldeneyes uses for you by default. Add mod files adds mod files from this headset.\n\n" +
                "The code editor is under the Advanced buttons. Tap Advanced: edit code on a mod to change its code, rename it, duplicate it, share it, copy its code or delete it. Tap Advanced: new mod with code to start a blank mod. Save writes the file. Delete asks for a second tap. Restore built-in mods in Settings puts the stock copies back; your own mods stay."),
            "dll mods" to ("DLL mods are extra mod files that load when a modded copy of a game starts. Open DLL mods on the Home page, tap import dll, and pick mod files made for Quest (.dll or .so).\n\n" +
                "Tap mods in the order they should load. The first one loads first. Then tap Mod a game and pick the game. If one mod fails, the other mods still load.\n\n" +
                "This page only loads DLL mods. It never adds anything to a game that is already open, and DLL mods only work in a modded copy. Pick them in the Mod a game page. Mods made for PC games do not work on Quest and are skipped with a message. Goldeneyes hides the mods from checks that look for mods."),
            "game menu" to ("The Goldeneyes game menu is an in-game panel of buttons for supported games. Turn menu power on to start it and find the game. On Gorilla Tag it loads the Gorilla Tag menu (wrist fly with body velocity, long arms), and X or Start opens its panel. In other supported games it loads goldeneyes.js.\n\n" +
                "The game mods run inside the game, so your head and hands work as normal. No headlock is used (headlock locks your view in place). Old headlock settings are cleared when you connect and when Gorilla Tag comes to the front. The overlay is optional. The page controls every feature and key bind, and the Settings tab has help tools, the headlock fix and a full reset. The connection comes from root, wireless debugging, or the link that the connection helper app Ocular Migraine opens."),
            "pairing" to ("Wireless debugging is optional when the app has root. It lets the app reach the headset without a cable. Tap the chain link icon at the top of the app to open the pairing page.\n\n" +
                "First time only: turn on Developer Mode with the Meta Horizon app on your phone. Tap Devices, tap your headset, then Headset Settings, then Developer Mode, and turn it on. You need a free Meta developer account. If Developer is not in Settings yet, restart the headset and look again.\n\n" +
                "Then put on the headset and tap Open Android settings on the pairing page. This opens the real Android Settings app, not the Quest Settings panel. Go to System (or Advanced on some versions), then Developer options. Turn on Wireless debugging and tap Pair device with pairing code. Keep the small window open. It shows a 6-digit code and a pairing port. Type both numbers on the pairing page and tap Pair and connect. Leave the connect port empty and the app finds it. The page also has a How Do I Get The Code? button.\n\n" +
                "If pairing fails, close the small window and tap Pair device with pairing code again for a new code and port. A headset restart can clear its saved pairing. Pair again when the headset rejects the link. Once paired, it reconnects on its own."),
            "root headset" to ("Root headset gives the headset temporary root until it restarts. Open Root at the bottom, then follow the three steps on the page: connect the headset, check the headset, then tap Start temporary root twice. The page tells you in plain words what passed and what to fix.\n\n" +
                "Only some headsets and software builds are supported. Quest 3 (also called eureka) on build 53145330037100520 and Quest 3S (panther) on build 4183210024500610 use the ReLapse method (its file is called one.sh) with core software version 5.10.252. Quest 2 (hollywood) uses the Kugel method on the builds listed on the page, up to build ${RootTool.Q2_MAX_BUILD}, with core software version 4.19.325. Any other headset, build or core version is refused on purpose. Open Details for advanced users on the root page to see your own numbers.\n\n" +
                "Before it starts, the app checks that the battery is at least ${RootTool.MIN_BATTERY}% and the headset is below ${RootTool.MAX_TEMP_C}°C. If either reading is missing, it will not run. Close other apps before you start: root does not start while another app is in front, so the root method cannot close or crash an open app. Each restart allows one root try. Nothing is installed permanently (flashed) and no system files are written. When root comes up, app root turns on by itself, so adding mods, hiding root and stopping updates work. Keep updates off with the Keep updates off card on the root page so the headset stays on a supported build. The Hide root from Gilla card turns on the hiding guard when Gilla opens, without closing or restarting it. Use Start a game protected to open another game with the guard already on, before the game checks anything.\n\n" +
                "Never press install or flash in a Magisk app (a root tool for other Android devices) and never add Magisk modules. On Quest 3 and 3S the method checks its files are not damaged after it unpacks them. On Quest 2 the Kugel helper stays in memory until restart and is never closed. A headset restart turns root off, and the last run card tells you if the headset restarted during a run. No tool can promise zero risk: the root method can still crash the headset, but a crash only needs a restart."),
            "hiding guard" to ("The hiding guard (the app's hiding layer) always runs. It hides signs that a game could use to find mods or root, such as other open apps, memory maps and system settings. A modded copy loads the guard before the game starts. The stock game guard on the root page needs no modded copy. When root is ready, the watcher turns the hiding guard on for Gilla as it opens, without closing or restarting it. The watcher waits while a root run is in progress. A guard stays on its game while the game runs, even when the game leaves the screen. Other stock games are not touched automatically, so opening them and adding mods does not put two mod tools in the same game. Use Start a game protected on the root page to open another stock game with hiding already on before its first check. Start a game with mods does this for supported games too. Adding mods to a game that is already open is too late for checks at launch.\n\n" +
                "In a modded copy, the guard lets the game's signature check see the original signature, so it passes, and the version number stays the store value. The new signing key stays in this app and is never in the game file. Checks that read the game file directly, checks built into the game, and server checks like Meta sign-in can still refuse a modded copy. Adding mods to a game that is already open does not change its signature.\n\n" +
                "Hiding strength in Settings picks how much extra hiding is used. Game check delay is how long after launch the guard waits before it checks the game. Balanced hiding strength and 0 seconds work for most games."),
            "pins, filters and saved lists" to ("Use Pin on a game, or on a mod in My mods or Starting mod, to keep it at the top of lists. Pinned games show first in the game picker, and pinned mods show first on My mods, the game picker and Starting mod.\n\n" +
                "In the game picker, Pinned only and Modded copies only filter the game list. Tap Clear filters to see every game again.\n\n" +
                "Save mod list keeps the mods you picked, in their order. Tap Use saved list to load them again for another game, or Clear saved list to remove them. Share on the Activity log page sends the visible log lines to another app, so you can ask for help."),
            "anti-ban" to ("Every mod the app runs gets the anti-ban layer right after the hiding guard and before the main mod menu. It makes in-game ban, kick, report and mod checks answer clean or not banned, sets counters like strikes and reports to zero, and keeps watching for new checks that load late. Every built-in mod also has the same layer so it works on its own, and loading it twice is safe.\n\n" +
                "It changes only answers on your headset. It does not change what other players can do, and it cannot overrule a ban decided by the game server.")
        )
    }
    val q = query.trim()
    val shown = if (q.isEmpty()) sections else sections.filter { it.first.contains(q, true) || it.second.contains(q, true) }
    val version = remember {
        runCatching {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            (pi.versionName ?: "") + " (build " + pi.longVersionCode + ")"
        }.getOrDefault("")
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "How this app works",
                color = pal.ink,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Pill("close", false, onClick = onClose)
        }
        Spacer(Modifier.height(12.dp))
        Note("Start with the first section if you are new. Search or scroll for the rest. Buttons that confirm ask for a second tap.")
        Spacer(Modifier.height(10.dp))
        SearchField(query, "search help", { query = it }, Modifier.fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        Text(
            if (q.isEmpty()) "${sections.size} sections" else "${shown.size} of ${sections.size} sections",
            color = pal.muted,
            fontSize = 10.sp
        )
        Spacer(Modifier.height(14.dp))
        if (shown.isEmpty()) {
            Empty("no help section matches \"$q\"")
        } else {
            shown.forEachIndexed { i, (title, body) ->
                HelpSection(title, body)
                if (i < shown.size - 1) Spacer(Modifier.height(16.dp))
            }
        }
        Spacer(Modifier.height(20.dp))
        Text("Goldeneyes Script Client $version", color = pal.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.height(10.dp))
        Pill("close", false, onClick = onClose)
        Spacer(Modifier.height(24.dp))
    }
}

// ------------------------------------------------------------------ wireless link

@Composable
private fun LinkCard(
    tint: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val pal = LocalPal.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(pal.panel)
            .border(1.dp, tint ?: pal.line, RoundedCornerShape(14.dp))
            .padding(13.dp),
        content = content
    )
}

@Composable
private fun LinkStep(number: Int, title: String, body: String) {
    val pal = LocalPal.current
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Box(
            Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(pal.gold.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Text("$number", color = pal.gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = pal.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(2.dp))
            Text(body, color = pal.muted, fontSize = 11.sp, lineHeight = 16.sp)
        }
    }
}

@Composable
private fun LinkSheet(
    connected: Boolean,
    phase: String,
    stateNote: String,
    root: Root.St,
    note: String,
    noteBad: Boolean,
    busy: String,
    onPair: (String, Int, Int) -> Unit,
    onConnect: (Int) -> Unit,
    onDisconnect: () -> Unit,
    onForget: () -> Unit,
    onNote: (String) -> Unit,
    onClose: () -> Unit
) {
    val pal = LocalPal.current
    val fire = LocalSound.current
    val ctx = LocalContext.current
    val codeSrc = rememberFieldSound()
    val pairSrc = rememberFieldSound()
    val debugSrc = rememberFieldSound()
    var code by rememberSaveable { mutableStateOf("") }
    var pairPort by rememberSaveable { mutableStateOf("") }
    var debugPort by rememberSaveable { mutableStateOf("") }
    var showCodeHelp by rememberSaveable { mutableStateOf(false) }
    var forgetArmed by remember { mutableStateOf(false) }
    var disconnectArmed by remember { mutableStateOf(false) }
    val locked = busy.isNotEmpty()
    val pairing = busy == "pair" || phase == "pairing"
    val connecting = busy == "connect" || phase == "connecting"
    val working = pairing || connecting

    LaunchedEffect(connected) {
        if (connected) {
            code = ""
            pairPort = ""
            forgetArmed = false
        }
        disconnectArmed = false
    }
    LaunchedEffect(forgetArmed) {
        if (forgetArmed) {
            delay(3000)
            forgetArmed = false
        }
    }
    LaunchedEffect(disconnectArmed) {
        if (disconnectArmed) {
            delay(3000)
            disconnectArmed = false
        }
    }

    fun openSettings() {
        val res = openAndroidSettings(ctx)
        if (res.isNotEmpty()) {
            onNote(res)
            fire(SoundKind.BAD)
        }
    }

    fun startPair() {
        if (locked) return
        if (code.length != 6) {
            onNote("Type the 6-digit code from your headset first. Tap How Do I Get The Code? if you need help.")
            fire(SoundKind.BAD)
            return
        }
        val pPort = pairPort.toIntOrNull() ?: 0
        if (pairPort.isNotEmpty() && pPort !in 1..65535) {
            onNote("The pairing port must be between 1 and 65535.")
            fire(SoundKind.BAD)
            return
        }
        val dPort = debugPort.toIntOrNull() ?: 0
        if (debugPort.isNotEmpty() && dPort !in 1..65535) {
            onNote("The connect port must be between 1 and 65535.")
            fire(SoundKind.BAD)
            return
        }
        onNote("")
        onPair(code, pPort, dPort)
    }

    fun startConnect() {
        if (locked) return
        val dPort = debugPort.toIntOrNull() ?: 0
        if (debugPort.isNotEmpty() && dPort !in 1..65535) {
            onNote("The connect port must be between 1 and 65535.")
            fire(SoundKind.BAD)
            return
        }
        onNote("")
        onConnect(dPort)
    }

    val quietNote = stateNote.isBlank() || stateNote == "wireless debugging is off" ||
        stateNote == "disconnected" || stateNote == "idle"
    val detail = when {
        note.isNotBlank() -> note
        connected || working -> ""
        quietNote -> ""
        else -> stateNote
    }
    val detailBad = when {
        note.isNotBlank() -> noteBad
        detail.contains("fail", true) || detail.contains("reject", true) || detail.contains("wrong", true) -> true
        else -> false
    }
    val statusTitle = when {
        pairing -> "Pairing..."
        connecting -> "Looking for your headset..."
        connected -> "Connected"
        else -> "Not connected"
    }
    val statusBody = when {
        pairing -> "Keep the small pairing window open on your headset until this finishes."
        connecting -> "Make sure Wireless debugging is still on. This can take a few seconds."
        connected -> "Wireless debugging is linked. You can close this page and use the app."
        root == Root.St.READY -> "Root is ready, so a wireless link is optional. Pair only if you want to use it."
        else -> "Pair your headset once. Follow the easy steps on this page. You do not need to know code."
    }
    val statusEdge = when {
        working -> pal.gold
        connected -> pal.good
        else -> pal.line
    }
    val statusDot = when {
        working -> pal.gold
        connected -> pal.good
        else -> pal.muted
    }
    val detailInk = if (detailBad) pal.bad else pal.gold

    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Ic(Ic.LINK, if (connected) pal.gold else pal.muted, 19.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                "Wireless debugging",
                color = pal.ink,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Pill("Close", false, onClick = onClose)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Pair your headset once so Goldeneyes can reach it without a cable. Everything for pairing is on this page.",
            color = pal.muted,
            fontSize = 11.sp,
            lineHeight = 16.sp
        )
        Spacer(Modifier.height(12.dp))

        LinkCard(tint = statusEdge) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulseDot(working, pal.gold, statusDot)
                Spacer(Modifier.width(8.dp))
                Text(
                    statusTitle,
                    color = when {
                        working -> pal.gold
                        connected -> pal.good
                        else -> pal.ink
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(statusBody, color = pal.muted, fontSize = 11.sp, lineHeight = 16.sp)
            if (detail.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(detail, color = detailInk, fontSize = 11.sp, fontWeight = FontWeight.Bold, lineHeight = 16.sp)
            }
        }

        Spacer(Modifier.height(10.dp))
        WrapRow {
            Pill("Open Android settings", false) { openSettings() }
            Pill(if (showCodeHelp) "Hide code help" else "How Do I Get The Code?", showCodeHelp) {
                showCodeHelp = !showCodeHelp
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            "Open Android settings opens the real Android Settings app on your headset, not the Quest Settings panel. How Do I Get The Code? shows where the code is. New here? Follow the easy steps below the pair boxes.",
            color = pal.muted,
            fontSize = 10.sp,
            lineHeight = 15.sp
        )

        if (showCodeHelp) {
            Spacer(Modifier.height(10.dp))
            LinkCard(tint = pal.gold) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Ic(Ic.INFO, pal.gold, 17.dp)
                    Spacer(Modifier.width(7.dp))
                    Text("How do I get the code?", color = pal.gold, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(6.dp))
                Text("The code is shown on your headset, not in this app.", color = pal.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(7.dp))
                Text(
                    "1. Tap Open Android settings. It opens the real Android Settings app, not the Quest Settings panel.\n" +
                        "2. In Android Settings, go to System (or Advanced on some versions), then Developer options.\n" +
                        "3. Tap Wireless debugging, then Pair device with pairing code.\n" +
                        "4. A small window opens on your headset. It shows two numbers:\n" +
                        "   Pairing code: 6 digits, like 123456\n" +
                        "   Pairing port: a short number, like 37123\n" +
                        "5. Keep that window open. Type both numbers in the boxes below.\n\n" +
                        "If the window closes, tap Pair device with pairing code again. You will get a new code and a new port. Always use the newest ones.\n\n" +
                        "Do you not see Developer options? Developer Mode is still off. Do the Developer Mode part of the tutorial below first.",
                    color = pal.muted,
                    fontSize = 11.sp,
                    lineHeight = 17.sp
                )
                Spacer(Modifier.height(8.dp))
                Pill("Open Android settings", true) { openSettings() }
            }
        }

        Spacer(Modifier.height(16.dp))
        SectionLabel("pair now")
        Spacer(Modifier.height(7.dp))
        LinkCard {
            Text("6-digit code from your headset", color = pal.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(5.dp))
            OutlinedTextField(
                value = code,
                onValueChange = { v -> code = v.filter { it in '0'..'9' }.take(6) },
                label = { Text("6-digit code", color = pal.muted, fontSize = 11.sp) },
                singleLine = true,
                enabled = !locked,
                interactionSource = codeSrc,
                modifier = Modifier.fillMaxWidth(),
                textStyle = TextStyle(color = pal.ink, fontSize = 16.sp),
                colors = fieldColors(pal)
            )
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = pairPort,
                    onValueChange = { v -> pairPort = v.filter { it in '0'..'9' }.take(5) },
                    label = { Text("pairing port", color = pal.muted, fontSize = 11.sp) },
                    singleLine = true,
                    enabled = !locked,
                    interactionSource = pairSrc,
                    modifier = Modifier.weight(1f),
                    textStyle = TextStyle(color = pal.ink, fontSize = 14.sp),
                    colors = fieldColors(pal)
                )
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(
                    value = debugPort,
                    onValueChange = { v -> debugPort = v.filter { it in '0'..'9' }.take(5) },
                    label = { Text("connect port (optional)", color = pal.muted, fontSize = 11.sp) },
                    singleLine = true,
                    enabled = !locked,
                    interactionSource = debugSrc,
                    modifier = Modifier.weight(1f),
                    textStyle = TextStyle(color = pal.ink, fontSize = 14.sp),
                    colors = fieldColors(pal)
                )
            }
            Spacer(Modifier.height(5.dp))
            Text(
                "The pairing port is next to the 6-digit code in the small window. Leave the connect port empty unless the app asks for it. The app finds the connect port for you.",
                color = pal.muted,
                fontSize = 10.sp,
                lineHeight = 15.sp
            )
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .tap(SoundKind.OK) { startPair() }
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (locked) pal.line else pal.gold)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    when {
                        pairing -> "Pairing... keep the window open"
                        locked -> "Please wait..."
                        else -> "Pair and connect"
                    },
                    color = if (locked) pal.muted else pal.bg,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(9.dp))
            WrapRow {
                if (connected) {
                    Pill(if (disconnectArmed) "tap again to disconnect" else "Disconnect", disconnectArmed) {
                        if (locked) return@Pill
                        if (disconnectArmed) {
                            disconnectArmed = false
                            onDisconnect()
                        } else {
                            disconnectArmed = true
                        }
                    }
                } else {
                    Pill(if (busy == "connect") "connecting..." else "Connect saved link", busy == "connect") {
                        if (!locked) startConnect()
                    }
                }
                Pill(if (forgetArmed) "tap again to forget" else "Forget link", forgetArmed, danger = true) {
                    if (locked) return@Pill
                    if (forgetArmed) {
                        forgetArmed = false
                        onForget()
                    } else {
                        forgetArmed = true
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Disconnect stops the link for now. Connect saved link uses a pairing saved by this app. Forget link deletes the saved pairing, so you must pair again.",
                color = pal.muted,
                fontSize = 10.sp,
                lineHeight = 15.sp
            )
        }

        Spacer(Modifier.height(16.dp))
        SectionLabel("easy setup tutorial")
        Spacer(Modifier.height(7.dp))
        LinkCard {
            Text("First time only: turn on Developer Mode (dev mode)", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "Developer Mode is a setting that lets your headset work with tools like this app. You turn it on with your phone, not inside the headset. Already see Developer in headset Settings? Skip to the next part.",
                color = pal.muted,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
            Spacer(Modifier.height(6.dp))
            LinkStep(
                1, "Open the Meta Horizon app on your phone",
                "Sign in with the same account you use on your headset."
            )
            LinkStep(
                2, "Open your headset settings",
                "Tap Devices (or the headset icon), tap your headset, then tap Headset Settings."
            )
            LinkStep(
                3, "Turn on Developer Mode",
                "Tap Developer Mode and turn the switch on. You need a free verified Meta developer account. Go to developers.meta.com on your phone and make one first if you do not have one."
            )
            LinkStep(
                4, "Come back to your headset",
                "If Developer is not in Settings yet, restart the headset and look again."
            )
        }
        Spacer(Modifier.height(10.dp))
        LinkCard {
            Text("Pair with wireless debugging", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "Put on your headset and keep it awake. Do these steps in order.",
                color = pal.muted,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
            Spacer(Modifier.height(6.dp))
            LinkStep(
                1, "Open Android Settings on your headset",
                "Tap Open Android settings above. It opens the real Android Settings app, not the Quest Settings panel. Then tap System (or Advanced on some versions), then Developer options."
            )
            LinkStep(
                2, "Turn on Wireless debugging",
                "Tap the switch next to Wireless debugging so it is on. Leave it on while you pair."
            )
            LinkStep(
                3, "Tap Pair device with pairing code",
                "A small window opens. Keep it open. It shows a 6-digit pairing code and a pairing port. Tap How Do I Get The Code? above if you cannot find them."
            )
            LinkStep(
                4, "Type both numbers above and pair",
                "Leave Connect port empty. Tap Pair and connect above and wait a few seconds."
            )
        }

        Spacer(Modifier.height(12.dp))
        Note("Still not pairing? Close the small window on your headset, tap Pair device with pairing code again, and use the new code and port. Keep the new window open while you type.")
        Spacer(Modifier.height(12.dp))
        Pill("Close", false, onClick = onClose)
        Spacer(Modifier.height(24.dp))
    }
}

// ------------------------------------------------------------------ settings

@Composable
private fun WrapRow(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

@Composable
private fun Settings(
    dark: Boolean,
    sound: Boolean,
    stealth: Int,
    armDelay: Int,
    accent: Int,
    textSize: Int,
    installAfter: Boolean,
    root: Root.St,
    hideRoot: Boolean,
    temp: TempRoot.Info,
    tempBusy: Boolean,
    note: String,
    noteBad: Boolean,
    busy: String,
    onDark: (Boolean) -> Unit,
    onSound: (Boolean) -> Unit,
    onStealth: (Int) -> Unit,
    onDelay: (Int) -> Unit,
    onAccent: (Int) -> Unit,
    onTextSize: (Int) -> Unit,
    onInstallAfter: (Boolean) -> Unit,
    onRestorePresets: () -> Unit,
    onNote: (String) -> Unit,
    onOpenLink: () -> Unit,
    onRemoveAll: (String) -> Unit,
    onHideRoot: (Boolean) -> Unit,
    onGrantRoot: () -> Unit,
    onTempStart: () -> Unit,
    onTempStop: () -> Unit,
    onOpenRoot: () -> Unit,
    onClose: () -> Unit
) {
    val pal = LocalPal.current
    val fire = LocalSound.current
    val appCtx = LocalContext.current
    val cleanSrc = rememberFieldSound()
    var lastTick by remember { mutableStateOf(-1) }
    var cleanPkg by remember { mutableStateOf("") }
    var cleanArmed by remember { mutableStateOf(false) }
    val locked = busy.isNotEmpty()
    var restoreArmed by remember { mutableStateOf(false) }
    LaunchedEffect(restoreArmed) {
        if (restoreArmed) {
            delay(3000)
            restoreArmed = false
        }
    }
    LaunchedEffect(cleanArmed) {
        if (cleanArmed) {
            delay(3000)
            cleanArmed = false
        }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Settings", color = pal.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Pill("Close", false, onClick = onClose)
    }
    Spacer(Modifier.height(10.dp))
    Text(
        "Everything here is optional. The app works with the defaults. Open Android settings opens the real Android Settings app on your headset, not the Quest Settings panel.",
        color = pal.muted,
        fontSize = 11.sp,
        lineHeight = 16.sp
    )
    Spacer(Modifier.height(8.dp))
    Pill("Open Android settings", false) {
        val res = openAndroidSettings(appCtx)
        if (res.isNotEmpty()) onNote(res)
    }
    Spacer(Modifier.height(12.dp))
    Note("Wireless debugging pairing has its own page. Tap the chain link icon at the top of the app to open it, or tap Open wireless debugging below.")
    Spacer(Modifier.height(8.dp))
    Pill("Open wireless debugging", false) { onOpenLink() }
    Spacer(Modifier.height(14.dp))

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Root buttons", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(
                when {
                    root == Root.St.READY && hideRoot -> "Root is ready, but you hid them."
                    root == Root.St.READY -> "Root is ready, so they are shown."
                    hideRoot -> "Hidden while root is off. They turn on by themselves when root is ready."
                    else -> "Shown. They work when root is ready."
                },
                color = pal.muted,
                fontSize = 10.sp,
                lineHeight = 14.sp
            )
        }
        Spacer(Modifier.width(8.dp))
        Pill("root buttons: " + (if (hideRoot) "hidden" else "shown"), hideRoot) { onHideRoot(!hideRoot) }
    }
    Spacer(Modifier.height(12.dp))

    if (!hideRoot) {
        RootBanner(
            root, onGrantRoot, onOpenRoot,
            rootOffByUser = root == Root.St.READY && !Root.ready() && TempRoot.stoppedByUser(LocalContext.current)
        )
        Spacer(Modifier.height(8.dp))
    }
    if (note.isNotBlank()) {
        Text(note, color = if (noteBad) pal.bad else pal.gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
    }

    Spacer(Modifier.height(16.dp))
    if (!hideRoot) {
    Text("App root", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    val rootSource = when (temp.source) {
        "root manager" -> "root manager"
        "rooted adb shell" -> "wireless root shell"
        "Kugel root shell" -> "Quest 2 root shell"
        else -> temp.source
    }
    val tempLine = when (temp.st) {
        TempRoot.St.ACTIVE ->
            "On until the headset restarts — using $rootSource."
        TempRoot.St.STARTING -> "Turning on..."
        TempRoot.St.STOPPING -> "Turning off..."
        TempRoot.St.FAILED -> temp.detail.ifBlank { "Could not turn on app root." }
        TempRoot.St.STOPPED ->
            "Off." + (if (temp.detail.isNotBlank() && temp.detail != "temp root is off" && temp.detail != "temp root stopped, temp files removed") "  " + temp.detail else "")
    }
    Note(tempLine, bad = temp.st == TempRoot.St.FAILED)
    Spacer(Modifier.height(8.dp))
    val tempWorking = tempBusy || temp.st == TempRoot.St.STARTING || temp.st == TempRoot.St.STOPPING
    if (temp.st == TempRoot.St.ACTIVE || TempRoot.hasSession()) {
        Pill(if (tempWorking) "working..." else "turn off app root", false) {
            if (!tempWorking) onTempStop()
        }
    } else {
        Pill(if (tempWorking) "turning on..." else "turn on app root", true) {
            if (!tempWorking) onTempStart()
        }
    }
    Spacer(Modifier.height(5.dp))
    Text(
        "Lets Goldeneyes use root without another pop-up until the headset restarts. The root page turns this on for you in one tap after root is on. " +
            "Turning it off does not turn off temporary root. It turns back on by itself when you open a root tool or check root.",
        color = pal.muted,
        fontSize = 10.sp,
        lineHeight = 15.sp
    )
    Spacer(Modifier.height(8.dp))
    Pill("open root headset", false) { onOpenRoot() }
    }

    Spacer(Modifier.height(16.dp))
    Text("remove an old copy on all accounts", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(5.dp))
    Text(
        "If the Files app says an app conflicts with an existing app after you uninstalled it, another account on the " +
            "headset still has the old copy. Type the game's app ID (also called the package name), then remove the old " +
            "copy for every account. This needs root or wireless debugging.",
        color = pal.muted,
        fontSize = 10.sp,
        lineHeight = 15.sp
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = cleanPkg,
        onValueChange = { v ->
            cleanPkg = v.filter { it.isLetterOrDigit() || it == '.' || it == '_' }.take(255)
            cleanArmed = false
        },
        label = { Text("app ID (package name)", color = pal.muted, fontSize = 11.sp) },
        singleLine = true,
        enabled = !locked,
        interactionSource = cleanSrc,
        modifier = Modifier.fillMaxWidth(),
        textStyle = TextStyle(color = pal.ink, fontSize = 14.sp),
        colors = fieldColors(pal)
    )
    Spacer(Modifier.height(8.dp))
    Pill(if (cleanArmed) "tap again to remove for all accounts" else "remove old copy on all accounts", cleanArmed) {
        if (locked) return@Pill
        if (cleanPkg.isBlank()) {
            onNote("Type the app ID first")
            return@Pill
        }
        if (cleanArmed) {
            cleanArmed = false
            onRemoveAll(cleanPkg.trim())
        } else {
            cleanArmed = true
        }
    }

    Spacer(Modifier.height(20.dp))
    Text("hiding strength", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(5.dp))
    Text(
        "The hiding guard is always on. It hides signs of root and mods from games. Balanced works for most games.",
        color = pal.muted,
        fontSize = 10.sp,
        lineHeight = 15.sp
    )
    Spacer(Modifier.height(6.dp))
    WrapRow {
        Pill("light", stealth == 0) { onStealth(0) }
        Pill("balanced", stealth == 1) { onStealth(1) }
        Pill("strongest", stealth == 2) { onStealth(2) }
    }
    Spacer(Modifier.height(16.dp))
    Text("game check delay: " + (armDelay / 1000) + " s", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(5.dp))
    Text(
        "How long the hiding guard waits before it checks the game. Leave it at 0 seconds unless a game needs more time to load.",
        color = pal.muted,
        fontSize = 10.sp,
        lineHeight = 15.sp
    )
    Slider(
        value = armDelay.toFloat(),
        onValueChange = {
            val v = it.toInt()
            val step = v / 1000
            if (step != lastTick) {
                lastTick = step
                fire(SoundKind.SLIDER)
            }
            onDelay(v)
        },
        valueRange = 0f..20000f,
        steps = 19,
        colors = SliderDefaults.colors(
            thumbColor = pal.gold,
            activeTrackColor = pal.gold,
            inactiveTrackColor = pal.line,
            activeTickColor = pal.bg,
            inactiveTickColor = pal.muted.copy(alpha = 0.5f)
        )
    )

    Spacer(Modifier.height(12.dp))
    Text("look", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    WrapRow {
        Pill("dark", dark) { onDark(true) }
        Pill("light", !dark) { onDark(false) }
        Pill("sound on", sound) { onSound(true) }
        Pill("sound off", !sound) { onSound(false) }
    }

    Spacer(Modifier.height(12.dp))
    Text("accent", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    WrapRow {
        ACCENTS.forEachIndexed { i, a -> Pill(a.name, accent == i) { onAccent(i) } }
    }

    Spacer(Modifier.height(12.dp))
    Text("text size", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    WrapRow {
        Pill("normal", textSize == 0) { onTextSize(0) }
        Pill("large", textSize == 1) { onTextSize(1) }
        Pill("huge", textSize == 2) { onTextSize(2) }
    }

    Spacer(Modifier.height(12.dp))
    Text("after building a modded copy", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    WrapRow {
        Pill("install", installAfter) { onInstallAfter(true) }
        Pill("save only", !installAfter) { onInstallAfter(false) }
    }
    Spacer(Modifier.height(5.dp))
    Text(
        "install removes the old copy first, then installs the new copy. The old copy's saved data is removed too. " +
            "With root or wireless debugging on, it also removes old copies on other accounts on the headset. " +
            "If this app may not install apps, the headset installer opens and you tap install there. " +
            "save only keeps the new copy in Downloads and the cache. You can change this for one build in the game picker.",
        color = pal.muted,
        fontSize = 10.sp,
        lineHeight = 15.sp
    )

    Spacer(Modifier.height(12.dp))
    Text("built-in mods", color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    Pill(if (restoreArmed) "tap again to overwrite" else "restore built-in mods", restoreArmed) {
        if (restoreArmed) {
            restoreArmed = false
            onRestorePresets()
        } else {
            restoreArmed = true
        }
    }
    Spacer(Modifier.height(5.dp))
    Text(
        "Puts the built-in mods back and overwrites changes to them. Your own mods stay.",
        color = pal.muted,
        fontSize = 10.sp
    )

    Spacer(Modifier.height(20.dp))
    val ctx = LocalContext.current
    val version = remember {
        runCatching {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            (pi.versionName ?: "") + " (build " + pi.longVersionCode + ")"
        }.getOrDefault("")
    }
    Text("Goldeneyes Script Client $version", color = pal.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    Spacer(Modifier.height(10.dp))
    Note("The hiding guard is always on. Balanced hiding strength works for most games. Use stronger hiding only if a game still finds root or mods.")
    Spacer(Modifier.height(16.dp))
    Pill("close", false, onClick = onClose)
    Spacer(Modifier.height(24.dp))
}
