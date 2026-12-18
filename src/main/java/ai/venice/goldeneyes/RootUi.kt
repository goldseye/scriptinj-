@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package ai.venice.goldeneyes

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Root page for Quest 3 and 3S. It explains the limits, checks the headset,
 * and starts the one allowed exploit run for this boot through [RootTool].
 */
@Composable
fun RootPage(onBack: () -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val pal = LocalPal.current
    val scope = rememberCoroutineScope()
    val info by RootTool.state.collectAsState()
    val root by Root.status.collectAsState()
    val temp by TempRoot.state.collectAsState()
    val link by Wireless.state.collectAsState()
    var check by remember { mutableStateOf(info.check) }
    var busy by remember { mutableStateOf(false) }
    var armed by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var noteBad by remember { mutableStateOf(false) }
    val working = info.st == RootTool.St.WORKING
    val rooted = root == Root.St.READY || temp.st == TempRoot.St.ACTIVE || check?.rooted == true
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    LaunchedEffect(armed) {
        if (armed) {
            delay(7000)
            armed = false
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

    fun sayRoot(text: String, bad: Boolean) {
        note = text
        noteBad = bad
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill("‹ back", false, onClick = onBack)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("root headset", color = pal.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(
                    "temporary root for this boot on Quest 3 and Quest 3S. the same payload as ReLapse runs through " +
                        "this app's wireless debugging shell. nothing is flashed.",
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
                        else -> "no root yet. after the root run, temp root starts by itself."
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
                            "reads the model, build number and kernel over wireless debugging. this decides if the exploit will run.",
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
                        CheckLine("device", c.deviceLabel + (if (c.model.isNotBlank()) "  ·  " + c.model else ""), c.supported || c.rooted)
                        CheckLine("build", c.build.ifBlank { "unknown" } + (if (c.wanted.isNotBlank() && !c.buildOk && !c.rooted) "  need " + c.wanted else ""), c.buildOk || c.rooted)
                        CheckLine("kernel", c.kernel.ifBlank { "unknown" } + when {
                            c.rooted || !c.kernelOk -> ""
                            c.kernelKnown -> "  ·  known kernel"
                            else -> "  ·  same tree, dynamic slide only"
                        }, c.kernelOk || c.rooted)
                        CheckLine("android", "boot " + (if (c.bootDone) "finished" else "still going") + (if (c.android.isNotBlank()) "  ·  " + c.android else ""), c.bootDone || c.rooted)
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
                    if (info.tail.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(info.tail.joinToString("\n"), color = pal.ink, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "keep the headset awake and let it finish. a notification keeps the run alive while you use other pages. " +
                            "do not swipe Goldeneyes away and do not start it again until the headset restarts.",
                        color = pal.muted,
                        fontSize = 10.sp
                    )
                } else {
                    when (info.st) {
                        RootTool.St.SUCCESS -> {
                            Note(info.detail, bad = false)
                            Spacer(Modifier.height(8.dp))
                        }
                        RootTool.St.FAILED, RootTool.St.UNSUPPORTED -> {
                            Note(info.detail.ifBlank { info.phase }, bad = info.st == RootTool.St.FAILED)
                            if (info.tail.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                Text(info.tail.joinToString("\n"), color = pal.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        else -> {}
                    }
                    if (note.isNotBlank()) {
                        Text(note, color = if (noteBad) pal.bad else pal.gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Pill(
                            when {
                                armed -> "tap again to confirm and start"
                                info.st == RootTool.St.SUCCESS -> "root this boot again"
                                else -> "root this boot"
                            },
                            armed,
                            onClick = {
                                if (working) return@Pill
                                if (!link.connected) {
                                    sayRoot("pair wireless debugging first, then come back", true)
                                    return@Pill
                                }
                                if (!armed) {
                                    armed = true
                                    sayRoot("this spends the one exploit try for this boot. tap again to start.", false)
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
                        if (rooted) {
                            if (temp.st != TempRoot.St.ACTIVE) {
                                Pill("start temp root", false) {
                                    scope.launch {
                                        val msg = runCatching { TempRoot.start(ctx) }.getOrElse { it.message ?: "temp root did not start" }
                                        if (!TempRoot.active()) runCatching { Root.check(ctx) }
                                        sayRoot(msg, !TempRoot.active())
                                    }
                                }
                            } else {
                                Pill("stop temp root", false) {
                                    scope.launch {
                                        val msg = runCatching { TempRoot.stop(ctx) }.getOrElse { it.message ?: "temp root did not stop" }
                                        sayRoot(msg, TempRoot.active())
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        // how it works and limits
        RCard {
            Column {
                Text("will it work on my headset", color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(3.dp))
                Text(
                    "Only two exact builds are allowed:\n" +
                        "• Quest 3 (eureka): build 53145330037100520\n" +
                        "• Quest 3S (panther): build 4183210024500610\n" +
                        "• kernel must start with 5.10.252\n" +
                        "• known kernels: 5.10.252-g5f77d6a0d7d3, 5.10.252-g6deb404545b9, 5.10.252-g3da587732ff5. " +
                        "another 5.10.252 kernel is tried as a dynamic slide only and may fail\n\n" +
                        "Any other build or kernel is refused on purpose, so a wrong kernel is never touched. " +
                        "Turning off auto update helps only if the headset is already on one of those two builds. " +
                        "If it is on an older build, this tool will not run on it.\n\n" +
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
                    "1. Keep auto update OFF. Do not install Horizon OS updates: a newer build patches this exploit. " +
                        "Do not update apps or accept system updates while you use this.\n" +
                        "2. Charge the headset and keep it awake on your head or on a flat surface near Wi-Fi.\n" +
                        "3. Turn on developer mode and wireless debugging. In this app's settings, tap pair with code, " +
                        "keep the headset pair dialog open, type the six digit code and pair port, then connect (type the debug port or leave it blank).\n" +
                        "4. Come back here and tap check my headset. It must say ready to root this boot.\n" +
                        "5. Tap root this boot, then tap again to confirm. The kernel race usually takes 1 to 3 minutes " +
                        "(worst case about 15 to 20). The screen may freeze and adb may disconnect for a moment: wait.\n" +
                        "6. One try per boot. If it fails, the boot is spent: restart the headset, re-check, and try again.\n" +
                        "7. When it says root ready, temp root starts by itself. Live attach and root features work until the headset restarts. " +
                        "After a restart, run root this boot again.\n" +
                        "8. Never press Install or Flash in any Magisk app and never add Magisk modules. " +
                        "This tool does not write boot or system partitions, so it cannot soft-brick the bootloader by itself. " +
                        "Root is temporary and lives only in memory until restart.",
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
