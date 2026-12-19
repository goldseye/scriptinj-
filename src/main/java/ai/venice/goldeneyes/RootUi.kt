@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package ai.venice.goldeneyes

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
 * Root page for Quest 2, Quest 3 and 3S. It explains the limits, checks the
 * headset, and starts the one allowed exploit run for this boot through [RootTool].
 */
@Composable
fun RootPage(onBack: () -> Unit, onOpenSettings: () -> Unit) {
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
    var guardPick by remember { mutableStateOf(false) }
    var guardApps by remember { mutableStateOf<List<Target>?>(null) }
    val link by Wireless.state.collectAsState()
    var check by remember { mutableStateOf(info.check) }
    var busy by remember { mutableStateOf(false) }
    var armed by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var noteBad by remember { mutableStateOf(false) }
    val working = info.st == RootTool.St.WORKING
    val rooted = root == Root.St.READY || temp.st == TempRoot.St.ACTIVE || check?.rooted == true
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val upd by QuestUpdate.state.collectAsState()
    var updBusy by remember { mutableStateOf(false) }
    var updArmed by remember { mutableStateOf(false) }
    var stopArmed by remember { mutableStateOf(false) }
    var savedLast by remember { mutableStateOf(LastRun.load(ctx)) }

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
    LaunchedEffect(link.connected) {
        if (link.connected) {
            // A rooted adb shell (ReLapse or an earlier run) becomes temp root
            // automatically, so the status card is right on the first open.
            runCatching { Root.check(ctx) }
            check = runCatching { RootTool.inspect(ctx) }.getOrNull() ?: check
        }
    }
    LaunchedEffect(info.check) { info.check?.let { check = it } }
    LaunchedEffect(rooted) { if (rooted) armed = false }
    LaunchedEffect(link.connected, rooted, temp.st) {
        runCatching { QuestUpdate.refresh() }
    }

    fun sayRoot(text: String, bad: Boolean) {
        note = text
        noteBad = bad
    }

    fun copyStatus() {
        val c = info.check
        val text = buildString {
            append(info.phase.ifBlank { info.st.name.lowercase() })
            if (info.detail.isNotBlank()) append(": ").append(info.detail)
            if (info.tail.isNotEmpty()) append("\n").append(info.tail.joinToString("\n"))
            if (c != null && c.linked) {
                append("\n").append("device=").append(c.device).append(" build=").append(c.build)
                append(" kernel=").append(c.kernel).append(" boot=").append(c.bootId)
                append(" battery=").append(c.batteryLevel).append("% tempC=").append(c.batteryTempC)
                append(" rooted=").append(c.rooted).append(" ok=").append(c.ok).append(" why=").append(c.why)
            }
            append("\nversion=").append(Build.VERSION.RELEASE).append(" sdk=").append(Build.VERSION.SDK_INT)
        }
        clip.setText(AnnotatedString(text))
        sayRoot("status copied", false)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill("‹ back", false, onClick = onBack)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("root headset", color = pal.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(
                    "temporary root for this boot on Quest 2, Quest 3 and Quest 3S. Quest 3 and 3S use the ReLapse one.sh script; Quest 2 uses the Kugel root exploit. " +
                        "the app runs them through this app's wireless debugging shell. nothing is flashed. Quest OS auto update off and on is on this page.",
                    color = pal.muted,
                    fontSize = 11.sp
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        // status
        RCard {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("wireless debugging", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(
                        if (link.connected) "linked" else "not linked",
                        color = if (link.connected) pal.good else pal.bad,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    if (link.connected) "the root run uses this link. keep it on." else "root needs wireless debugging: turn it on, pair with code, then connect.",
                    color = pal.muted,
                    fontSize = 10.sp
                )
                if (!link.connected) {
                    Spacer(Modifier.height(6.dp))
                    Pill("open settings to pair wireless debugging", false, onClick = onOpenSettings)
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("app root", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(
                        when {
                            temp.st == TempRoot.St.ACTIVE -> "ready until restart"
                            rooted -> "ready"
                            else -> Root.label()
                        },
                        color = if (rooted) pal.good else pal.muted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    when {
                        temp.st == TempRoot.St.ACTIVE ->
                            "temp root is on" + (if (temp.source.isNotBlank()) " via ${temp.source}" else "") + ". live attach works now."
                        root == Root.St.READY -> "root is ready"
                        check?.rooted == true -> "this boot is rooted. tap start temp root to let the app use it."
                        else -> "no root yet. temp root lasts only until a headset restart. after the root run, temp root starts by itself."
                    },
                    color = pal.muted,
                    fontSize = 10.sp
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        // check
        RCard {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("check my headset", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "reads the model, build, kernel, battery and heat over wireless debugging. this decides if the exploit will run.",
                            color = pal.muted,
                            fontSize = 10.sp
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Pill(if (busy) "checking..." else "check now", false) {
                        if (!busy && !working) {
                            busy = true
                            scope.launch {
                                try {
                                    runCatching { Root.check(ctx) }
                                    check = RootTool.inspect(ctx)
                                    if (check?.linked != true) sayRoot(check?.why ?: "not linked", true)
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    }
                }
                check?.let { c ->
                    Spacer(Modifier.height(8.dp))
                    if (!c.linked) {
                        Note(c.why.ifBlank { "wireless debugging is not linked." }, bad = true)
                    } else {
                        val bothPower = c.batteryLevel >= 0 && c.batteryTempC >= 0.0
                        val powerParts = ArrayList<String>()
                        if (c.batteryLevel >= 0) powerParts += "${c.batteryLevel}%"
                        if (c.batteryTempC >= 0.0) powerParts += String.format(Locale.US, "%.1f°C", c.batteryTempC)
                        val powerText = when {
                            !bothPower -> (if (powerParts.isEmpty()) "battery and heat" else powerParts.joinToString("  ·  ") + "  ·  part unknown") +
                                "  ·  could not be read, refused"
                            !c.batteryOk && !c.thermalOk -> powerParts.joinToString("  ·  ") + "  ·  charge to ${RootTool.MIN_BATTERY}% and cool below ${RootTool.MAX_TEMP_C}°C"
                            !c.batteryOk -> powerParts.joinToString("  ·  ") + "  ·  charge to at least ${RootTool.MIN_BATTERY}%"
                            !c.thermalOk -> powerParts.joinToString("  ·  ") + "  ·  let it cool below ${RootTool.MAX_TEMP_C}°C"
                            else -> powerParts.joinToString("  ·  ") + "  ·  ok"
                        }
                        CheckLine("device", c.deviceLabel + (if (c.model.isNotBlank()) "  ·  " + c.model else ""), (c.supported && c.vendorOk) || c.rooted)
                        CheckLine("build", c.build.ifBlank { "unknown" } + (if (c.wanted.isNotBlank() && !c.buildOk && !c.rooted) "  need " + c.wanted else ""), c.buildOk || c.rooted)
                        CheckLine("kernel", c.kernel.ifBlank { "unknown" } + when {
                            c.rooted || c.kernelOk -> if (c.kernelKnown) "  ·  known kernel" else ""
                            else -> "  ·  need " + c.kernelNeed.ifBlank { "a supported kernel" }
                        }, c.kernelOk || c.rooted)
                        CheckLine("android", "boot " + (if (c.bootDone) "finished" else "still going") + (if (c.android.isNotBlank()) "  ·  " + c.android else ""), c.bootDone || c.rooted)
                        CheckLine("power", powerText, bothPower && c.batteryOk && c.thermalOk)
                        CheckLine("this boot", if (c.bootUsed && !c.rooted) "attempt already used  ·  restart the headset" else if (c.rooted) "already rooted" else "attempt free", !c.bootUsed || c.rooted)
                        Spacer(Modifier.height(6.dp))
                        Note(c.why.ifBlank { if (c.ok) "ready" else "not ready" }, bad = !c.ok)
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        // action / progress
        RCard {
            Column {
                if (working) {
                    val secs = info.elapsed
                    Text(info.phase.ifBlank { "working" }, color = pal.gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "${secs / 60}m ${secs % 60}s  ·  " + info.detail,
                        color = pal.muted,
                        fontSize = 10.sp
                    )
                    if (info.battery >= 0 || info.tempC >= 0.0) {
                        Spacer(Modifier.height(3.dp))
                        val live = ArrayList<String>()
                        if (info.battery >= 0) live += "${info.battery}%"
                        if (info.tempC >= 0.0) live += String.format(Locale.US, "%.1f°C", info.tempC)
                        Text(
                            "power at start  ·  " + live.joinToString("  ·  "),
                            color = pal.muted,
                            fontSize = 10.sp
                        )
                    }
                    if (info.tail.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(info.tail.joinToString("\n"), color = pal.ink, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "keep the headset awake and let it finish. a notification keeps the run alive while you use other pages. " +
                            "do not swipe Goldeneyes away and do not start it again until the headset restarts.",
                        color = pal.muted,
                        fontSize = 10.sp
                    )
                    val canStop = !info.phase.startsWith("root is live") && !info.phase.startsWith("root is already live")
                    if (canStop) {
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Pill(
                                if (stopArmed) "tap again to stop" else "stop run",
                                stopArmed,
                                sound = SoundKind.BAD,
                                danger = true
                            ) {
                                if (!stopArmed) {
                                    stopArmed = true
                                } else {
                                    stopArmed = false
                                    if (RootTool.stop()) sayRoot("stopping the root run and cleaning up", false)
                                    else sayRoot("the root run already finished", true)
                                }
                            }
                        }
                        Spacer(Modifier.height(5.dp))
                        Text(
                            "stop uses up this boot's one try. on Quest 3 and 3S it kills the payload and cleans up; on Quest 2 it removes helper files and leaves the Kugel process alone so it is never killed while root may be live. restart the headset before you try root again.",
                            color = pal.muted,
                            fontSize = 10.sp
                        )
                    }
                } else {
                    when (info.st) {
                        RootTool.St.SUCCESS -> {
                            Note(info.detail, bad = false)
                            Spacer(Modifier.height(8.dp))
                        }
                        RootTool.St.FAILED, RootTool.St.UNSUPPORTED, RootTool.St.WAIT -> {
                            Note(info.detail.ifBlank { info.phase }, bad = info.st == RootTool.St.FAILED || info.st == RootTool.St.WAIT)
                            if (info.tail.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                Text(info.tail.joinToString("\n"), color = pal.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        else -> {}
                    }
                    if (note.isNotBlank()) {
                        Text(note, color = if (noteBad) pal.bad else pal.gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                    }
                    if (!rooted && (upd.st == QuestUpdate.St.ON || upd.st == QuestUpdate.St.PARTIAL)) {
                        Note("auto update is on. turn it off in the Quest OS auto update card below before you root, so the build cannot change under you.", bad = true)
                        Spacer(Modifier.height(6.dp))
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!rooted) {
                            val used = check?.linked == true && check?.bootUsed == true
                            Pill(
                                when {
                                    used -> "restart the headset to try again"
                                    armed -> "tap again to confirm and start"
                                    else -> "root this boot"
                                },
                                armed,
                                onClick = {
                                    if (working || rooted) return@Pill
                                    if (used) {
                                        sayRoot("this boot already used its one exploit try. restart the headset, then try again.", true)
                                        return@Pill
                                    }
                                    if (!link.connected) {
                                        sayRoot("pair wireless debugging first, then come back", true)
                                        return@Pill
                                    }
                                    if (!armed) {
                                        armed = true
                                        sayRoot("this spends the one exploit try for this boot. nothing is flashed. tap again to start.", false)
                                        if (check?.ok != true) {
                                            scope.launch { check = RootTool.inspect(ctx) }
                                        }
                                        return@Pill
                                    }
                                    armed = false
                                    note = ""
                                    if (check?.linked == false) {
                                        sayRoot("wireless debugging is not linked", true)
                                        return@Pill
                                    }
                                    if (Build.VERSION.SDK_INT >= 33) {
                                        runCatching { notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
                                    }
                                    RootTool.start(ctx)
                                }
                            )
                        }
                        if (rooted || TempRoot.hasSession()) {
                            if (TempRoot.hasSession()) {
                                Pill("stop temp root", false) {
                                    scope.launch {
                                        val msg = runCatching { TempRoot.stop(ctx) }.getOrElse { it.message ?: "temp root did not stop" }
                                        sayRoot(msg, TempRoot.active())
                                    }
                                }
                            } else if (rooted) {
                                Pill("start temp root", false) {
                                    scope.launch {
                                        val msg = runCatching { TempRoot.start(ctx) }.getOrElse { it.message ?: "temp root did not start" }
                                        if (!TempRoot.active()) runCatching { Root.check(ctx) }
                                        sayRoot(msg, !TempRoot.active())
                                    }
                                }
                            }
                        }
                        if (info.st != RootTool.St.IDLE && info.detail.isNotBlank()) {
                            Pill("copy status", false) { copyStatus() }
                        }
                    }
                }
            }
        }
        // Stock game guard: no patch, guard-only payload, no mod script injected.
        Spacer(Modifier.height(8.dp))
        RCard {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("stock game guard", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "guards stock games on any engine without a patched copy. a game launched from the headset is detected, restarted under Frida spawn, and the guarded copy loads before its first root check. if root comes up while a game is running, it attaches only the guard to that game and loads no mod script. use the button below for a start with no unguarded first launch.",
                            color = pal.muted,
                            fontSize = 10.sp
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Pill("stock guard: " + (if (stockGuardOn) "on" else "off"), stockGuardOn) {
                        StockGuard.setEnabled(ctx, !stockGuardOn)
                        if (!stockGuardOn) sayRoot("stock game guard is on", false)
                    }
                }
                Spacer(Modifier.height(6.dp))
                val guardedName = stockGuard.label.ifBlank { stockGuard.pkg }.ifBlank { "game" }
                val sgText = when {
                    !stockGuardOn -> "off. turn on to guard stock games as soon as root is ready."
                    !rooted -> "on. it starts when root is ready."
                    stockGuard.guarded -> "on. $guardedName is guarded" +
                        (if (stockGuard.pid.isNotBlank()) " (pid ${stockGuard.pid})" else "") +
                        (if (stockGuard.mode == "spawn") " under spawn, before its first check." else " while running. no mod script was injected.")
                    else -> "on. " + stockGuard.note
                }
                Text(sgText, color = if (stockGuard.guarded) pal.good else pal.muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                if (stockGuardOn && rooted) {
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Pill(if (guardPick) "hide games" else "launch a game under the guard only", false) {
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
                    }
                    if (guardPick) {
                        Spacer(Modifier.height(6.dp))
                        val list = guardApps
                        when {
                            list == null -> Text("scanning games...", color = pal.muted, fontSize = 10.sp)
                            list.isEmpty() -> Text("no games found", color = pal.muted, fontSize = 10.sp)
                            else -> FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                list.forEach { t ->
                                    Pill(t.label, false) {
                                        scope.launch {
                                            val msg = runCatching { StockGuard.launchGuarded(ctx, t) }
                                                .getOrElse { it.message ?: "launch failed" }
                                            sayRoot(msg, msg.contains("starting under the guard only"))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        val lastRoot = (rootLast ?: savedLast)?.takeIf {
            it.kind == "root" && (info.st == RootTool.St.IDLE || info.st == RootTool.St.READY ||
                info.st == RootTool.St.WAIT || info.st == RootTool.St.UNSUPPORTED)
        }
        if (lastRoot != null) {
            Spacer(Modifier.height(8.dp))
            RCard {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(if (lastRoot.ok) pal.good else pal.bad))
                        Spacer(Modifier.width(7.dp))
                        Text("last root run", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(LastRun.ago(System.currentTimeMillis(), lastRoot.at), color = pal.muted, fontSize = 10.sp)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (lastRoot.ok) "root came up" else lastRoot.title.ifBlank { "root did not come up" },
                        color = if (lastRoot.ok) pal.good else pal.bad,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (lastRoot.msg.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(lastRoot.msg, color = pal.muted, fontSize = 10.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // Quest OS auto update
        RCard {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Quest OS auto update", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            upd.text.ifBlank { "read the update state" },
                            color = when (upd.st) {
                                QuestUpdate.St.OFF -> pal.good
                                QuestUpdate.St.PARTIAL -> pal.gold
                                QuestUpdate.St.NO_ACCESS -> pal.bad
                                else -> pal.muted
                            },
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Pill(if (updBusy) "working..." else "refresh", false) {
                        if (!updBusy) {
                            updBusy = true
                            scope.launch {
                                try { runCatching { QuestUpdate.refresh() } } finally { updBusy = false }
                            }
                        }
                    }
                }
                if (upd.detail.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(upd.detail, color = pal.muted, fontSize = 10.sp)
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill(
                        when {
                            updBusy -> "working..."
                            updArmed -> "tap again to turn off"
                            else -> "turn off auto update"
                        },
                        upd.st == QuestUpdate.St.OFF || updArmed
                    ) {
                        if (!updBusy) {
                            if (!updArmed) {
                                updArmed = true
                            } else {
                                updArmed = false
                                updBusy = true
                                scope.launch {
                                    try { runCatching { QuestUpdate.setEnabled(false) } } finally { updBusy = false }
                                }
                            }
                        }
                    }
                    Pill(if (updBusy) "working..." else "turn on auto update", upd.st == QuestUpdate.St.ON) {
                        if (!updBusy) {
                            updArmed = false
                            updBusy = true
                            scope.launch {
                                try { runCatching { QuestUpdate.setEnabled(true) } } finally { updBusy = false }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    "turn off disables the Quest update service (com.oculus.updater) and sets the Android update setting off. " +
                        "it uses root, temp root or linked wireless debugging. turn on puts the service back and clears the setting. " +
                        "if the home menu has trouble after turning it off, tap turn on auto update, or from a PC run: " +
                        "adb shell pm enable --user 0 com.oculus.updater",
                    color = pal.muted,
                    fontSize = 10.sp
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        // how it works and limits
        RCard {
            Column {
                Text("will it work on my headset", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(3.dp))
                Text(
                    "Only these devices and builds are allowed:\n" +
                        "• Quest 3 (eureka): build 53145330037100520 on one of the known 5.10.252 kernels\n" +
                        "• Quest 3S (panther): build 4183210024500610 on one of the known 5.10.252 kernels: 5.10.252-g5f77d6a0d7d3, 5.10.252-g6deb404545b9, 5.10.252-g3da587732ff5\n" +
                        "• Quest 2 (hollywood): a build in the Kugel table, up to ${RootTool.Q2_MAX_BUILD}, with its matching 4.19.325 kernel\n" +
                        "• the maker must be Meta Quest\n" +
                        "• the battery must be at least ${RootTool.MIN_BATTERY}%, and the headset below ${RootTool.MAX_TEMP_C}°C\n\n" +
                        "Quest 3 and 3S use the ReLapse one.sh script. Quest 2 uses the Kugel root exploit. " +
                        "Any other maker, build or kernel is refused on purpose, so a wrong kernel is never touched. " +
                        "Turning off auto update helps only if the headset is already on a supported build. " +
                        "If it is on a build that is not covered, this tool will not run on it.\n\n" +
                        "Tap check my headset above to see your build. You can also check on a PC with: " +
                        "adb shell getprop ro.build.version.incremental",
                    color = pal.muted,
                    fontSize = 10.sp
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        RCard {
            Column {
                Text("steps and safety", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(3.dp))
                Text(
                    "1. Keep auto update OFF (use the Quest OS auto update card above). Do not install Horizon OS updates: a newer build patches this exploit. " +
                        "Do not update apps or accept system updates while you use this.\n" +
                        "2. Charge the headset to at least ${RootTool.MIN_BATTERY}% and keep it below ${RootTool.MAX_TEMP_C}°C. Keep it awake on your head or on a flat surface near Wi-Fi.\n" +
                        "3. Turn on developer mode and wireless debugging. In this app's settings, tap pair with code, " +
                        "keep the headset pair dialog open, type the six digit code and pair port, then connect (type the debug port or leave it blank).\n" +
                        "4. Come back here and tap check my headset. It must say ready to root this boot: the build, kernel, battery and heat must all pass.\n" +
                        "5. Tap root this boot, then tap again to confirm. On Quest 3 and Quest 3S the app runs the ReLapse one.sh root script, the same method as the ReLapse app. On Quest 2 it runs the Kugel root exploit. " +
                        "The kernel race on Quest 3 and 3S usually takes 1 to 3 minutes (worst case about 15 to 20). On Quest 2, Kugel can take a few seconds to a few minutes; the app waits up to 10 minutes. " +
                        "The screen may freeze and adb may disconnect for a moment: wait. " +
                        "Every check runs again right before launch. The app checks the runner hash before launch, and one.sh checks its payload hash after it unpacks it.\n" +
                        "6. One try per boot, saved in two places. If it fails, the boot is spent: restart the headset, re-check, and try again.\n" +
                        "7. When it says root ready, temp root starts by itself. Live attach and root features work until the headset restarts. " +
                        "After a restart, run root this boot again.\n" +
                        "8. Never press Install or Flash in any Magisk app and never add Magisk modules. " +
                        "This tool does not flash anything and does not write boot or system partitions. " +
                        "Root is temporary and lives only in memory until restart. No tool can promise zero risk: " +
                        "a kernel race can still crash the headset, but a crash only needs a restart.",
                    color = pal.muted,
                    fontSize = 10.sp
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun RCard(content: @Composable () -> Unit) {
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
private fun CheckLine(key: String, value: String, ok: Boolean) {
    val pal = LocalPal.current
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(key, color = pal.muted, fontSize = 10.sp, modifier = Modifier.width(70.dp))
        Text(
            value,
            color = if (ok) pal.good else pal.bad,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(1f)
        )
    }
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
        val detail = "update service " + (if (disabled) "disabled" else "enabled") + ", system update setting " + flagLabel(raw)
        return when {
            disabled -> Info(St.OFF, "auto update is off", detail)
            raw == "1" -> Info(St.PARTIAL, "update setting is off, update service still enabled", detail)
            raw == "0" || raw == "null" -> Info(St.ON, "auto update is on", detail)
            else -> Info(St.UNKNOWN, "could not read the update state", detail)
        }
    }

    private fun noAccess() = Info(
        St.NO_ACCESS,
        "needs root or wireless debugging",
        "root is not ready and wireless debugging is not linked. link wireless debugging in settings first."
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
