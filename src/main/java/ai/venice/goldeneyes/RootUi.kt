@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package ai.venice.goldeneyes

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Root hub for Quest 2, Quest 3 and Quest 3S.
 *
 * The page is built for someone who does not know code: one status card says
 * what is happening and what to do next, a three step checklist covers
 * connect, check and start, and the technical values live under Details.
 */
@Composable
fun RootPage(onBack: () -> Unit, onOpenLink: () -> Unit) {
    val ctx = LocalContext.current
    val pal = LocalPal.current
    val scope = rememberCoroutineScope()
    val clip = LocalClipboardManager.current
    val info by RootTool.state.collectAsState()
    val rootLast by RootTool.lastRun.collectAsState()
    val root by Root.status.collectAsState()
    val temp by TempRoot.state.collectAsState()
    val stockGuard by StockGuard.state.collectAsState()
    val stockGuardOn by StockGuard.enabledFlow.collectAsState()
    val link by Wireless.state.collectAsState()
    val upd by QuestUpdate.state.collectAsState()

    var guardPick by remember { mutableStateOf(false) }
    var guardApps by remember { mutableStateOf<List<Target>?>(null) }
    var check by remember { mutableStateOf(info.check) }
    var busy by remember { mutableStateOf(false) }
    var tempBusy by remember { mutableStateOf(false) }
    var armed by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var noteBad by remember { mutableStateOf(false) }
    var stopArmed by remember { mutableStateOf(false) }
    var updBusy by remember { mutableStateOf(false) }
    var updArmed by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    var savedLast by remember { mutableStateOf(LastRun.load(ctx)) }

    val working = info.st == RootTool.St.WORKING
    val tempOn = temp.st == TempRoot.St.ACTIVE
    val rooted = root == Root.St.READY || tempOn || check?.rooted == true
    val c = check
    val checkLinked = c?.linked == true
    val blockedByApp = info.st == RootTool.St.WAIT && c?.ok == true && !c.rooted
    val ready = link.connected && checkLinked && c?.ok == true && !c.rooted && !blockedByApp
    val usedTry = link.connected && checkLinked && c?.bootUsed == true && !rooted
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun sayRoot(text: String, bad: Boolean) {
        note = text
        noteBad = bad
    }

    LaunchedEffect(stopArmed) {
        if (stopArmed) {
            delay(4000)
            stopArmed = false
        }
    }
    LaunchedEffect(info.st) {
        if (info.st != RootTool.St.WORKING) stopArmed = false
    }
    LaunchedEffect(armed) {
        if (armed) {
            delay(7000)
            armed = false
        }
    }
    LaunchedEffect(updArmed) {
        if (updArmed) {
            delay(4000)
            updArmed = false
        }
    }
    LaunchedEffect(info.check) { info.check?.let { check = it } }
    LaunchedEffect(blockedByApp, link.connected) {
        if (!blockedByApp || !link.connected) return@LaunchedEffect
        // When the user closes the other app and comes back, clear the wait
        // without a manual recheck.
        while (true) {
            delay(1500)
            if (runCatching { RootTool.clearWait(ctx) }.getOrDefault(false)) break
        }
    }
    LaunchedEffect(link.connected) {
        if (link.connected && !working) {
            // A rooted headset or an earlier run turns into app root here, so
            // the page is right on the first open.
            busy = true
            try {
                runCatching { Root.check(ctx) }
                check = runCatching { RootTool.inspect(ctx) }.getOrNull() ?: check
            } finally {
                busy = false
            }
        } else if (!link.connected) {
            check = runCatching { RootTool.inspect(ctx) }.getOrNull() ?: check
        }
    }
    LaunchedEffect(rooted) { if (rooted) armed = false }
    LaunchedEffect(link.connected, rooted, temp.st) {
        runCatching { QuestUpdate.refresh() }
    }

    fun runCheck() {
        if (busy || working) return
        busy = true
        note = ""
        scope.launch {
            try {
                runCatching { Root.check(ctx) }
                val fresh = runCatching { RootTool.inspect(ctx) }.getOrNull() ?: check
                check = fresh
                if (fresh?.linked != true) sayRoot(fresh?.why ?: "not linked", true)
            } finally {
                busy = false
            }
        }
    }

    fun setTemp(on: Boolean) {
        if (tempBusy) return
        tempBusy = true
        note = ""
        scope.launch {
            try {
                val msg = if (on) {
                    runCatching { TempRoot.start(ctx) }.getOrElse { it.message ?: "app root did not turn on" }
                } else {
                    runCatching { TempRoot.stop(ctx) }.getOrElse { it.message ?: "app root did not turn off" }
                }
                // Do not call Root.check here: on Quest 2 it starts app root again at once.
                check = runCatching { RootTool.inspect(ctx) }.getOrNull() ?: check
                val good = if (on) TempRoot.active() else !TempRoot.active()
                val plain = when {
                    good && on -> "App root is on until the headset restarts."
                    good && !on -> "App root is off." +
                        if (Root.status.value == Root.St.READY) " Temporary root stays on until restart." else ""
                    msg.isNotBlank() -> msg
                    on -> "App root did not turn on."
                    else -> "App root did not turn off."
                }
                sayRoot(plain, !good)
            } finally {
                tempBusy = false
            }
        }
    }

    fun refreshUpdates() {
        if (updBusy) return
        updBusy = true
        scope.launch {
            try {
                runCatching { QuestUpdate.refresh() }
            } finally {
                updBusy = false
            }
        }
    }

    fun setUpdates(on: Boolean) {
        if (updBusy) return
        updArmed = false
        updBusy = true
        note = ""
        scope.launch {
            try {
                val res = runCatching { QuestUpdate.setEnabled(on) }.getOrNull()
                if (res == null) {
                    sayRoot("Could not change updates.", true)
                } else {
                    val good = if (on) res.st == QuestUpdate.St.ON else res.st == QuestUpdate.St.OFF
                    sayRoot(
                        when {
                            good && on -> "Updates are on."
                            good && !on -> "Updates are off. Your build stays the same."
                            res.text.isNotBlank() -> res.text
                            else -> "Could not change updates."
                        },
                        !good
                    )
                }
            } finally {
                updBusy = false
            }
        }
    }

    fun copyStatus() {
        val text = buildString {
            append(info.phase.ifBlank { info.st.name.lowercase() })
            if (info.detail.isNotBlank()) append(": ").append(info.detail)
            if (info.tail.isNotEmpty()) append("\n").append(info.tail.joinToString("\n"))
            val cc = info.check
            if (cc != null && cc.linked) {
                append("\ndevice=").append(cc.device).append(" build=").append(cc.build)
                append(" kernel=").append(cc.kernel).append(" boot=").append(cc.bootId)
                append(" battery=").append(cc.batteryLevel).append("% tempC=").append(cc.batteryTempC)
                append(" rooted=").append(cc.rooted).append(" ok=").append(cc.ok).append(" why=").append(cc.why)
            }
            append("\nroot=").append(root.name).append(" appRoot=").append(temp.st.name)
            if (temp.source.isNotBlank()) append(" source=").append(temp.source)
            append(" update=").append(upd.st.name).append(" (").append(upd.text).append(")")
            append("\nversion=").append(Build.VERSION.RELEASE).append(" sdk=").append(Build.VERSION.SDK_INT)
        }
        clip.setText(AnnotatedString(text))
        sayRoot("Status copied.", false)
    }

    // ---- hero state -----------------------------------------------------
    val updatesWarn = !rooted && (upd.st == QuestUpdate.St.ON || upd.st == QuestUpdate.St.PARTIAL)
    val heroLabel: String
    val heroTitle: String
    val heroBody: String
    val heroTint: Color
    val heroIcon: Ic
    val heroHard: Boolean
    when {
        working -> {
            heroLabel = "ROOTING"
            heroTitle = info.phase.ifBlank { "Rooting your headset" }
            heroBody = info.detail.ifBlank { "Keep the headset awake and let the run finish." }
            heroTint = pal.gold
            heroIcon = Ic.SHIELD
            heroHard = false
        }
        rooted || info.st == RootTool.St.SUCCESS -> {
            heroLabel = "ROOTED"
            heroTitle = if (tempOn) "Root is on until restart" else "This headset is rooted"
            heroBody = when {
                tempOn -> "Everything is ready. Adding mods to games, hiding root and stopping updates all work now."
                temp.st == TempRoot.St.STARTING -> "Turning on app root so Goldeneyes can use this root."
                else -> "Your headset is rooted, but Goldeneyes does not have app root yet. Turn it on so adding mods and the root tools work."
            }
            heroTint = pal.good
            heroIcon = Ic.SHIELD
            heroHard = false
        }
        !link.connected -> {
            heroLabel = "STEP 1 OF 3"
            heroTitle = "Connect your headset"
            heroBody = "Goldeneyes uses wireless debugging to check and root the headset. Tap the chain link icon at the top and follow the steps. Turn on Wireless debugging in the real Android Settings app, then pair once. The app remembers it."
            heroTint = pal.gold
            heroIcon = Ic.LINK
            heroHard = false
        }
        busy || c == null || !checkLinked -> {
            heroLabel = "CHECKING"
            heroTitle = "Checking your headset"
            heroBody = "Reading the model, software, battery and heat. This takes a few seconds."
            heroTint = pal.gold
            heroIcon = Ic.TARGET
            heroHard = false
        }
        usedTry -> {
            heroLabel = "RESTART NEEDED"
            heroTitle = "Restart the headset to try again"
            heroBody = "This restart has already used its one root try. Restart the headset to get one new try."
            heroTint = pal.gold
            heroIcon = Ic.INFO
            heroHard = false
        }
        ready -> {
            heroLabel = "READY"
            heroTitle = "Ready for temporary root"
            heroBody = "Your headset passed every check. Temporary root lasts until the next restart. Nothing is flashed, and nothing stays after a restart."
            heroTint = pal.good
            heroIcon = Ic.SHIELD
            heroHard = false
        }
        else -> {
            val cc = c
            val hard = !cc.vendorOk || !cc.supported || !cc.buildOk || !cc.kernelOk
            heroHard = hard
            heroTint = if (hard) pal.bad else pal.gold
            heroIcon = Ic.INFO
            heroLabel = if (hard) "NOT SUPPORTED" else "NOT READY YET"
            heroTitle = when {
                blockedByApp -> "Close other apps first"
                !cc.vendorOk || !cc.supported -> "This headset is not supported"
                !cc.buildOk -> "This software build is not supported"
                !cc.kernelOk -> "This software does not match"
                !cc.bootDone -> "Still starting up"
                !cc.bootId.matches(Regex("[0-9A-Za-z-]{8,64}")) -> "Restart the headset"
                cc.batteryLevel < 0 || cc.batteryTempC < 0.0 -> "Could not read battery and heat"
                !cc.batteryOk -> "Charge the headset first"
                !cc.thermalOk -> "Let the headset cool first"
                cc.why.contains("restarted during") -> "Cooling down after a restart"
                else -> "Not ready yet"
            }
            heroBody = if (blockedByApp && info.detail.isNotBlank()) info.detail
                else cc.why + if (hard) " Nothing was changed." else ""
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill("‹ back", false, onClick = onBack)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("root headset", color = pal.ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Temporary root until you restart the headset. Guided step by step. Nothing is flashed.",
                    color = pal.muted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        // hero: status and next action
        RCard {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val tint by animateColorAsState(heroTint, tween(220), label = "herotint")
                    Box(
                        Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(tint.copy(alpha = 0.14f))
                            .border(1.dp, tint.copy(alpha = 0.45f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) { Ic(heroIcon, tint, 23.dp) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(heroLabel, color = heroTint, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                        Spacer(Modifier.height(2.dp))
                        Text(heroTitle, color = pal.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold, lineHeight = 23.sp)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(heroBody, color = pal.muted, fontSize = 12.sp, lineHeight = 17.sp)
                if (heroHard && c?.linked == true) {
                    Spacer(Modifier.height(4.dp))
                    Text("Open Details at the bottom to see your software and core version numbers.", color = pal.muted, fontSize = 11.sp)
                }

                FlowRow(
                    Modifier.padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Tag(if (link.connected) "Headset connected" else "Headset not connected", if (link.connected) pal.good else pal.muted, link.connected)
                    when {
                        tempOn -> Tag("App root on until restart", pal.good, true)
                        rooted -> Tag("Headset rooted", pal.good, true)
                        else -> Tag("Root off", pal.muted, false)
                    }
                    if (working) {
                        val secs = info.elapsed
                        Tag("Working ${secs / 60}m ${secs % 60}s", pal.gold, true)
                    }
                }

                if (working) {
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                        color = pal.gold,
                        trackColor = pal.gold.copy(alpha = 0.15f)
                    )
                    if (info.battery >= 0 || info.tempC >= 0.0) {
                        Spacer(Modifier.height(8.dp))
                        val live = ArrayList<String>()
                        if (info.battery >= 0) live += "Battery ${info.battery}%"
                        if (info.tempC >= 0.0) live += String.format(Locale.US, "Heat %.1f°C", info.tempC)
                        Text("At start: " + live.joinToString("  ·  "), color = pal.muted, fontSize = 11.sp)
                    }
                    if (info.tail.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(pal.bg)
                                .border(1.dp, pal.line, RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text(
                                info.tail.takeLast(3).joinToString("\n"),
                                color = pal.muted,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Keep the headset awake. Do not close Goldeneyes or start again until it finishes. " +
                            "A notification keeps the run alive if you change pages.",
                        color = pal.muted,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                    val canStop = !info.phase.startsWith("root is live") && !info.phase.startsWith("root is already live")
                    if (canStop) {
                        Spacer(Modifier.height(10.dp))
                        BigAction(
                            if (stopArmed) "Tap again to stop" else "Stop run",
                            BigKind.DANGER,
                            Modifier.fillMaxWidth()
                        ) {
                            if (!stopArmed) {
                                stopArmed = true
                            } else {
                                stopArmed = false
                                if (RootTool.stop()) sayRoot("Stopping the root run and cleaning up.", false)
                                else sayRoot("The root run already finished.", true)
                            }
                        }
                        if (stopArmed) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Stop uses up this restart's one try. Quest 2 leaves the Kugel process running so a live root is never hurt. Restart the headset before you try again.",
                                color = pal.muted,
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            )
                        }
                    }
                } else {
                    if (ready && updatesWarn) {
                        Spacer(Modifier.height(10.dp))
                        Note("Updates are on. Turn them off below first, or an update can remove support for this root.", bad = true)
                    }
                    if (temp.st == TempRoot.St.FAILED && temp.detail.isNotBlank() && !rooted) {
                        Spacer(Modifier.height(8.dp))
                        Note(temp.detail, bad = true)
                    }
                    if (info.st == RootTool.St.FAILED && info.detail.isNotBlank() && info.detail != heroBody) {
                        Spacer(Modifier.height(8.dp))
                        Note(info.detail, bad = true)
                    }

                    Spacer(Modifier.height(12.dp))
                    when {
                        rooted -> {
                            if (tempOn) {
                                BigAction("Done", BigKind.PRIMARY, Modifier.fillMaxWidth()) { onBack() }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "Root and app root stay on until the headset restarts. Restart the headset to turn root off, " +
                                        "then run root again next boot. You can turn app root off in Settings while root is live.",
                                    color = pal.muted,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp
                                )
                            } else {
                                val stopping = temp.st == TempRoot.St.STOPPING
                                val starting = tempBusy || temp.st == TempRoot.St.STARTING || stopping
                                BigAction(
                                    if (stopping) "Turning off app root..." else if (starting) "Turning on app root..." else "Turn on app root",
                                    BigKind.PRIMARY,
                                    Modifier.fillMaxWidth(),
                                    enabled = !starting
                                ) { setTemp(true) }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "App root lets Goldeneyes add mods, hide root and stop updates without another pop-up. It stays on until restart.",
                                    color = pal.muted,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp
                                )
                                if (TempRoot.hasSession() && !starting) {
                                    Spacer(Modifier.height(8.dp))
                                    Pill("turn off app root", false) { setTemp(false) }
                                }
                            }
                        }
                        !link.connected -> {
                            BigAction("Pair wireless debugging", BigKind.PRIMARY, Modifier.fillMaxWidth()) { onOpenLink() }
                            Spacer(Modifier.height(8.dp))
                            Pill("Open Android settings", false) {
                                val res = openAndroidSettings(ctx)
                                if (res.isNotEmpty()) sayRoot(res, true)
                            }
                        }
                        busy || c == null || !checkLinked -> {
                            BigAction("Checking...", BigKind.PRIMARY, Modifier.fillMaxWidth(), enabled = false) {}
                        }
                        ready -> {
                            if (armed) {
                                BigAction("Tap again to start root", BigKind.PRIMARY, Modifier.fillMaxWidth()) {
                                    armed = false
                                    note = ""
                                    if (check?.linked == false) {
                                        sayRoot("wireless debugging is not linked", true)
                                    } else {
                                        if (Build.VERSION.SDK_INT >= 33) {
                                            runCatching { notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
                                        }
                                        RootTool.start(ctx)
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "Close other apps before you start. This uses this restart's only try. Keep the headset awake while it runs.",
                                    color = pal.gold,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            } else {
                                BigAction("Start temporary root", BigKind.PRIMARY, Modifier.fillMaxWidth()) {
                                    armed = true
                                    sayRoot("This uses this restart's only try. Tap again to start.", false)
                                    if (check?.ok != true) {
                                        scope.launch { check = RootTool.inspect(ctx) }
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "You tap twice so root never starts by accident. Nothing is flashed, and nothing stays after a restart.",
                                    color = pal.muted,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                        else -> {
                            BigAction(
                                if (busy) "Checking..." else "Check again",
                                BigKind.PRIMARY,
                                Modifier.fillMaxWidth(),
                                enabled = !busy
                            ) { runCheck() }
                        }
                    }
                }

                if (note.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        note,
                        color = if (noteBad) pal.bad else pal.gold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 16.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        // setup steps (until rooted)
        if (!rooted && !working) {
            val done1 = link.connected
            val done2 = done1 && !busy && checkLinked && c != null && (c.ok || c.rooted)
            RCard {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Setup", color = pal.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text("${(if (done1) 1 else 0) + (if (done2) 1 else 0)} of 3", color = pal.muted, fontSize = 11.sp)
                    }
                    Spacer(Modifier.height(6.dp))
                    StepRow(
                        1, "Connect headset",
                        if (done1) "Wireless debugging is connected." else "Not linked. Tap the chain link icon at the top to pair.",
                        when { done1 -> 2; else -> 1 }
                    ) {
                        if (!done1) {
                            Spacer(Modifier.height(6.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Pill("Open wireless debugging", false) { onOpenLink() }
                                Pill("Open Android settings", false) {
                                    val res = openAndroidSettings(ctx)
                                    if (res.isNotEmpty()) sayRoot(res, true)
                                }
                            }
                        }
                    }
                    StepRow(
                        2, "Check headset",
                        when {
                            !done1 -> "Waits for step 1."
                            busy || c == null || !checkLinked -> "Reading your headset..."
                            c.rooted -> "This headset is already rooted."
                            c.ok -> "Everything passed."
                            else -> "Needs attention — see the message above."
                        },
                        when { done2 -> 2; done1 -> 1; else -> 0 }
                    ) {
                        if (done1) {
                            Spacer(Modifier.height(6.dp))
                            if (busy) Tag("checking...", pal.gold, true)
                            else Pill("check again", false) { runCheck() }
                        }
                    }
                    StepRow(
                        3, "Start temporary root",
                        when {
                            rooted -> "Done."
                            blockedByApp -> "Close other apps first."
                            ready -> "Ready. Use the start button above."
                            usedTry -> "Restart the headset for a new try."
                            !done1 -> "Waits for step 1."
                            !done2 -> "Waits for the check."
                            else -> "Fix the check result above first."
                        },
                        when { rooted -> 2; ready -> 1; else -> 0 }
                    ) {}
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        // headset check results in plain words
        if (!working && c?.linked == true) {
            val supportedOk = c.rooted || (c.supported && c.vendorOk)
            val buildOk = c.rooted || c.buildOk
            val kernelOk = c.rooted || c.kernelOk
            val bootOk = c.rooted || c.bootDone
            val powerOk = c.batteryLevel >= 0 && c.batteryTempC >= 0.0 && c.batteryOk && c.thermalOk
            RCard {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Headset check", color = pal.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (busy) Tag("checking...", pal.gold, true)
                        else Pill("check again", false) { runCheck() }
                    }
                    Spacer(Modifier.height(6.dp))
                    StatusRow(
                        "Headset",
                        if (supportedOk) "Supported" else "Not supported",
                        supportedOk,
                        listOf(c.deviceLabel, c.model).filter { it.isNotBlank() }.joinToString("  ·  ")
                    )
                    StatusRow(
                        "Software",
                        if (buildOk) "Supported build" else "Not a supported build",
                        buildOk,
                        c.build
                    )
                    StatusRow(
                        "Core version",
                        if (kernelOk) "Supported" else "Does not match this build",
                        kernelOk,
                        if (c.kernelOk || c.rooted) c.kernel else "Needs ${c.kernelNeed.ifBlank { "a supported core version" }}"
                    )
                    val batteryText = when {
                        c.batteryLevel < 0 -> "Could not read"
                        c.batteryOk -> "${c.batteryLevel}% — good"
                        else -> "${c.batteryLevel}% — charge to ${RootTool.MIN_BATTERY}%"
                    }
                    val heatText = if (c.batteryTempC < 0.0) "Could not read" else {
                        val t = String.format(Locale.US, "%.1f°C", c.batteryTempC)
                        if (c.thermalOk) "$t — good" else "$t — cool below ${RootTool.MAX_TEMP_C}°C"
                    }
                    StatusRow("Battery", batteryText, c.batteryLevel >= 0 && c.batteryOk)
                    StatusRow("Heat", heatText, c.batteryTempC >= 0.0 && c.thermalOk)
                    if (!powerOk && c.batteryLevel >= 0 && c.batteryTempC >= 0.0) {
                        Text("Keep the headset awake, then check again.", color = pal.muted, fontSize = 10.sp, modifier = Modifier.padding(start = 88.dp))
                    }
                    StatusRow(
                        "Startup",
                        if (bootOk) "Ready" else "Still starting",
                        bootOk,
                        if (c.android.isNotBlank()) "Android ${c.android}" else ""
                    )
                    StatusRow(
                        "This restart",
                        when {
                            c.rooted || rooted -> "Already rooted"
                            c.bootUsed -> "Try already used"
                            else -> "One try available"
                        },
                        !c.bootUsed || c.rooted || rooted,
                        if (c.bootUsed && !c.rooted && !rooted) "Restart the headset for a new try" else ""
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        // keep updates off
        if (!working) {
            val updSt = upd.st
            val updColor = when (updSt) {
                QuestUpdate.St.OFF -> pal.good
                QuestUpdate.St.PARTIAL -> pal.gold
                QuestUpdate.St.NO_ACCESS -> pal.bad
                else -> pal.muted
            }
            val updTitle = when (updSt) {
                QuestUpdate.St.OFF -> "Updates are off"
                QuestUpdate.St.ON -> "Updates are on"
                QuestUpdate.St.PARTIAL -> "Updates are partly off"
                QuestUpdate.St.NO_ACCESS -> "Update state is locked"
                else -> "Update state unknown"
            }
            val updBody = when (updSt) {
                QuestUpdate.St.OFF -> "Quest OS updates are off. Your headset stays on this supported build."
                QuestUpdate.St.ON -> "Turn updates off before rooting so an update cannot remove support."
                QuestUpdate.St.PARTIAL -> "The setting is off but the update service is still on. Turn updates off again to finish."
                QuestUpdate.St.NO_ACCESS -> "Connect your headset first (tap the chain link icon), or turn on app root, then refresh."
                else -> "Tap refresh to read the update state."
            }
            RCard {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(updColor.copy(alpha = 0.13f))
                                .border(1.dp, updColor.copy(alpha = 0.4f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) { Ic(Ic.SHIELD, updColor, 17.dp) }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Keep updates off", color = pal.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text(updTitle, color = updColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(6.dp))
                        Pill(if (updBusy) "working..." else "refresh", false) { refreshUpdates() }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(updBody, color = pal.muted, fontSize = 11.sp, lineHeight = 16.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Uses app root or the wireless connection. You can turn updates back on at any time.",
                        color = pal.muted,
                        fontSize = 10.sp
                    )
                    if (updSt == QuestUpdate.St.ON || updSt == QuestUpdate.St.PARTIAL) {
                        Spacer(Modifier.height(8.dp))
                        BigAction(
                            when {
                                updBusy -> "Working..."
                                updArmed -> "Tap again to turn off"
                                else -> "Turn off auto update"
                            },
                            BigKind.GOLD,
                            Modifier.fillMaxWidth(),
                            enabled = !updBusy
                        ) {
                            if (!updArmed) {
                                updArmed = true
                            } else {
                                setUpdates(false)
                            }
                        }
                    } else if (updSt == QuestUpdate.St.OFF) {
                        Spacer(Modifier.height(8.dp))
                        Pill(if (updBusy) "working..." else "allow updates", false) { setUpdates(true) }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        // stock game guard
        if (!working) {
            val guardedName = stockGuard.label.ifBlank { stockGuard.pkg }.ifBlank { "Game" }
            val guardLine = when {
                !stockGuardOn -> "Protection is off."
                !rooted -> "Turns on by itself when root is ready."
                stockGuard.guarded -> "$guardedName is protected" +
                    if (stockGuard.mode == "spawn") " — hiding loaded before the game started."
                    else " — hiding is on for the running game."
                else -> when (stockGuard.note) {
                    "", "watching for Gilla", "watching for stock games" -> "Watching for Gilla to start."
                    "waiting for root" -> "Waiting for root."
                    "A mod is running. Protection waits until it stops." -> "A mod is running. Protection waits until it stops."
                    else -> stockGuard.note
                }
            }
            RCard {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background((if (stockGuardOn) pal.gold else pal.muted).copy(alpha = 0.13f))
                                .border(1.dp, (if (stockGuardOn) pal.gold else pal.muted).copy(alpha = 0.4f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) { Ic(Ic.GHOST, if (stockGuardOn) pal.gold else pal.muted, 17.dp) }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Hide root from Gilla", color = pal.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text(
                                guardLine,
                                color = if (stockGuard.guarded) pal.good else pal.muted,
                                fontSize = 11.sp,
                                fontWeight = if (stockGuard.guarded) FontWeight.Bold else FontWeight.Normal,
                                lineHeight = 15.sp
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Pill(if (stockGuardOn) "on" else "off", stockGuardOn) {
                            StockGuard.setEnabled(ctx, !stockGuardOn)
                            sayRoot(if (!stockGuardOn) "Gilla protection is on." else "Gilla protection is off.", false)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "When Gilla opens, Goldeneyes turns on the hiding guard without closing or restarting the game. " +
                            "The guard stays on Gilla while the game runs. Other games are not touched, so adding mods and opening other games still works. " +
                            "Use Start a game protected to open another game with hiding already on before it checks for root. " +
                            "It loads hiding only, never mods.",
                        color = pal.muted,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                    if (stockGuardOn && rooted) {
                        Spacer(Modifier.height(8.dp))
                        BigAction(
                            if (guardPick) "Hide game list" else "Start a game protected",
                            BigKind.GOLD,
                            Modifier.fillMaxWidth()
                        ) {
                            guardPick = !guardPick
                            if (guardPick) {
                                guardApps = null
                                scope.launch {
                                    guardApps = withContext(Dispatchers.IO) {
                                        runCatching { listGuardApps(ctx) }.getOrDefault(emptyList())
                                    }
                                }
                            }
                        }
                        AnimatedVisibility(
                            visible = guardPick,
                            enter = fadeIn(tween(160)) + expandVertically(tween(200)),
                            exit = fadeOut(tween(120)) + shrinkVertically(tween(160))
                        ) {
                            Column {
                                Spacer(Modifier.height(8.dp))
                                val list = guardApps
                                when {
                                    list == null -> Text("Looking for games...", color = pal.muted, fontSize = 11.sp)
                                    list.isEmpty() -> Text("No games found on this headset.", color = pal.muted, fontSize = 11.sp)
                                    else -> FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        list.forEach { t ->
                                            Pill(t.label, false) {
                                                scope.launch {
                                                    val msg = runCatching { StockGuard.launchGuarded(ctx, t) }
                                                        .getOrElse { it.message ?: "Could not start the game." }
                                                    val ok = msg.contains("is starting with the hiding guard on")
                                                    if (ok) guardPick = false
                                                    sayRoot(if (ok) "${t.label} is starting with root hidden." else msg, !ok)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        // last root run
        val lastRoot = (rootLast ?: savedLast)?.takeIf {
            it.kind == "root" && (info.st == RootTool.St.IDLE || info.st == RootTool.St.READY ||
                info.st == RootTool.St.WAIT || info.st == RootTool.St.UNSUPPORTED)
        }
        if (lastRoot != null) {
            RCard {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (lastRoot.ok) pal.good else pal.bad))
                        Spacer(Modifier.width(8.dp))
                        Text("Last root run", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(LastRun.ago(System.currentTimeMillis(), lastRoot.at), color = pal.muted, fontSize = 10.sp)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (lastRoot.ok) "Root came up" else lastRoot.title.ifBlank { "Root did not come up" },
                        color = if (lastRoot.ok) pal.good else pal.bad,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (lastRoot.msg.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(lastRoot.msg, color = pal.muted, fontSize = 11.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        // details for advanced users
        RCard {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Details for advanced users", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text("Build rules, raw values, safety notes and status copy.", color = pal.muted, fontSize = 10.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Pill(if (showDetails) "hide" else "show", showDetails) { showDetails = !showDetails }
                }
                AnimatedVisibility(
                    visible = showDetails,
                    enter = fadeIn(tween(160)) + expandVertically(tween(200)),
                    exit = fadeOut(tween(120)) + shrinkVertically(tween(160))
                ) {
                    Column {
                        Spacer(Modifier.height(10.dp))
                        Text("Build rules", color = pal.gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "Quest 3 (also called eureka) on build 53145330037100520 and Quest 3S (panther) on build 4183210024500610 use " +
                                "the ReLapse method (its file is called one.sh) with core version 5.10.252. Quest 2 (hollywood) uses the Kugel " +
                                "method on the builds listed here, up to ${RootTool.Q2_MAX_BUILD}, with core version 4.19.325. The headset must be " +
                                "a Meta headset on one of these builds with the matched core version. Any other headset, build or core " +
                                "version is refused on purpose. Every run also needs battery at least ${RootTool.MIN_BATTERY}%, heat below " +
                                "${RootTool.MAX_TEMP_C}°C, a finished start-up, and it must not have used its one try since the last restart. " +
                                "Turning updates off helps only when the headset is already on a supported build.",
                            color = pal.muted,
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("Your headset right now", color = pal.gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(3.dp))
                        val raw = if (c?.linked == true) {
                            "device=${c.device}  model=${c.model}\n" +
                                "build=${c.build}\n" +
                                "kernel=${c.kernel}\n" +
                                "android=${c.android}  boot=${c.bootId}\n" +
                                "battery=${c.batteryLevel}%  heat=${String.format(Locale.US, "%.1f", c.batteryTempC)}°C\n" +
                                "rooted=${c.rooted}  ok=${c.ok}  why=${c.why}\n" +
                                "appRoot=${temp.st.name.lowercase()}" + (if (temp.source.isNotBlank()) " via ${temp.source}" else "") + "\n" +
                                "updates=${upd.st.name.lowercase()}  (${upd.detail.ifBlank { upd.text }})"
                        } else {
                            "Not connected. appRoot=${temp.st.name.lowercase()}"
                        }
                        Text(raw, color = pal.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, lineHeight = 15.sp)
                        if (info.tail.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text("Last run lines", color = pal.gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(3.dp))
                            Text(info.tail.joinToString("\n"), color = pal.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                        Spacer(Modifier.height(8.dp))
                        Pill("copy status", false) { copyStatus() }
                        Spacer(Modifier.height(10.dp))
                        Text("Safety", color = pal.gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "Temporary root lives in memory until the headset restarts. Nothing is installed permanently (flashed), and no system files are written. " +
                                "Each restart allows one root try. If a try fails, restart the headset before you try again. " +
                                "Never press Install or Flash in a Magisk app (a root tool for other Android devices) and never add Magisk modules. " +
                                "Close other apps before you start root, so the root method cannot close or crash an open app. " +
                                "The root method can still crash the headset. A crash only needs a restart. " +
                                "On Quest 3 and 3S the method checks its files are not damaged after it unpacks them. On Quest 2 the Kugel helper " +
                                "stays in memory until restart and is never closed.",
                            color = pal.muted,
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(26.dp))
    }
}

// ------------------------------------------------------------------ root bits

private enum class BigKind { PRIMARY, GOLD, SECONDARY, DANGER }

@Composable
private fun BigAction(
    text: String,
    kind: BigKind,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val pal = LocalPal.current
    val bg = when {
        !enabled -> pal.panel
        kind == BigKind.PRIMARY -> pal.gold
        kind == BigKind.GOLD -> pal.gold.copy(alpha = 0.10f)
        kind == BigKind.DANGER -> pal.bad.copy(alpha = 0.10f)
        else -> pal.panel
    }
    val edge = when {
        !enabled -> pal.line
        kind == BigKind.PRIMARY -> pal.gold
        kind == BigKind.GOLD -> pal.gold.copy(alpha = 0.65f)
        kind == BigKind.DANGER -> pal.bad
        else -> pal.line
    }
    val ink = when {
        !enabled -> pal.muted
        kind == BigKind.PRIMARY -> Color(0xFF15120D)
        kind == BigKind.GOLD -> pal.gold
        kind == BigKind.DANGER -> pal.bad
        else -> pal.ink
    }
    val sound = when {
        !enabled -> SoundKind.CLICK
        kind == BigKind.DANGER -> SoundKind.BAD
        else -> SoundKind.OK
    }
    Box(
        modifier
            .height(46.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(bg)
            .border(1.dp, edge, RoundedCornerShape(13.dp))
            .tap(sound) { if (enabled) onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Tag(text: String, color: Color, active: Boolean) {
    val pal = LocalPal.current
    val edge by animateColorAsState(if (active) color.copy(alpha = 0.45f) else pal.line, tween(180), label = "tagedge")
    val ink by animateColorAsState(if (active) color else pal.muted, tween(180), label = "tagink")
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) color.copy(alpha = 0.12f) else pal.panel)
            .border(1.dp, edge, RoundedCornerShape(8.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        Text(text, color = ink, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun StepRow(
    number: Int,
    title: String,
    detail: String,
    state: Int,
    action: @Composable () -> Unit
) {
    val pal = LocalPal.current
    val done = state == 2
    val now = state == 1
    val tint = if (done) pal.good else if (now) pal.gold else pal.muted
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(if (now || done) tint.copy(alpha = 0.15f) else pal.panel)
                .border(1.dp, tint.copy(alpha = if (now || done) 0.6f else 0.35f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(if (done) "✓" else "$number", color = tint, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = if (state == 0) pal.muted else pal.ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Text(detail, color = pal.muted, fontSize = 11.sp, lineHeight = 15.sp)
            action()
        }
    }
}

@Composable
private fun StatusRow(label: String, value: String, ok: Boolean, sub: String = "") {
    val pal = LocalPal.current
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
        Text(label, color = pal.muted, fontSize = 12.sp, modifier = Modifier.width(88.dp).padding(top = 1.dp))
        Column(Modifier.weight(1f)) {
            Text(value, color = if (ok) pal.good else pal.bad, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            if (sub.isNotBlank()) Text(sub, color = pal.muted, fontSize = 10.sp, lineHeight = 14.sp)
        }
        Spacer(Modifier.width(6.dp))
        Box(Modifier.padding(top = 4.dp).size(7.dp).clip(CircleShape).background(if (ok) pal.good else pal.bad))
    }
}

@Composable
private fun RCard(content: @Composable () -> Unit) {
    val pal = LocalPal.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(pal.panel)
            .border(1.dp, pal.line, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) { content() }
}

/**
 * Turns Quest OS (Horizon OS) auto update off and on through the app's root,
 * temp root or linked wireless debugging shell.
 *
 * Off: disables the com.oculus.updater package with pm disable-user and sets
 * the Android global flag ota_disable_automatic_update to 1. The Quest
 * settings toggle alone can be ignored, so the package disable is the part
 * that stops updates. On: enables the package again and clears the flag.
 */
object QuestUpdate {
    enum class St { UNKNOWN, ON, OFF, PARTIAL, NO_ACCESS }
    data class Info(val st: St = St.UNKNOWN, val text: String = "", val detail: String = "")

    val state = MutableStateFlow(Info(St.UNKNOWN, "tap refresh to read the update state", ""))

    private const val PKG = "com.oculus.updater"
    private const val STATUS =
        "/system/bin/pm list packages -d 2>/dev/null; echo ---; " +
            "/system/bin/settings get global ota_disable_automatic_update 2>&1"
    private const val OFF =
        "/system/bin/pm disable-user --user 0 $PKG 2>&1; " +
            "/system/bin/settings put global ota_disable_automatic_update 1 2>&1"
    private const val ON =
        "/system/bin/pm enable --user 0 $PKG 2>&1; " +
            "/system/bin/settings put global ota_disable_automatic_update 0 2>&1"
    private val gate = Mutex()

    private fun flagLabel(raw: String): String = when (raw) {
        "1" -> "off"
        "0" -> "on"
        "null" -> "not set"
        else -> "unknown"
    }

    internal fun parse(out: String): Info {
        val before = out.substringBefore("---")
        val after = out.substringAfter("---", "")
        val disabled = before.lines().any { it.trim() == "package:$PKG" }
        val raw = after.lines().map { it.trim() }.firstOrNull { it == "0" || it == "1" || it == "null" } ?: "unknown"
        val detail = when {
            disabled && raw == "1" -> "update service off, system update setting off"
            disabled -> "update service off, system update setting " + flagLabel(raw)
            raw == "1" -> "system update setting off"
            else -> "update service on, system update setting " + flagLabel(raw)
        }
        // When the system update setting is off, the Software update toggles in
        // Settings are off too. Do not warn that updates are only partly off
        // just because the updater package itself could not be disabled.
        return when {
            disabled || raw == "1" -> Info(St.OFF, "auto update is off", detail)
            raw == "0" || raw == "null" -> Info(St.ON, "auto update is on", detail)
            else -> Info(St.UNKNOWN, "could not read the update state", detail)
        }
    }

    private fun noAccess() = Info(
        St.NO_ACCESS,
        "needs root or wireless debugging",
        "Connect the headset first (tap the chain link icon), or turn on app root."
    )

    private fun errorLines(out: String): String = out.lines().map { it.trim() }.filter {
        it.contains("error", true) || it.contains("exception", true) || it.contains("denied", true) ||
            it.contains("not found", true) || it.contains("failure", true)
    }.take(2).joinToString("; ").take(140)

    private suspend fun shell(cmd: String): Root.Res? {
        var last: Root.Res? = null
        if (Root.ready()) {
            val r = runCatching { Root.exec(cmd, 25_000) }.getOrNull()
            if (r != null && r.code == 0) return r
            last = r
        }
        if (Wireless.live()) {
            val r = runCatching { Wireless.execResult(cmd) }.getOrNull()
            if (r != null) {
                val text = listOf(r.out, r.err).filter { it.isNotBlank() }.joinToString("\n").trim()
                val res = Root.Res(r.code, text)
                if (res.code == 0 || last == null) return res
                return Root.Res(res.code, (last.out + "\n" + res.out).trim())
            }
        }
        return last
    }

    private suspend fun refreshLocked(): Info {
        val r = shell(STATUS)
        val info = when {
            r == null -> noAccess()
            !r.out.contains("---") -> Info(
                St.NO_ACCESS,
                "could not read the update state",
                r.out.trim().take(140).ifBlank { "the shell returned no output" }
            )
            else -> parse(r.out)
        }
        state.value = info
        return info
    }

    suspend fun refresh(): Info = gate.withLock { refreshLocked() }

    suspend fun setEnabled(on: Boolean): Info = gate.withLock {
        val cur = state.value
        state.value = Info(cur.st, if (on) "turning auto update on..." else "turning auto update off...", cur.detail)
        val r = shell(if (on) ON else OFF)
        if (r == null) {
            val info = noAccess()
            state.value = info
            return@withLock info
        }
        val errs = errorLines(r.out)
        var info = refreshLocked()
        if (errs.isNotBlank()) {
            info = info.copy(detail = (info.detail + ". " + errs).trim().take(240))
            state.value = info
        }
        info
    }
}
