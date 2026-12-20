package ai.venice.goldeneyes

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.provider.Settings
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

enum class AdbType { SECTION, INFO, PROP_TOGGLE, PROP_CHOICE, ACTION, MOD_TOGGLE, MOD_CHOICE }

data class AdbFeature(
    val id: String,
    val tab: Int,
    val title: String,
    val desc: String,
    val type: AdbType,
    val prop: String = "",
    val onVal: String = "1",
    val offVal: String = "0",
    val labels: List<String> = emptyList(),
    val values: List<String> = emptyList(),
    val def: Int = 0,
    val defOn: Boolean = false,
    val cmd: String = "",
    val inGame: Boolean = false,
    val key: Int = AdbInput.NONE
)

/**
 * Goldeneyes game menu (v3): a script menu that injects goldeneyes.js or
 * gtagmenu.js into a Unity game. The shell is only the transport.
 *
 * The old menu moved the player with the Oculus headlock prop. That locked
 * head tracking and threw the hands behind the view, so every movement mod
 * now runs in the game itself through the universal goldeneyes.js script.
 * Nothing here sets headlock. The app page, the optional overlay and the
 * in-game panel all drive the same feature set, and the shell only sets
 * display, vision and guardian props and writes the live config for the
 * script.
 *
 * Shell paths: root su, paired wireless debugging, or the localhost:5555 ADB
 * port opened by Ocular Migraine.
 */
object AdbMenu {
    private const val PREFS = "ge_adb_menu"
    private const val SHELL_PREFS = "ge_adb_shell"

    val TAB_NAMES = arrayOf("Movement", "Arms", "Players", "Stunts", "Display", "Settings")

    // ---- movement ids
    const val VEL_FLY = "vel_fly"; const val C_DIR = "c_dir"; const val C_SPEED = "c_speed"
    const val ORBIT = "orbit"; const val C_ORBIT = "c_orbit"
    const val TP_UP = "tp_up"; const val TP_FWD = "tp_fwd"; const val TP_WALL = "tp_wall"; const val C_TP = "c_tp"
    const val NOCLIP = "noclip"; const val GLIDE = "glide"; const val RESET_MOVE = "reset_move"
    // ---- arms ids
    const val LONG_ARMS = "long_arms"; const val C_ARM = "c_arm"; const val RESET_ARMS = "reset_arms"
    // ---- players ids
    const val PULL = "pull"; const val C_PULL = "c_pull"; const val PULL_ALL = "pull_all"
    // ---- stunt ids
    const val BACKFLIP = "backflip"; const val FRONTFLIP = "frontflip"
    const val CHAOS_SPIN = "chaos_spin"; const val C_SPIN = "c_spin"; const val RESET_ROT = "reset_rot"
    // ---- display/shell ids
    const val W_GUARDIAN = "w_guardian"; const val D_60 = "d_60"; const val D_60_SPLIT = "d_60_split"
    const val D_REC60 = "d_rec60"; const val D_RESET = "d_reset"
    const val D_REFRESH = "d_refresh"; const val D_SWAP = "d_swap"; const val D_CAPFPS = "d_capfps"
    const val D_CAPEYE = "d_capeye"; const val D_FULLRATE = "d_fullrate"
    const val D_TEXW = "d_texw"; const val D_TEXH = "d_texh"; const val D_FOV = "d_fov"
    const val D_LATELATCH = "d_latelatch"; const val D_GPU5 = "d_gpu5"
    const val D_PROX_OFF = "d_prox_off"; const val D_PROX_ON = "d_prox_on"
    const val W_WIREFRAME = "w_wireframe"; const val W_DEPTH = "w_depth"; const val W_NOMASK = "w_nomask"
    const val W_GRID = "w_grid"; const val W_BRIGHT = "w_bright"
    // ---- settings actions
    const val ST_OCULAR = "st_ocular"; const val ST_RECONNECT = "st_reconnect"
    const val ST_FIX_HEADLOCK = "st_fix_headlock"; const val ST_RESET_PROPS = "st_reset_props"
    const val ST_RESET_ALL = "st_reset_all"; const val ST_OVERLAY_OFF = "st_overlay_off"
    const val ST_ATTACH = "st_attach"

    private val DIR_LABELS = listOf("Right Hand", "Left Hand", "Head")
    private val DIR_VALUES = listOf("0", "1", "2")

    // Slider ranges. Each index is one step, so the app page can show a real
    // slider and the in-game panel can drag the same value.
    private fun rangeLabels(min: Double, max: Double, step: Double, unit: String, decimals: Int = 0): List<String> {
        val out = ArrayList<String>()
        var v = min
        while (v <= max + 1e-9) {
            val s = if (decimals == 0) Math.round(v).toString()
            else String.format(Locale.US, "%.${decimals}f", v).trimEnd('0').trimEnd('.')
            out.add(if (unit.isEmpty()) s else "$s $unit")
            v += step
        }
        return out
    }
    private fun rangeValues(min: Double, max: Double, step: Double): List<String> {
        val out = ArrayList<String>()
        var v = min
        while (v <= max + 1e-9) {
            out.add(if (Math.abs(v - Math.round(v)) < 1e-9) Math.round(v).toString() else v.toString())
            v += step
        }
        return out
    }
    private val SPEED_LABELS = rangeLabels(2.0, 40.0, 1.0, "m/s")
    private val SPEED_VALUES = rangeValues(2.0, 40.0, 1.0)
    private val ORBIT_LABELS = rangeLabels(1.0, 10.0, 0.5, "m", 1)
    private val ORBIT_VALUES = rangeValues(1.0, 10.0, 0.5)
    private val TP_LABELS = rangeLabels(1.0, 40.0, 1.0, "m")
    private val TP_VALUES = rangeValues(1.0, 40.0, 1.0)
    private val ARM_LABELS = rangeLabels(1.0, 5.0, 0.25, "x", 2)
    private val ARM_VALUES = rangeValues(1.0, 5.0, 0.25)
    private val PULL_LABELS = rangeLabels(2.0, 30.0, 1.0, "")
    private val PULL_VALUES = rangeValues(2.0, 30.0, 1.0)
    private val SPIN_LABELS = rangeLabels(90.0, 1080.0, 30.0, "deg/s")
    private val SPIN_VALUES = rangeValues(90.0, 1080.0, 30.0)
    private val BRIGHT_LABELS = listOf("Dark", "Normal", "Bright", "Blinding")
    private val BRIGHT_VALUES = listOf("0.6", "1.0", "1.7", "2.5")

