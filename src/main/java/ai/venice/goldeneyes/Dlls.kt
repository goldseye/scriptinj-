@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package ai.venice.goldeneyes

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun loadOrder(idx: Int): String {
    val n = idx + 1
    val suffix = when {
        n % 100 in 11..13 -> "th"
        n % 10 == 1 -> "st"
        n % 10 == 2 -> "nd"
        n % 10 == 3 -> "rd"
        else -> "th"
    }
    return "loads $n$suffix"
}

/**
 * The DLL mods screen. It loads dll mod files only: no game scripts are
 * attached here. Import .dll or .so native arm64 dll mods, pick the ones to
 * load at game start, and patch a game with them.
 */
@Composable
fun Dlls(
    picked: List<String>,
    onPicked: (List<String>) -> Unit,
    onSay: (String, Boolean) -> Unit,
    onPatch: () -> Unit,
    onBack: () -> Unit
) {
    val pal = LocalPal.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf(listOf<File>()) }
    var query by remember { mutableStateOf("") }
    var deleteArmed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(deleteArmed) {
        if (deleteArmed != null) {
            delay(3000)
            deleteArmed = null
        }
    }

    fun refresh() {
        val list = Mods.list(ctx)
        files = list
        val present = list.map { it.name }.toSet()
        val kept = picked.filter { it in present }
        if (kept != picked) onPicked(kept)
    }
    LaunchedEffect(Unit) { refresh() }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val res = withContext(Dispatchers.IO) { uris.map { Mods.importMod(ctx, it) } }
                refresh()
                var good = 0
                var bad = 0
                var first: String? = null
                var why: String? = null
                for ((name, err) in res) {
                    if (name != null) {
                        good++
                        if (first == null) first = name
                    } else {
                        bad++
                        if (why == null && err != null) why = err
                    }
                }
                val modWord = if (good == 1) "mod" else "mods"
                when {
                    good > 0 && bad == 0 -> onSay(if (good == 1) "imported $first" else "imported $good dll mods", true)
                    good > 0 -> onSay("imported $good $modWord, skipped $bad: ${why ?: "not a Quest mod"}", false)
                    else -> onSay(why ?: "the mod could not be imported", false)
                }
            }
        }
    }

    val trimmed = query.trim()
    val shown = files.filter { trimmed.isEmpty() || it.name.contains(trimmed, ignoreCase = true) }

    Column(Modifier.fillMaxSize()) {
        Head("DLL mods", onBack) {
            Row {
                if (picked.isNotEmpty()) {
                    Pill("clear", false) { onPicked(emptyList()) }
                    Spacer(Modifier.width(7.dp))
                }
                Pill("import dll", false) { importer.launch(arrayOf("*/*")) }
                Spacer(Modifier.width(7.dp))
                Pill("patch a game", picked.isNotEmpty()) { onPatch() }
            }
        }
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
            Text(
                "dll mods are extra mods that load when a patched game starts.\n\n" +
                    "1. tap import dll and pick mod files made for Quest (.dll or .so).\n" +
                    "2. tap each mod in the order it should load. the first pick loads first.\n" +
                    "3. tap patch a game and pick the game to make a patched copy.\n\n" +
                    "if one mod fails, the other mods still load. the app log (logcat) shows '[ge] dll loading', '[ge] dll loaded' or '[ge] dll failed' for each mod. " +
                    "Goldeneyes hides the mods from anti-cheat checks. " +
                    "this screen does not attach to a game that is already open, and mods made for PC games are skipped with a message.",
                color = pal.muted,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("dll mods", color = pal.muted, fontSize = 10.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, letterSpacing = 1.2.sp)
                Spacer(Modifier.width(8.dp))
                Text("${files.size} imported, ${picked.size} picked", color = pal.muted, fontSize = 10.sp)
            }
            Spacer(Modifier.height(6.dp))
            if (files.isNotEmpty()) {
                SearchField(query, "search dll mods", { query = it }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
            }
            if (files.isEmpty()) {
                Empty("no dll mods yet. tap import dll to add one.")
            } else if (shown.isEmpty()) {
                Empty("no dll mod matches \"$trimmed\"")
            } else {
                shown.forEach { f ->
                    val idx = picked.indexOf(f.name)
                    val on = idx >= 0
                    val len = f.length()
                    val size = when {
                        len >= 1024L * 1024L -> "%.1f MB".format(len / 1024.0 / 1024.0)
                        len >= 1024L -> "${len / 1024L} KB"
                        else -> "$len bytes"
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (on) pal.panel else Color.Transparent)
                                .border(1.dp, if (on) pal.gold else pal.line, RoundedCornerShape(12.dp))
                                .padding(11.dp)
                                .tap(SoundKind.TOGGLE) {
                                    onPicked(if (on) picked - f.name else picked + f.name)
                                    deleteArmed = null
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Ic(Ic.BOX, if (on) pal.gold else pal.muted, 16.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (on) "${idx + 1}. ${f.name}" else f.name,
                                    color = pal.ink,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    size + if (on) " - " + loadOrder(idx) else " - tap to pick",
                                    color = if (on) pal.gold else pal.muted,
                                    fontSize = 10.sp
                                )
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (deleteArmed == f.name) pal.bad else pal.panel)
                                .border(1.dp, pal.bad, RoundedCornerShape(9.dp))
                                .padding(horizontal = 9.dp, vertical = 10.dp)
                                .tap(SoundKind.BAD) {
                                    if (deleteArmed == f.name) {
                                        deleteArmed = null
                                        if (f.delete()) {
                                            refresh()
                                            onSay("deleted ${f.name}", true)
                                        } else {
                                            onSay("could not delete ${f.name}", false)
                                        }
                                    } else {
                                        deleteArmed = f.name
                                    }
                                }
                        ) {
                            Text(
                                if (deleteArmed == f.name) "confirm" else "delete",
                                color = if (deleteArmed == f.name) Color.White else pal.bad,
                                fontSize = 10.sp
                            )
                        }
                    }
                    Spacer(Modifier.height(7.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