    private const val HEADLOCK_OFF =
        "setprop debug.oculus.headlock.translation.x 0;setprop debug.oculus.headlock.translation.y 0;" +
            "setprop debug.oculus.headlock.translation.z 0;setprop debug.oculus.headlock.rotation.x 0;" +
            "setprop debug.oculus.headlock.rotation.y 0;setprop debug.oculus.headlock.rotation.z 0;" +
            "setprop debug.oculus.headlock 0"
    private const val SCALE_NEUTRAL =
        "setprop debug.oculus.ipd 0.0640;setprop debug.oculus.vertOffsetMeters 0.0000;setprop debug.oculus.horizOffsetMeters 0.0000"

    private fun sec(tab: Int, t: String) = AdbFeature("sec_${tab}_${t.take(8)}", tab, t, "", AdbType.SECTION)
    private fun modT(tab: Int, id: String, name: String, desc: String, key: Int) =
        AdbFeature(id, tab, name, desc, AdbType.MOD_TOGGLE, key = key)
    private fun modC(tab: Int, id: String, name: String, desc: String, labels: List<String>, values: List<String>, def: Int) =
        AdbFeature(id, tab, name, desc, AdbType.MOD_CHOICE, labels = labels, values = values, def = def)
    private fun gameAct(tab: Int, id: String, name: String, desc: String, key: Int = AdbInput.NONE) =
        AdbFeature(id, tab, name, desc, AdbType.ACTION, inGame = true, key = key)
    private fun shellAct(tab: Int, id: String, name: String, desc: String, cmd: String = "") =
        AdbFeature(id, tab, name, desc, AdbType.ACTION, cmd = cmd)
    private fun propOn(tab: Int, id: String, name: String, desc: String, prop: String) =
        AdbFeature(id, tab, name, desc, AdbType.PROP_TOGGLE, prop = prop)
    private fun propC(tab: Int, id: String, name: String, desc: String, prop: String, labels: List<String>, values: List<String>, def: Int) =
        AdbFeature(id, tab, name, desc, AdbType.PROP_CHOICE, prop = prop, labels = labels, values = values, def = def)
    private fun info(tab: Int, id: String, name: String) = AdbFeature(id, tab, name, "", AdbType.INFO)

    private fun movement(): List<AdbFeature> {
        val t = 0
        return listOf(
            sec(t, "FLIGHT"),
            modT(t, VEL_FLY, "Velocity Flight", "fly where the chosen controller points. In Gorilla Tag, use the Gorilla Tag menu: wrist fly moves your body instead, so your head stays free.", AdbInput.RT),
            modC(t, C_DIR, "Direction", "which hand steers your flight. head uses the camera.", DIR_LABELS, DIR_VALUES, 0),
            modC(t, C_SPEED, "Flight speed", "slider: how fast you fly.", SPEED_LABELS, SPEED_VALUES, 6),
            modT(t, ORBIT, "Orbit", "moves you in a circle around the spot where you turn it on. off in Gorilla Tag.", AdbInput.NONE),
            modC(t, C_ORBIT, "Orbit radius", "slider: how wide the circle is.", ORBIT_LABELS, ORBIT_VALUES, 3),
            sec(t, "TELEPORT"),
            gameAct(t, TP_UP, "Teleport Up", "moves you straight up by the teleport amount.", AdbInput.LT),
            gameAct(t, TP_FWD, "Teleport Forward", "moves you where you look by the teleport amount.", AdbInput.RG),
            gameAct(t, TP_WALL, "Teleport Through Walls", "moves you forward through walls by the teleport amount.", AdbInput.LG),
            modC(t, C_TP, "Teleport amount", "slider: distance for teleport up, forward and through walls.", TP_LABELS, TP_VALUES, 4),
            sec(t, "COLLISION"),
            modT(t, NOCLIP, "Noclip", "lets you walk through walls and objects.", AdbInput.NONE),
            modT(t, GLIDE, "Glide", "slows your fall when you drop. off while flying or noclip.", AdbInput.NONE),
            gameAct(t, RESET_MOVE, "Reset Movement", "stops glide, flight, orbit and noclip. also resets teleport changes.")
        )
    }

    private fun arms(): List<AdbFeature> {
        val t = 1
        return listOf(
            sec(t, "LONG ARMS"),
            modT(t, LONG_ARMS, "Long Arms", "stretches your arms so you can reach farther. In Gorilla Tag, use Long Arms in the Gorilla Tag menu instead.", AdbInput.NONE),
            modC(t, C_ARM, "Arm length", "slider: how far your hands reach.", ARM_LABELS, ARM_VALUES, 4),
            gameAct(t, RESET_ARMS, "Reset Arms", "puts arm length back to 1x and restores both hands."),
            info(t, "ar_i_note", "How it works")
        )
    }

    private fun players(): List<AdbFeature> {
        val t = 2
        return listOf(
            sec(t, "PULL MOD"),
            modT(t, PULL, "Pull Players", "pulls nearby players toward you while it is on. other players may snap back.", AdbInput.NONE),
            modC(t, C_PULL, "Pull strength", "slider: how hard players are pulled in.", PULL_LABELS, PULL_VALUES, 6),
            gameAct(t, PULL_ALL, "Pull Everyone Now", "pulls every nearby player toward you once.", AdbInput.Y),
            info(t, "pl_i_targets", "Players")
        )
    }

    private fun stunts(): List<AdbFeature> {
        val t = 3
        return listOf(
            sec(t, "FLIPS"),
            gameAct(t, BACKFLIP, "Backflip", "one smooth, fast backflip around your head.", AdbInput.X),
            gameAct(t, FRONTFLIP, "Frontflip", "one smooth, fast frontflip around your head.", AdbInput.B),
            sec(t, "SPIN"),
            modT(t, CHAOS_SPIN, "Chaos Spin", "spins you on all three axes at once, fast.", AdbInput.NONE),
            modC(t, C_SPIN, "Spin speed", "slider: degrees per second on each axis.", SPIN_LABELS, SPIN_VALUES, 9),
            gameAct(t, RESET_ROT, "Reset Rotation", "stops the spin and resets your rotation.")
        )
    }

    private fun display(): List<AdbFeature> {
        val t = 4
        return listOf(
            sec(t, "BOUNDARY"),
            propOn(t, W_GUARDIAN, "Disable Boundary Guardian", "pauses the guardian boundary in every game.", "debug.oculus.guardian_pause"),
            sec(t, "60 HZ (OCULAR MIGRAINE)"),
            shellAct(t, D_60, "60 Hz Display", "Ocular Migraine style: sets the display to 60 Hz. Quest 1 and Quest 2 support 60 Hz.",
                "setprop debug.oculus.refreshRate 60;setprop debug.oculus.swapInterval 1"),
            shellAct(t, D_60_SPLIT, "60 Hz Split (Swap x2)", "for Quest 3 and Pro that have no 60 Hz mode: runs 120 Hz and splits it in half to 60 with swap interval 2.",
                "setprop debug.oculus.refreshRate 120;setprop debug.oculus.swapInterval 2"),
            shellAct(t, D_REC60, "Record At 60 FPS", "Ocular Migraine recording style: 60 fps capture at full rate and swap interval 1.",
                "setprop debug.oculus.capture.fps 60;setprop debug.oculus.fullRateCapture 1;setprop debug.oculus.swapInterval 1"),
            shellAct(t, D_RESET, "Reset Display And Recording", "back to 72 Hz, swap interval 1, half rate capture.",
                "setprop debug.oculus.refreshRate 72;setprop debug.oculus.swapInterval 1;setprop debug.oculus.capture.fps 30;setprop debug.oculus.fullRateCapture 0"),
            modC(t, D_REFRESH, "Refresh rate", "manual display refresh rate prop.", listOf("72", "60", "80", "90", "120"), listOf("72", "60", "80", "90", "120"), 0),
            modC(t, D_SWAP, "Swap interval", "1 is full speed. 2 cuts the frame rate in half.", listOf("1", "2", "3"), listOf("1", "2", "3"), 0),
            modC(t, D_CAPFPS, "Recording FPS", "recorded video frame rate.", listOf("30", "60", "72", "90", "120"), listOf("30", "60", "72", "90", "120"), 0),
            modC(t, D_CAPEYE, "Recording eye", "which eye the recorder captures. Both is 3D.", listOf("Left", "Right", "Both 3D"), listOf("0", "1", "2"), 0),
            propOn(t, D_FULLRATE, "Full Rate Capture", "capture at the full refresh rate instead of half.", "debug.oculus.fullRateCapture"),
            sec(t, "VISION"),
            propOn(t, W_WIREFRAME, "Wireframe World", "see the map structure.", "debug.oculus.distortion.wireframe"),
            propOn(t, W_DEPTH, "Depth Vision", "depth buffer instead of colour.", "debug.oculus.showDepth"),
            propOn(t, W_NOMASK, "No Lens Mask", "full peripheral vision.", "debug.oculus.visibilitymask.disable"),
            propOn(t, W_GRID, "Angle Grid", "measuring grid over the world.", "debug.oculus.showTanAngleGrid"),
            propC(t, W_BRIGHT, "Brightness", "brighter scenes are easier to see.", "debug.oculus.colorScale", BRIGHT_LABELS, BRIGHT_VALUES, 1),
            sec(t, "PERFORMANCE"),
            propC(t, D_TEXW, "Render width", "per eye.", "debug.oculus.textureWidth", listOf("1024", "1440", "1832", "2064"), listOf("1024", "1440", "1832", "2064"), 2),
            propC(t, D_TEXH, "Render height", "per eye.", "debug.oculus.textureHeight", listOf("1024", "1440", "1920", "2096"), listOf("1024", "1440", "1920", "2096"), 2),
            propC(t, D_FOV, "Foveation", "blurs edges to save GPU.", "debug.oculus.foveation.level", listOf("Off", "Low", "Med", "High"), listOf("0", "1", "2", "3"), 0),
            propOn(t, D_LATELATCH, "Late Latch Pose", "lowest input lag.", "debug.oculus.twPoseLateLatch"),
            propOn(t, D_GPU5, "Allow GPU Level 5", "unlocks the top GPU step.", "debug.oculus.allowGPU5"),
            sec(t, "PROXIMITY"),
            shellAct(t, D_PROX_OFF, "Disable Proximity Sensor", "keeps the screen awake while the headset is off your head.",
                "am broadcast -a com.oculus.vrpowermanager.prox_close"),
            shellAct(t, D_PROX_ON, "Enable Proximity Sensor", "turns the normal proximity sensor back on.",
                "am broadcast -a com.oculus.vrpowermanager.automation_disable")
        )
    }

    private fun settings(): List<AdbFeature> {
        val t = 5
        return listOf(
            sec(t, "STATUS"),
            info(t, "st_i_conn", "Connection"),
            info(t, "st_i_ocular", "Ocular Migraine"),
            info(t, "st_i_game", "Game link"),
            info(t, "st_i_attach", "Game menu"),
            info(t, "st_i_config", "Config"),
            info(t, "st_i_count", "Features"),
            info(t, "st_i_build", "Build"),
            sec(t, "OCULAR MIGRAINE"),
            shellAct(t, ST_OCULAR, "Connect Ocular Migraine", "uses the connection that Ocular Migraine opens. Open Ocular Migraine, tap here, and accept the headset prompt once."),
            sec(t, "RESET"),
            shellAct(t, ST_FIX_HEADLOCK, "Fix Stuck Headlock", "clears old headlock and scale settings in case an old menu left your view locked."),
            shellAct(t, ST_RESET_PROPS, "Reset All Settings", "turns display, vision and boundary settings back to normal."),
            shellAct(t, ST_RESET_ALL, "Full Reset", "turns every switch off, resets settings, and sends a clean setup to the game."),
            sec(t, "CONNECTION"),
            shellAct(t, ST_RECONNECT, "Reconnect", "reconnects the root, wireless debugging, or Ocular Migraine link."),
            shellAct(t, ST_ATTACH, "Attach Menu Now", "adds the game menu to the running game now, even if root turned on after the game opened."),
            shellAct(t, ST_OVERLAY_OFF, "Turn Off Menu", "stops the Goldeneyes game menu and removes it from the game.")
        )
    }

    val TABS: List<List<AdbFeature>> by lazy { listOf(movement(), arms(), players(), stunts(), display(), settings()) }
    private val ALL: List<AdbFeature> by lazy { TABS.flatten() }
    private val byId: Map<String, AdbFeature> by lazy { ALL.associateBy { it.id } }
    val featureCount: Int by lazy { ALL.count { it.type != AdbType.SECTION && it.type != AdbType.INFO } }

    // ---- state
    @Volatile var enabled = false; private set
    private var appCtx: Context? = null
    private val prefRev = MutableStateFlow(0)
    val rev: StateFlow<Int> = prefRev
    val enabledFlow = MutableStateFlow(false)
    val overlayVisible = MutableStateFlow(false)
    val notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val badNotices = MutableSharedFlow<String>(extraBufferCapacity = 8)

    @Volatile private var lastGamePkg = ""
    @Volatile private var lastPushedJson = ""
    @Volatile private var lastPushedPkg = ""
    @Volatile private var configNote = ""
    @Volatile private var attachNote = ""
    @Volatile private var attachedPid = ""
    @Volatile private var attachedPkg = ""
    @Volatile private var attachTryAt = 0L
    @Volatile private var gameFg = false
    @Volatile private var lastSyncAt = 0L
    @Volatile private var rootSeenReady = false
    @Volatile private var preRootPid = ""
    @Volatile private var sawRootOff = false
    @Volatile private var shuttingDown = false
    private val syncing = AtomicBoolean(false)
    private val syncGate = Mutex()

    private fun prefs(c: Context?): android.content.SharedPreferences? {
        val x = c ?: return null
        return x.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
    private fun prefs() = prefs(appCtx)
    private fun bump() { prefRev.value = prefRev.value + 1 }
    fun notice(msg: String) { notices.tryEmit(msg) }
    fun noticeBad(msg: String) { badNotices.tryEmit(msg) }

    val openKey: Int get() = prefs()?.getInt("open_key", AdbInput.A) ?: AdbInput.A
    val autoAttach: Boolean get() = prefs()?.getBoolean("auto_attach", true) ?: true

    // ---- lifecycle

    @Synchronized
    fun restore(ctx: Context) {
        val c = ctx.applicationContext
        appCtx = c
        enabled = prefs(c)!!.getBoolean("enabled", false)
        enabledFlow.value = enabled
        AdbSh.listener = { st -> onShell(st.connected) }
        rootSeenReady = false
        preRootPid = ""
        sawRootOff = false
        bump()
    }

    /** Turns the menu on from the app page. */
    suspend fun enable(ctx: Context, ask: Boolean = true): Boolean {
        val c = ctx.applicationContext
        restore(c)
        prefs(c)!!.edit().putBoolean("enabled", true).apply()
        shuttingDown = false
        enabled = true
        enabledFlow.value = true
        bump()
        AdbMenuService.start(c)
        val ok = runCatching { AdbSh.connect(c, ask) }.getOrDefault(false)
        if (ok) {
            AdbSh.exec(HEADLOCK_OFF)
            kickSync()
        } else noticeBad(AdbSh.state.value.note)
        return ok
    }

    /** Clears the on state when the foreground service cannot start. */
    fun markServiceFailed(ctx: Context) {
        val c = ctx.applicationContext
        enabled = false
        enabledFlow.value = false
        shuttingDown = true
        prefs(c)?.edit()?.putBoolean("enabled", false)?.apply()
    }

    fun disable(ctx: Context) {
        val c = ctx.applicationContext
        restore(c)
        prefs(c)!!.edit().putBoolean("enabled", false).apply()
        enabledFlow.value = false
        enabled = false
        shuttingDown = true
        overlayVisible.value = false
        AdbMenuService.stop(c)
        val cleanup = synchronized(this) { cleanupAll() }
        val pkg = lastGamePkg
        // Flush the cleanup before the shell goes away so headlock, scale and
        // display props can never stay stuck on the headset. Ask the in-game
        // script to unload at the same time when a game was seen.
        Thread({
            // Let an in-flight config sync finish before the unload config goes out.
            runCatching { Thread.sleep(350) }
            if (pkg.isNotBlank() && AdbSh.state.value.connected) {
                runCatching { runBlocking { pushConfig(c, pkg, jsonWithUnload()) } }
            }
            AdbSh.shutdown(cleanup)
        }, "ge-adb-off").apply { isDaemon = true }.start()
        bump()
    }

    @Synchronized
    fun onShell(ok: Boolean) {
        // Only props the user actually set are re-sent on connect. Defaults are
        // never pushed, so a reconnect never resets refresh rate, recording or IPD.
        if (ok && enabled) {
            AdbSh.exec(HEADLOCK_OFF)
            reapplyProps()
            kickSync()
        }
        bump()
    }

    // ---- prefs helpers

    fun isOn(id: String): Boolean = prefs()?.getBoolean("m_$id", false) ?: false

    fun keyOf(f: AdbFeature): Int = prefs()?.getInt("k_${f.id}", f.key) ?: f.key

    fun propOn(f: AdbFeature): Boolean = prefs()?.getBoolean("p_${f.id}", f.defOn) ?: f.defOn

    fun propChoice(f: AdbFeature): Int = prefs()?.getInt("pc_${f.id}", f.def) ?: f.def

    fun choice(id: String, def: Int): Int {
        val f = byId[id] ?: return def
        return prefs()?.getInt("mc_$id", f.def) ?: f.def
    }

    fun setKey(f: AdbFeature, key: Int) {
        prefs()?.edit()?.putInt("k_${f.id}", key)?.apply()
        bump(); kickSync()
    }

    fun setOpenKey(key: Int) {
        prefs()?.edit()?.putInt("open_key", key)?.apply()
        bump(); kickSync()
    }

    fun setMod(f: AdbFeature, on: Boolean) = setModId(f.id, on)

    fun setModId(id: String, on: Boolean) {
        prefs()?.edit()?.putBoolean("m_$id", on)?.apply()
        bump(); kickSync()
    }

    fun setModChoice(f: AdbFeature, i: Int) {
        if (i < 0 || i >= f.labels.size) return
        prefs()?.edit()?.putInt("mc_${f.id}", i)?.apply()
        bump(); kickSync()
    }

    fun setProp(f: AdbFeature, on: Boolean) {
        prefs()?.edit()?.putBoolean("p_${f.id}", on)?.apply()
        AdbSh.exec("setprop ${f.prop} ${if (on) f.onVal else f.offVal}")
        bump()
    }

    fun setPropChoice(f: AdbFeature, i: Int) {
        if (i < 0 || i >= f.values.size) return
        prefs()?.edit()?.putInt("pc_${f.id}", i)?.apply()
        AdbSh.exec("setprop ${f.prop} ${f.values[i]}")
        bump()
    }

    private fun propCommands(defaults: Boolean, onlySet: Boolean = false): List<String> {
        val p = prefs()
        val cmds = ArrayList<String>()
        for (f in ALL) {
            when (f.type) {
                AdbType.PROP_TOGGLE -> if (!onlySet || p?.contains("p_${f.id}") == true) {
                    cmds.add("setprop ${f.prop} ${if (defaults) f.offVal else if (propOn(f)) f.onVal else f.offVal}")
                }
                AdbType.PROP_CHOICE -> if (!onlySet || p?.contains("pc_${f.id}") == true) {
                    val i = if (defaults) f.def else propChoice(f)
                    if (i in f.values.indices) cmds.add("setprop ${f.prop} ${f.values[i]}")
                }
                else -> {}
            }
        }
        return cmds
    }

    private fun reapplyProps() {
        if (!AdbSh.state.value.connected) return
        val cmds = propCommands(false, onlySet = true)
        if (cmds.isNotEmpty()) AdbSh.exec(cmds.joinToString(";"))
    }

    // ---- config for the in-game script

    private fun numChoice(f: AdbFeature): Double {
        val i = clampI(choice(f.id, f.def), f.values.size)
        return f.values.getOrNull(i)?.toDoubleOrNull() ?: 0.0
    }

    private fun buildJson(cmdId: String?, cmdSeq: Int, allOff: Boolean = false): String {
        val root = JSONObject()
        root.put("v", 1)
        root.put("game", lastGamePkg)
        root.put("open_key", openKey)
        val mods = JSONObject()
        val vals = JSONObject()
        val keys = JSONObject()
        for (f in ALL) {
            when (f.type) {
                AdbType.MOD_TOGGLE -> {
                    mods.put(f.id, if (allOff) false else isOn(f.id))
                    keys.put(f.id, keyOf(f))
                }
                AdbType.MOD_CHOICE -> {
                    vals.put(f.id, if (f.id == C_DIR) choice(f.id, f.def) else numChoice(f))
                    keys.put(f.id, keyOf(f))
                }
                AdbType.ACTION -> if (f.inGame) keys.put(f.id, keyOf(f))
                else -> {}
            }
        }
        root.put("mods", mods)
        root.put("vals", vals)
        root.put("keys", keys)
        if (cmdId != null) root.put("cmd", JSONObject().put("id", cmdId).put("n", cmdSeq))
        return root.toString()
    }

    fun configJson(): String {
        val p = prefs()
        val id = p?.getString("cmd_id", "") ?: ""
        val seq = p?.getInt("cmd_seq", 0) ?: 0
        return buildJson(id.ifBlank { null }, seq)
    }

    private fun jsonWithUnload(): String {
        val seq = (prefs()?.getInt("cmd_seq", 0) ?: 0) + 1
        return buildJson("unload", seq, allOff = true)
    }

    fun kickSync() {
        val c = appCtx ?: return
        if (shuttingDown || !enabled || !AdbSh.state.value.connected) return
        if (!syncing.compareAndSet(false, true)) return
        Thread({
            try { runBlocking { syncTick(c, true) } } catch (t: Throwable) {
            } finally { syncing.set(false) }
        }, "ge-adb-sync").apply { isDaemon = true }.start()
    }

    private suspend fun pushConfig(ctx: Context, pkg: String, json: String): Boolean {
        val path = "/sdcard/Android/data/$pkg/files/.ge-menu.json"
        val ok = AdbSh.writeRemote(path, json)
        if (ok) {
            lastPushedJson = json
            lastPushedPkg = pkg
            configNote = "sent " + SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        } else {
            configNote = "could not write to $pkg files"
        }
        return ok
    }

    /** Gorilla Tag and its modded copies. The game menu loads gtagmenu.js for these. */
    fun isGorillaTagPkg(pkg: String): Boolean {
        val p = pkg.lowercase(Locale.US)
        if (p.isBlank()) return false
        return p.contains("gorilla") || p.contains("gtag") || p.contains("anotheraxiom")
    }

    private fun assetScript(ctx: Context, name: String): String {
        val f = File(presetDir(ctx), name)
        if (f.isFile) runCatching { f.readText() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching { ctx.assets.open("presets/$name").use { it.readBytes().toString(Charsets.UTF_8) } }.getOrDefault("")
    }

    private fun goldScript(ctx: Context): String = assetScript(ctx, "goldeneyes.js")

    private fun gtagScript(ctx: Context): String = assetScript(ctx, "gtagmenu.js")

    private fun apkPath(ctx: Context, pkg: String): String = runCatching {
        ctx.packageManager.getApplicationInfo(pkg, 0).sourceDir ?: ""
    }.getOrDefault("")

    private fun excludedPkg(ctx: Context, pkg: String): Boolean {
        if (pkg == ctx.packageName) return true
        if (pkg == "android") return true
        val bad = listOf(
            "com.android.", "com.oculus.vrshell", "com.oculus.systemux", "com.oculus.shellenv",
            "com.oculus.os.", "com.oculus.panelapp", "com.oculus.store", "com.oculus.guardian",
            "com.oculus.assistant", "com.oculus.metacam", "com.oculus.unifiedtelemetry",
            "com.oculus.bodyapi", "com.oculus.ovrmonitormetricsservice"
        )
        return bad.any { pkg == it || pkg.startsWith(it) }
    }

    private suspend fun runningPidViaAdb(pkg: String): String {
        val out = runCatching { AdbSh.query("pidof '$pkg' 2>/dev/null || echo", 3000) }.getOrDefault("")
        return out.trim().split(Regex("\\s+"))
            .mapNotNull { it.toIntOrNull() }
            .minOrNull()?.toString() ?: ""
    }

    private suspend fun foregroundPackage(ctx: Context): String {
        val out = AdbSh.query(
            "dumpsys activity activities 2>/dev/null | grep -E 'mResumedActivity|topResumedActivity|ResumedActivity' | head -n 3; " +
                "dumpsys window 2>/dev/null | grep -E 'mCurrentFocus|mFocusedApp' | head -n 2",
            6000
        )
        if (out.isBlank()) return ""
        val re = Regex("([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)/")
        for (m in re.findAll(out)) {
            val pkg = m.groupValues[1]
            if (pkg.startsWith("android/") || excludedPkg(ctx, pkg)) continue
            return pkg
        }
        return ""
    }

    /** Runs on a timer while the menu is on: finds the game, sends config, auto attaches when root is up. */
    suspend fun syncTick(ctx: Context, force: Boolean = false) {
        if (!syncGate.tryLock()) return
        try { syncTickLocked(ctx, force) } finally { syncGate.unlock() }
    }

    private suspend fun syncTickLocked(ctx: Context, force: Boolean) {
        val c = ctx.applicationContext
        if (shuttingDown || !enabled || !AdbSh.state.value.connected) return
        val now = System.currentTimeMillis()
        if (!force && now - lastSyncAt < 1800) return
        lastSyncAt = now
        val fg = foregroundPackage(c)
        if (fg.isNotBlank()) {
            if (fg != lastGamePkg) {
                lastGamePkg = fg
                attachedPid = ""
                attachNote = ""
                configNote = ""
                // Clear stale headlock props again as soon as Gorilla Tag comes to the front.
                if (isGorillaTagPkg(fg)) runCatching { AdbSh.exec(HEADLOCK_OFF) }
            }
            gameFg = true
        } else {
            gameFg = false
        }
        val pkg = lastGamePkg
        if (pkg.isBlank() || excludedPkg(c, pkg)) return
        // Remember which game process was already alive without root, so root
        // coming up inside a running game never auto injects a script into it.
        if (!Root.ready()) {
            rootSeenReady = false
            sawRootOff = true
            val rp = runningPidViaAdb(pkg)
            if (rp.isNotBlank()) preRootPid = "$pkg:$rp"
        }
        // Gorilla Tag loads gtagmenu.js, which reads the same .ge-menu.json
        // (Velocity Flight -> WRIST FLY, Long Arms -> LONG ARMS, Noclip -> NOCLIP).
        val json = configJson()
        if (!shuttingDown && (json != lastPushedJson || pkg != lastPushedPkg)) {
            runCatching { pushConfig(c, pkg, json) }
        }
        if (gameFg && autoAttach) runCatching { autoAttach(c, pkg) }
    }

    private suspend fun autoAttach(ctx: Context, pkg: String, manual: Boolean = false) {
        if (!Root.ready()) runCatching { TempRoot.refresh(ctx) }
        val gt = isGorillaTagPkg(pkg)
        if (!Root.ready()) {
            rootSeenReady = false
            sawRootOff = true
            if (attachNote.isBlank()) attachNote = if (gt)
                "Auto menu needs root. For Gorilla Tag, turn root on so the Gorilla Tag menu can load, or build the game with this menu."
            else "Auto menu needs root. Build the game with the game menu, or tap Attach Menu Now."
            return
        }
        val pid = Runtime.pidOf(pkg)
        if (pid.isBlank()) {
            if (!rootSeenReady) {
                rootSeenReady = true
                preRootPid = ""
            }
            return
        }
        val key = "$pkg:$pid"
        if (!rootSeenReady) {
            rootSeenReady = true
            // Only treat the game as pre-existing when root was off before.
            if (preRootPid.isBlank() && sawRootOff) preRootPid = key
        }
        if (preRootPid == key) {
            // Root came up while this game was already running. Do not inject
            // a script into it; wait for a fresh launch or an explicit tap.
            attachNote = "Root turned on while $pkg was already open. Nothing was added; tap Attach Menu Now, or restart the game."
            return
        }
        if (preRootPid.isNotBlank()) preRootPid = ""
        if (pid == attachedPid && attachedPkg == pkg) {
            // Cleanup stops the injector when the game leaves the screen. When
            // the same game comes back, attach the menu again.
            if (Runtime.injectorPidForPid(pid).isNotBlank()) return
            attachedPid = ""
            attachedPkg = ""
            attachTryAt = 0
        }
        if (now() - attachTryAt < 15000) return
        if (patchedInstalled(ctx, pkg)) {
            if (attachNote.isBlank()) attachNote = if (gt)
                "This is a modded Gorilla Tag. Build it again with this menu to get the Gorilla Tag menu (wrist fly, long arms)."
            else "This is a modded copy. If it was built with goldeneyes.js, the menu loads inside it. If not, build it again with the game menu."
            return
        }
        attachTryAt = now()
        if (attachedPid.isNotBlank() && attachedPid != pid) {
            attachedPid = ""
            attachedPkg = ""
        }
        // Only games get the game menu. Injecting a script and the guard into a
        // normal app while it starts can make that app crash or fail to open.
        val ai = runCatching { ctx.packageManager.getApplicationInfo(pkg, 0) }.getOrNull()
        val appLabel = runCatching {
            if (ai != null) ctx.packageManager.getApplicationLabel(ai).toString() else ""
        }.getOrDefault("")
        val gtPkg = isGorillaTagPkg(pkg)
        val presetGame = gtPkg || gameModFor(ctx, pkg, appLabel) != null
        val isGame = presetGame || (ai != null && ai.category == ApplicationInfo.CATEGORY_GAME)
        if (!isGame) {
            attachedPid = ""
            attachedPkg = ""
            if (attachNote.isBlank()) attachNote = "$pkg is not a game, so the game menu was not attached"
            return
        }
        // Only games with a matching menu are attached automatically, so a normal
        // game launch is never injected while it starts. Manual attach still works
        // for any other game. Gilla is left to the stock guard.
        val autoOk = gtPkg || (presetGame && pkg != StockGuard.FORCE_SPAWN_PKG)
        if (!manual && !autoOk) {
            attachedPid = ""
            attachedPkg = ""
            if (attachNote.isBlank()) attachNote = "$pkg has no automatic menu; tap attach menu now to load the game menu"
            return
        }
        val maps = runCatching {
            Root.exec("grep -q libil2cpp.so /proc/$pid/maps && echo y || echo n").out.contains("y")
        }.getOrDefault(false)
        if (!maps) {
            attachNote = "waiting for $pkg to load Unity"
            return
        }
        val scriptName = if (gt) "gtagmenu.js" else "goldeneyes.js"
        val js = if (gt) gtagScript(ctx) else goldScript(ctx)
        if (js.isBlank()) { attachNote = "The menu file $scriptName is missing from this build."; return }
        val ready = Runtime.ensure(ctx)
        if (!ready.startsWith("ready")) { attachNote = ready; return }
        val body = guardFor(ctx, pkg, apkPath(ctx, pkg), js, Prefs.delay(ctx), Prefs.stealth(ctx), true)
        val res = Runtime.attach(pid, withJavaBridge(ctx, body), protectStockGuard = true, pkg = pkg)
        attachNote = res
        if (res.contains("Protection is already on")) {
            attachNote = "$res. patch the game or turn stock guard off to use the auto menu."
        }
        if (res.startsWith("attached")) {
            attachedPid = pid
            attachedPkg = pkg
            if (gt) {
                attachNote = "The Gorilla Tag menu is on. X or Start opens its panel. Use the switches here for wrist fly and long arms."
                notice("Gorilla Tag menu is on (wrist fly + long arms)")
            } else {
                notice("Goldeneyes game menu is on $pkg")
            }
            // Push again now that the script is running in the game.
            val json = configJson()
            runCatching { pushConfig(ctx, pkg, json) }
        }
    }

    private fun now(): Long = System.currentTimeMillis()

    // ---- overlay toggle

    fun toggleOverlay() {
        val c = appCtx ?: return
        if (!Settings.canDrawOverlays(c)) { noticeBad("grant overlay permission in the app"); return }
        overlayVisible.value = !overlayVisible.value
    }

    // ---- actions

    private fun gameCommand(ctx: Context, id: String, label: String) {
        val p = prefs() ?: return
        val seq = (p.getInt("cmd_seq", 0) + 1)
        p.edit().putString("cmd_id", id).putInt("cmd_seq", seq).apply()
        notice(label)
        kickSync()
    }

    fun action(ctx: Context, id: String): Boolean {
        val f = byId[id] ?: return false
        when {
            f.inGame -> {
                gameCommand(ctx, id, f.title)
                return true
            }
            id == ST_OCULAR -> {
                notice("Connecting to Ocular Migraine...")
                Thread({
                    AdbSh.disconnect()
                    runBlocking { AdbSh.connect(ctx.applicationContext, false, 45000) }
                }, "ge-adb-ocular").apply { isDaemon = true }.start()
                return true
            }
            id == ST_RECONNECT -> {
                notice("Reconnecting...")
                Thread({
                    AdbSh.disconnect()
                    runBlocking { AdbSh.connect(ctx.applicationContext, false, 8000) }
                }, "ge-adb-reconnect").apply { isDaemon = true }.start()
                return true
            }
            id == ST_ATTACH -> {
                if (!enabled) { noticeBad("turn Goldeneyes game menu on first"); return false }
                if (!AdbSh.state.value.connected) { noticeBad("Not connected. Tap Reconnect first."); return false }
                val startPkg = lastGamePkg
                if (startPkg.isBlank()) { noticeBad("start a game first"); return false }
                rootSeenReady = true
                preRootPid = ""
                attachedPid = ""
                attachedPkg = ""
                attachTryAt = 0
                attachNote = ""
                notice("Adding the game menu to the running game")
                Thread({
                    try {
                        runBlocking {
                            val c = ctx.applicationContext
                            val fg = foregroundPackage(c)
                            val pkg = if (fg.isNotBlank()) fg else startPkg
                            if (fg.isNotBlank()) lastGamePkg = pkg
                            autoAttach(c, pkg, manual = true)
                        }
                    } catch (_: Throwable) {
                    } finally {
                        bump()
                    }
                }, "ge-adb-attach").apply { isDaemon = true }.start()
                return true
            }
            id == ST_FIX_HEADLOCK -> {
                AdbSh.exec(HEADLOCK_OFF + ";" + SCALE_NEUTRAL)
                notice("Headlock and scale props cleared")
                return true
            }
            id == ST_RESET_PROPS -> {
                val cmds = neutralProps()
                AdbSh.exec(cmds)
                resetPropPrefs()
                notice("Props reset")
                bump()
                return true
            }
            id == ST_RESET_ALL -> {
                val cleanup = synchronized(this) { cleanupAll() }
                AdbSh.exec(cleanup)
                notice("Full reset")
                bump(); kickSync()
                return true
            }
            id == ST_OVERLAY_OFF -> {
                disable(ctx)
                notice("Goldeneyes game menu off")
                return true
            }
            f.cmd.isNotBlank() -> {
                AdbSh.exec(f.cmd)
                applyDisplayPreset(id)
                notice(f.title)
                bump()
                return true
            }
        }
        return false
    }

    private fun applyDisplayPreset(id: String) {
        val p = prefs() ?: return
        val e = p.edit()
        when (id) {
            D_60 -> { e.putInt("pc_$D_REFRESH", 1); e.putInt("pc_$D_SWAP", 0) }
            D_60_SPLIT -> { e.putInt("pc_$D_REFRESH", 4); e.putInt("pc_$D_SWAP", 1) }
            D_REC60 -> { e.putInt("pc_$D_CAPFPS", 1); e.putBoolean("p_$D_FULLRATE", true); e.putInt("pc_$D_SWAP", 0) }
            D_RESET -> { e.putInt("pc_$D_REFRESH", 0); e.putInt("pc_$D_SWAP", 0); e.putInt("pc_$D_CAPFPS", 0); e.putBoolean("p_$D_FULLRATE", false) }
            else -> return
        }
        e.apply()
    }

    private fun neutralProps(): String {
        val cmds = ArrayList<String>(propCommands(true))
        cmds.add(HEADLOCK_OFF)
        cmds.add(SCALE_NEUTRAL)
        return cmds.joinToString(";")
    }

    private fun resetPropPrefs() {
        val p = prefs() ?: return
        val e = p.edit()
        for (f in ALL) {
            if (f.type == AdbType.PROP_TOGGLE) e.remove("p_${f.id}")
            else if (f.type == AdbType.PROP_CHOICE) e.remove("pc_${f.id}")
        }
        e.apply()
    }

    /** Resets every pref and returns the one shell line that undoes all prop/headlock/scale state. */
    private fun cleanupAll(): String {
        val p = prefs()
        if (p != null) {
            val e = p.edit()
            for (f in ALL) {
                when (f.type) {
                    AdbType.MOD_TOGGLE -> e.putBoolean("m_${f.id}", false)
                    AdbType.PROP_TOGGLE -> e.remove("p_${f.id}")
                    AdbType.PROP_CHOICE -> e.remove("pc_${f.id}")
                    else -> {}
                }
            }
            e.apply()
        }
        attachedPid = ""
        attachedPkg = ""
        attachNote = ""
        return neutralProps()
    }

    // ---- live values

    fun coordString(): String = ""

    fun armedCount(): Int = ALL.count { it.type == AdbType.MOD_TOGGLE && isOn(it.id) }

    fun activeSummary(): String {
        val a = armedCount()
        return if (a == 0) "no mods armed" else "$a armed"
    }

    fun linkLabel(): String {
        val pkg = lastGamePkg
        val cfg = configNote.ifBlank { "no config sent yet" }
        if (pkg.isBlank()) return "waiting for a game ($cfg)"
        val tag = if (isGorillaTagPkg(pkg)) " (Gorilla Tag: gtagmenu.js)" else ""
        return "game $pkg$tag  -  $cfg"
    }

    fun shellModeLabel(): String = when (AdbSh.state.value.mode) {
        AdbSh.Mode.SU -> "root"
        AdbSh.Mode.WIRELESS -> "wireless debugging"
        AdbSh.Mode.OCULAR -> "Ocular Migraine link"
        AdbSh.Mode.SLOW -> "root (one try)"
        AdbSh.Mode.NONE -> "not connected"
    }

    fun infoValue(id: String): String = when (id) {
        "st_i_conn" -> {
            val s = AdbSh.state.value
            if (s.connected) shellModeLabel() + " (" + s.note + ")" else s.note
        }
        "st_i_ocular" -> if (AdbSh.state.value.mode == AdbSh.Mode.OCULAR) "connected on port 5555"
            else "not connected. open Ocular Migraine, then tap connect below."
        "st_i_game" -> when {
            lastGamePkg.isBlank() -> "none yet. start a game."
            isGorillaTagPkg(lastGamePkg) -> "$lastGamePkg (Gorilla Tag menu: wrist fly + long arms)"
            else -> lastGamePkg
        }
        "st_i_attach" -> when {
            attachNote.isNotBlank() -> attachNote.take(120)
            attachedPid.isNotBlank() -> "The menu is on $attachedPkg."
            autoAttach -> "Auto menu is on: it adds the game menu to supported games while they run. On Gorilla Tag it loads the Gorilla Tag menu. If root turns on while a game is already open, tap Attach Menu Now or restart the game."
            else -> "Auto menu is off: use Mod a game to add the game menu to a copy. Gorilla Tag loads its menu by itself when on."
        }
        "st_i_config" -> configNote.ifBlank { "not sent yet" }
        "st_i_count" -> "$featureCount features"
        "st_i_build" -> "Goldeneyes game menu 2.4.0"
        "pl_i_targets" -> "shown in the in-game Players tab"
        "ar_i_note" -> "game method first, then real controller transforms (Gorilla Tag / gtagmenu way, frame synced), then hand stretch. restores on off or panic."
        else -> ""
    }

    private fun clampI(i: Int, n: Int): Int = if (i < 0) 0 else if (i >= n) n - 1 else i
}
