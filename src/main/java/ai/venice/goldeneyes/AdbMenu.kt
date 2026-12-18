package ai.venice.goldeneyes

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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
    val mode: Int = 0,
    val key: Int = AdbInput.NONE
)

/**
 * Goldeneyes ADB menu. A clean port of the Delta debug menu (features, key
 * bindings and the Oculus headlock movement engine), driven by
 * [Goldeneyes ADB menu] name and a default open key of A.
 *
 * The old IP-in-D ("Long Arms"/C_ARM) item was removed on purpose: it only
 * shrank the view and was not real long arms. Real Gorilla Tag long arms and
 * wrist flight live in the gtagmenu.js script.
 */
object AdbMenu {
    private const val PREFS = "ge_adb_menu"
    private const val TICK_MS = 14L
    private const val TICK = 0.013888889f
    private const val NEUTRAL_IPD = 0.064f

    val TAB_NAMES = arrayOf("Movement", "Player", "Overpowered", "Stump Simulator", "Settings")

    // ---- feature ids
    const val FLY = "fly"; const val VEL_FLY = "vel_fly"; const val HOVER = "hover"; const val GLIDE = "glide"
    const val NOCLIP = "noclip"; const val STICK_FLY = "stick_fly"; const val STRAFE = "strafe"
    const val AUTO_FWD = "auto_fwd"; const val SLOWFALL = "slowfall"; const val AIR_BRAKE = "air_brake"
    const val DASH = "dash"; const val C_DASH = "c_dash"; const val BLINK = "blink"; const val C_BLINK = "c_blink"
    const val PHASE = "phase"; const val LAUNCH = "launch"; const val MOONJUMP = "moonjump"; const val LEDGE = "ledge"
    const val RECALL_SAVE = "recall_save"; const val RECALL_GO = "recall_go"
    const val CLIMB_ASSIST = "climb_assist"; const val WALL_RUN = "wall_run"; const val SURF = "surf"
    const val BUNNY_HOP = "bunny_hop"; const val SWIM = "swim"; const val ZIGZAG = "zigzag"; const val ORBIT = "orbit"
    const val C_SPEED = "c_speed"; const val C_ACCEL = "c_accel"; const val C_CLIMB = "c_climb"; const val C_SMOOTH = "c_smooth"
    const val TINY_MONKE = "tiny_monke"; const val GIANT_MONKE = "giant_monke"; const val TALL = "tall"
    const val SHORT = "short"; const val C_HEIGHT = "c_height"; const val SIDE_SHIFT = "side_shift"
    const val GHOST_MONKE = "ghost_monke"; const val FREEZE_BODY = "freeze_body"; const val ANCHOR = "anchor"
    const val THIRD = "third"; const val SHOULDER = "shoulder"; const val TOPDOWN = "topdown"
    const val LOWANGLE = "lowangle"; const val SPECTATE = "spectate"; const val C_THIRD = "c_third"
    const val BACKFLIP = "backflip"; const val FRONTFLIP = "frontflip"; const val SIDEFLIP = "sideflip"; const val T360 = "t360"
    const val SPIN_Y = "spin_y"; const val SPIN_X = "spin_x"; const val SPIN_Z = "spin_z"; const val SPIN_ALL = "spin_all"
    const val C_SPIN = "c_spin"; const val SPAZ = "spaz"; const val WOBBLE = "wobble"; const val QUAKE = "quake"
    const val HEADBANG = "headbang"; const val VIBRATE = "vibrate"; const val C_SHAKE = "c_shake"
    const val UPSIDE = "upside"; const val TILT = "tilt"; const val LEAN = "lean"; const val C_TILT = "c_tilt"
    const val VOID_LAUNCH = "void_launch"; const val YEET = "yeet"; const val STOMP = "stomp"
    const val SKY_BASE = "sky_base"; const val C_SKY = "c_sky"; const val UNDER_MAP = "under_map"; const val CHARGE = "charge"
    const val TAG_DODGE = "tag_dodge"; const val ESCAPE = "escape"; const val PANIC_UP = "panic_up"
    const val JUKE = "juke"; const val STROBE = "strobe"; const val SPEED_DEMON = "speed_demon"; const val RUBBER = "rubber"
    const val STUMP_SIM = "stump_sim"; const val C_STUMP = "c_stump"

    private val SPEED_LABELS = listOf("Slow", "Medium", "Fast", "Extreme", "Max", "Ludicrous")
    private val SPEED_VALUES = floatArrayOf(1.5f, 3.5f, 6.0f, 10.0f, 16.0f, 26.0f)
    private val ACCEL_LABELS = listOf("Gentle", "Normal", "Snappy", "Violent")
    private val ACCEL_VALUES = floatArrayOf(4.0f, 9.0f, 16.0f, 28.0f)
    private val DASH_LABELS = listOf("5 m", "10 m", "20 m", "40 m", "75 m", "150 m")
    private val DASH_VALUES = floatArrayOf(5.0f, 10.0f, 20.0f, 40.0f, 75.0f, 150.0f)
    private val BLINK_LABELS = listOf("3 m", "6 m", "12 m", "25 m", "50 m")
    private val BLINK_VALUES = floatArrayOf(3.0f, 6.0f, 12.0f, 25.0f, 50.0f)
    private val SMOOTH_LABELS = listOf("Instant", "Light", "Normal", "Heavy")
    private val SMOOTH_VALUES = floatArrayOf(1.0f, 0.55f, 0.3f, 0.16f)
    private val CLIMB_LABELS = listOf("0.5x", "1x", "2x", "3.5x")
    private val CLIMB_VALUES = floatArrayOf(0.5f, 1.0f, 2.0f, 3.5f)
    private val SPIN_LABELS = listOf("Slow", "Medium", "Fast", "Insane")
    private val SPIN_VALUES = floatArrayOf(120.0f, 260.0f, 480.0f, 900.0f)
    private val SHAKE_LABELS = listOf("Subtle", "Normal", "Heavy", "Insane")
    private val SHAKE_VALUES = floatArrayOf(0.05f, 0.15f, 0.32f, 0.6f)
    private val TILT_LABELS = listOf("10", "25", "45", "90")
    private val TILT_VALUES = floatArrayOf(10.0f, 25.0f, 45.0f, 90.0f)
    private val SKY_LABELS = listOf("20 m", "50 m", "100 m", "250 m", "500 m")
    private val SKY_VALUES = floatArrayOf(20.0f, 50.0f, 100.0f, 250.0f, 500.0f)
    private val THIRD_LABELS = listOf("1 m", "2 m", "3 m", "5 m")
    private val THIRD_VALUES = floatArrayOf(1.0f, 2.0f, 3.0f, 5.0f)
    private val HEIGHT_LABELS = listOf("0.25 m", "0.5 m", "1 m", "2 m")
    private val HEIGHT_VALUES = floatArrayOf(0.25f, 0.5f, 1.0f, 2.0f)
    private val STUMP_LABELS = listOf("Slow", "Normal", "Fast", "Sprint")
    private val STUMP_VALUES = floatArrayOf(0.8f, 1.6f, 2.8f, 4.5f)

    private const val HEADLOCK_OFF = "setprop debug.oculus.headlock.translation.x 0;setprop debug.oculus.headlock.translation.y 0;setprop debug.oculus.headlock.translation.z 0;setprop debug.oculus.headlock.rotation.x 0;setprop debug.oculus.headlock.rotation.y 0;setprop debug.oculus.headlock.rotation.z 0;setprop debug.oculus.headlock 0"
    private const val SCALE_NEUTRAL = "setprop debug.oculus.ipd 0.0640;setprop debug.oculus.vertOffsetMeters 0.0000;setprop debug.oculus.horizOffsetMeters 0.0000"

    private fun sec(tab: Int, t: String) = AdbFeature("sec_${tab}_${t.take(10)}", tab, t, "", AdbType.SECTION)
    private fun hold(tab: Int, id: String, name: String, desc: String, key: Int) = AdbFeature(id, tab, name, desc, AdbType.MOD_TOGGLE, mode = 0, key = key)
    private fun press(tab: Int, id: String, name: String, desc: String, key: Int) = AdbFeature(id, tab, name, desc, AdbType.MOD_TOGGLE, mode = 1, key = key)
    private fun latch(tab: Int, id: String, name: String, desc: String, key: Int) = AdbFeature(id, tab, name, desc, AdbType.MOD_TOGGLE, mode = 2, key = key)
    private fun modC(tab: Int, id: String, name: String, desc: String, labels: List<String>, def: Int) = AdbFeature(id, tab, name, desc, AdbType.MOD_CHOICE, labels = labels, def = def)
    private fun propOn(tab: Int, id: String, name: String, desc: String, prop: String) = AdbFeature(id, tab, name, desc, AdbType.PROP_TOGGLE, prop = prop)
    private fun propC(tab: Int, id: String, name: String, desc: String, prop: String, labels: List<String>, values: List<String>, def: Int) = AdbFeature(id, tab, name, desc, AdbType.PROP_CHOICE, prop = prop, labels = labels, values = values, def = def)
    private fun act(tab: Int, id: String, name: String, desc: String, cmd: String = "") = AdbFeature(id, tab, name, desc, AdbType.ACTION, cmd = cmd)
    private fun info(tab: Int, id: String, name: String) = AdbFeature(id, tab, name, "", AdbType.INFO)

    private fun movement(): List<AdbFeature> {
        val t = 0
        return listOf(
            sec(t, "FLIGHT"),
            hold(t, FLY, "Fly", "flies you forward, add LT to climb", AdbInput.RT),
            hold(t, VEL_FLY, "Velocity Fly", "builds speed the longer you hold", AdbInput.RT),
            hold(t, HOVER, "Hover Fly", "no gravity, hangs where you stop", AdbInput.RT),
            hold(t, GLIDE, "Glide", "momentum keeps carrying you", AdbInput.RT),
            hold(t, NOCLIP, "Noclip Fly", "fly through everything", AdbInput.RT_LT),
            hold(t, STICK_FLY, "Joystick Fly", "move with the stick, L stick climbs", AdbInput.RSTICK),
            hold(t, STRAFE, "Stick Strafe", "slide sideways", AdbInput.LSTICK),
            hold(t, AUTO_FWD, "Auto Forward", "constant forward drift", AdbInput.RG),
            hold(t, SLOWFALL, "Slow Fall", "sink gently instead of dropping", AdbInput.LG),
            hold(t, AIR_BRAKE, "Air Brake", "kills all your momentum", AdbInput.LG),
            sec(t, "TELEPORTS"),
            press(t, DASH, "Dash", "one long shove forward", AdbInput.RT),
            modC(t, C_DASH, "Dash distance", "how far a dash throws you", DASH_LABELS, 2),
            press(t, BLINK, "Blink TP", "instant hop forward", AdbInput.RT),
            modC(t, C_BLINK, "Blink distance", "blink and phase range", BLINK_LABELS, 1),
            press(t, PHASE, "Phase Step", "long step through geometry", AdbInput.RT),
            press(t, LAUNCH, "Rocket Launch", "fires you straight up", AdbInput.LT),
            press(t, MOONJUMP, "Moon Jump", "floaty arc with a soft landing", AdbInput.RT),
            press(t, LEDGE, "Ledge Boost", "small pop to clear a ledge", AdbInput.RT),
            press(t, RECALL_SAVE, "Save Recall Point", "marks where you stand", AdbInput.RG),
            press(t, RECALL_GO, "Return To Recall", "teleports back to your mark", AdbInput.LG),
            sec(t, "CLIMBING"),
            hold(t, CLIMB_ASSIST, "Climb Assist", "pulls you up any surface", AdbInput.RG),
            hold(t, WALL_RUN, "Wall Run", "runs you up and along a wall", AdbInput.LG),
            hold(t, SURF, "Surf", "smooth wave ride, good on ice", AdbInput.RT),
            hold(t, BUNNY_HOP, "Bunny Hop", "auto hops while moving forward", AdbInput.RT),
            hold(t, SWIM, "Swim Mode", "stroke pushes, wavy travel", AdbInput.RT),
            hold(t, ZIGZAG, "Zig Zag Run", "weaves while you move forward", AdbInput.RT),
            latch(t, ORBIT, "Orbit Spot", "circles the spot you turned it on at", AdbInput.RT),
            sec(t, "TUNING"),
            modC(t, C_SPEED, "Speed", "applies to every flight mod", SPEED_LABELS, 1),
            modC(t, C_ACCEL, "Acceleration", "how fast velocity builds", ACCEL_LABELS, 1),
            modC(t, C_CLIMB, "Climb rate", "vertical speed multiplier", CLIMB_LABELS, 1),
            modC(t, C_SMOOTH, "Smoothing", "lower is snappier", SMOOTH_LABELS, 2)
        )
    }

    private fun player(): List<AdbFeature> {
        val t = 1
        return listOf(
            sec(t, "LONG ARMS"),
            info(t, "pl_i_how", "Method"),
            info(t, "pl_i_scale", "Live scale"),
            sec(t, "BODY SIZE"),
            latch(t, TINY_MONKE, "Tiny Monke", "shrinks the world view (not real arms)", AdbInput.RT),
            latch(t, GIANT_MONKE, "Giant Monke", "grows the world view", AdbInput.RT),
            latch(t, TALL, "Taller", "raises how high you stand", AdbInput.RT),
            latch(t, SHORT, "Shorter", "lowers how high you stand", AdbInput.LG),
            modC(t, C_HEIGHT, "Height amount", "metres up or down", HEIGHT_LABELS, 1),
            latch(t, SIDE_SHIFT, "Side Shift", "offsets your body sideways", AdbInput.RG),
            sec(t, "FREEZE"),
            hold(t, GHOST_MONKE, "Ghost Monke", "freezes your body and hands", AdbInput.RT),
            hold(t, FREEZE_BODY, "Freeze Body", "locks you exactly in place", AdbInput.LT),
            hold(t, ANCHOR, "Anchor", "cannot be pushed or grabbed", AdbInput.RG),
            sec(t, "CAMERA"),
            hold(t, THIRD, "Third Person", "pulls the camera behind you", AdbInput.RG),
            hold(t, SHOULDER, "Over Shoulder", "offset third person view", AdbInput.LG),
            hold(t, TOPDOWN, "Top Down", "look down on the map", AdbInput.RT),
            hold(t, LOWANGLE, "Low Angle", "camera down at floor level", AdbInput.RT),
            hold(t, SPECTATE, "Spectate Cam", "high and back, whole lobby", AdbInput.RT),
            modC(t, C_THIRD, "Camera distance", "how far back", THIRD_LABELS, 1),
            sec(t, "FLIPS"),
            press(t, BACKFLIP, "Backflip", "one clean backflip", AdbInput.RT),
            press(t, FRONTFLIP, "Frontflip", "one clean frontflip", AdbInput.LT),
            press(t, SIDEFLIP, "Side Flip", "full sideways roll", AdbInput.RG),
            press(t, T360, "360 Spin", "snappy full turn", AdbInput.RT),
            sec(t, "SPIN AND SHAKE"),
            hold(t, SPIN_Y, "Spin Bot", "spins your view around", AdbInput.RT),
            hold(t, SPIN_X, "Spin Pitch", "tumbles you forward", AdbInput.LT),
            hold(t, SPIN_Z, "Barrel Roll", "rolls you sideways", AdbInput.RG),
            hold(t, SPIN_ALL, "Chaos Spin", "all three axes at once", AdbInput.RT),
            modC(t, C_SPIN, "Spin speed", "degrees per second", SPIN_LABELS, 1),
            hold(t, SPAZ, "Spaz Rig", "violent jitter", AdbInput.RT),
            hold(t, WOBBLE, "Wobble", "slow drunken sway", AdbInput.LT),
            hold(t, QUAKE, "Earthquake", "hard vertical shaking", AdbInput.LG),
            hold(t, HEADBANG, "Head Bang", "rhythmic nodding", AdbInput.RT),
            hold(t, VIBRATE, "Micro Vibrate", "tiny fast buzz", AdbInput.RT),
            modC(t, C_SHAKE, "Shake power", "how violent the shake is", SHAKE_LABELS, 1),
            hold(t, UPSIDE, "Upside Down", "flips your whole view", AdbInput.RT),
            hold(t, TILT, "Dutch Tilt", "holds a camera lean", AdbInput.RT),
            hold(t, LEAN, "Auto Lean", "leans into your movement", AdbInput.RG),
            modC(t, C_TILT, "Tilt angle", "degrees of lean", TILT_LABELS, 1)
        )
    }

    private fun overpowered(): List<AdbFeature> {
        val t = 2
        return listOf(
            sec(t, "LAUNCHES"),
            press(t, VOID_LAUNCH, "Void Launch", "flings you out of the map", AdbInput.RT),
            press(t, YEET, "Yeet", "one huge diagonal launch", AdbInput.LT),
            press(t, STOMP, "Ground Stomp", "slams you straight down", AdbInput.RG),
            press(t, SKY_BASE, "Sky Base", "parks you far above the map", AdbInput.RT),
            modC(t, C_SKY, "Sky height", "how high Sky Base sends you", SKY_LABELS, 1),
            press(t, UNDER_MAP, "Under Map", "drops you below the floor", AdbInput.RT),
            hold(t, CHARGE, "Charge", "hold to wind up, release to burst", AdbInput.RG),
            sec(t, "TAG AND INFECTION"),
            press(t, TAG_DODGE, "Tag Dodge", "snaps you out of their reach", AdbInput.RT),
            press(t, ESCAPE, "Panic Escape", "launches you back and up", AdbInput.RT),
            press(t, PANIC_UP, "Panic Up", "rockets you straight out of a grab", AdbInput.LT),
            hold(t, JUKE, "Juke", "constant side to side dodging", AdbInput.RT),
            hold(t, STROBE, "Strobe Step", "rapid hops, very hard to tag", AdbInput.LG),
            hold(t, SPEED_DEMON, "Speed Demon", "everything moves far faster", AdbInput.RG),
            press(t, RUBBER, "Rubberband", "snaps out then back to your spot", AdbInput.RT),
            sec(t, "NETWORK"),
            info(t, "op_i_net", "Note"),
            act(t, "op_ping_micro", "Micro Blip 250ms", "tiny desync on their screen"),
            act(t, "op_ping_short", "Short Blip 1s", "you rubberband to others"),
            act(t, "op_ping_med", "Medium Blip 3s", "strong desync"),
            act(t, "op_ping_long", "Long Blip 6s", "max desync before a timeout"),
            act(t, "op_ping_pulse", "Pulse Mode 10x", "repeating blips, constant lag look"),
            act(t, "op_ping_stop", "Stop Pulsing", "cancels pulse mode"),
            info(t, "op_i_pulse", "Pulse"),
            sec(t, "VISION"),
            propOn(t, "op_wireframe", "Wireframe World", "see the map structure", "debug.oculus.distortion.wireframe"),
            propOn(t, "op_depth", "Depth Vision", "depth buffer instead of colour", "debug.oculus.showDepth"),
            propOn(t, "op_nomask", "No Lens Mask", "full peripheral vision", "debug.oculus.visibilitymask.disable"),
            propOn(t, "op_grid", "Angle Grid", "measuring grid over the world", "debug.oculus.showTanAngleGrid"),
            propOn(t, "op_guardian", "Pause Guardian", "no boundary popup", "debug.oculus.guardian_pause"),
            propC(t, "op_bright", "Brightness", "brighter monkes are easier to spot", "debug.oculus.colorScale",
                listOf("Dark", "Normal", "Bright", "Blinding"), listOf("0.6", "1.0", "1.7", "2.5"), 1),
            sec(t, "GAME"),
            act(t, "op_launch", "Launch Gorilla Tag", "starts the game", "monkey -p com.AnotherAxiom.GorillaTag -c android.intent.category.LAUNCHER 1"),
            act(t, "op_rejoin", "Force Rejoin", "restarts the game to get a new lobby", "am force-stop com.AnotherAxiom.GorillaTag; sleep 1; monkey -p com.AnotherAxiom.GorillaTag -c android.intent.category.LAUNCHER 1"),
            act(t, "op_stop", "Force Stop", "kills the game instantly", "am force-stop com.AnotherAxiom.GorillaTag")
        )
    }

    private fun stump(): List<AdbFeature> {
        val t = 3
        return listOf(
            sec(t, "STUMP"),
            hold(t, STUMP_SIM, "Activate Stump Sim", "RT walks forward, LT walks back, with a step bob", AdbInput.RT_LT),
            modC(t, C_STUMP, "Walk speed", "how fast you stump along", STUMP_LABELS, 1),
            info(t, "sp_i_state", "Walking"),
            sec(t, "COORDS"),
            info(t, "sp_i_coords", "Position"),
            info(t, "sp_i_precise", "Precise"),
            info(t, "sp_i_dir", "Facing"),
            act(t, "sp_copy", "Copy Coordinates", "copies X Y Z to the clipboard"),
            act(t, "sp_copy_precise", "Copy Precise", "four decimal places"),
            act(t, "sp_reset", "Reset To Zero", "clears the coordinate readout"),
            sec(t, "HELPERS"),
            hold(t, ANCHOR, "Hold Position", "stops you drifting while stumping", AdbInput.RG),
            hold(t, SLOWFALL, "Slow Fall", "gentle descent between stumps", AdbInput.LG)
        )
    }

    private fun settings(): List<AdbFeature> {
        val t = 4
        return listOf(
            sec(t, "STATUS"),
            info(t, "st_i_conn", "ADB"),
            info(t, "st_i_firing", "Firing now"),
            info(t, "st_i_headlock", "Headlock"),
            info(t, "st_i_input", "Last input"),
            info(t, "st_i_armed", "Mods"),
            sec(t, "PERFORMANCE"),
            propC(t, "st_refresh", "Refresh rate", "90 is the sweet spot", "debug.oculus.refreshRate",
                listOf("60", "72", "80", "90", "120"), listOf("60", "72", "80", "90", "120"), 1),
            propC(t, "st_texw", "Render width", "per eye", "debug.oculus.textureWidth",
                listOf("1024", "1440", "1832", "2064"), listOf("1024", "1440", "1832", "2064"), 2),
            propC(t, "st_texh", "Render height", "per eye", "debug.oculus.textureHeight",
                listOf("1024", "1440", "1920", "2096"), listOf("1024", "1440", "1920", "2096"), 2),
            propC(t, "st_fov", "Foveation", "blurs edges to save GPU", "debug.oculus.foveation.level",
                listOf("Off", "Low", "Med", "High"), listOf("0", "1", "2", "3"), 0),
            propOn(t, "st_latelatch", "Late Latch Pose", "lowest input lag", "debug.oculus.twPoseLateLatch"),
            propOn(t, "st_gpu5", "Allow GPU Level 5", "unlocks the top GPU step", "debug.oculus.allowGPU5"),
            sec(t, "RESET"),
            act(t, "st_reset_pos", "Reset Position", "clears movement offset"),
            act(t, "st_reset_scale", "Reset World Scale", "back to normal size"),
            act(t, "st_reset_mods", "Disarm All Mods", "turns every switch off"),
            act(t, "st_reset_all", "Full Reset", "everything at once"),
            sec(t, "SHELL"),
            act(t, "st_reconnect", "Reconnect Shell", "re-opens the root or wireless shell"),
            act(t, "st_relearn", "Relearn Controllers", "then press A and X"),
            act(t, "st_overlay_off", "Turn Off Menu", "stops Goldeneyes ADB menu"),
            info(t, "st_i_count", "Features"),
            info(t, "st_i_build", "Build")
        )
    }

    val TABS: List<List<AdbFeature>> by lazy { listOf(movement(), player(), overpowered(), stump(), settings()) }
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

    private fun prefs(c: Context?): android.content.SharedPreferences? {
        val x = c ?: return null
        return x.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
    private fun prefs() = prefs(appCtx)
    private fun bump() { prefRev.value = prefRev.value + 1 }
    fun notice(msg: String) { notices.tryEmit(msg) }

    val openKey: Int get() = prefs()?.getInt("open_key", AdbInput.A) ?: AdbInput.A

    // ---- engine state
    private val latched = ConcurrentHashMap<String, Boolean>()
    @Volatile private var rTrig = false
    @Volatile private var lTrig = false
    @Volatile private var rGrip = false
    @Volatile private var lGrip = false
    @Volatile private var aBtn = false
    @Volatile private var bBtn = false
    @Volatile private var xBtn = false
    @Volatile private var yBtn = false
    @Volatile private var stickLX = 0f
    @Volatile private var stickLY = 0f
    @Volatile private var stickRX = 0f
    @Volatile private var stickRY = 0f
    @Volatile private var posX = 0f; @Volatile private var posY = 0f; @Volatile private var posZ = 0f
    @Volatile private var tgtX = 0f; @Volatile private var tgtY = 0f; @Volatile private var tgtZ = 0f
    @Volatile private var velX = 0f; @Volatile private var velY = 0f; @Volatile private var velZ = 0f
    @Volatile private var rotX = 0f; @Volatile private var rotY = 0f; @Volatile private var rotZ = 0f
    @Volatile private var spinX = 0f; @Volatile private var spinY = 0f; @Volatile private var spinZ = 0f
    @Volatile private var freezeX = 0f; @Volatile private var freezeY = 0f; @Volatile private var freezeZ = 0f
    @Volatile private var recallX = 0f; @Volatile private var recallY = 0f; @Volatile private var recallZ = 0f
    @Volatile private var orbitCX = 0f; @Volatile private var orbitCZ = 0f
    @Volatile private var chargeHold = 0f
    @Volatile private var phase = 0f
    @Volatile private var swimPhase = 0f
    @Volatile private var shakePhase = 0f
    @Volatile private var stumpPhase = 0f
    @Volatile private var orbitPhase = 0f
    @Volatile private var jukeSign = 1
    @Volatile private var lastJuke = 0L
    @Volatile private var lastStrobe = 0L
    @Volatile private var flipPhase = 0f
    @Volatile private var flipAxis = 0
    @Volatile private var flipDir = 1f
    private var flipping = false
    private var hasRecall = false
    private var frozen = false
    private var orbitSet = false
    @Volatile private var curIpd = NEUTRAL_IPD
    @Volatile private var curVert = 0f
    @Volatile private var curHoriz = 0f
    private var lastScaleCmd = ""
    @Volatile private var loopRunning = false
    @Volatile private var headlockOn = false
    private var lastMoveCmd = ""
    @Volatile private var lastInputLabel = "none"
    @Volatile private var pulsing = false

    // ---- lifecycle

    @Synchronized
    fun restore(ctx: Context) {
        val c = ctx.applicationContext
        val first = appCtx != c
        appCtx = c
        enabled = prefs(c)!!.getBoolean("enabled", false)
        enabledFlow.value = enabled
        if (first) {
            AdbSh.listener = { st -> onShell(st.connected) }
            AdbInput.onKey = { code, down -> onKey(code, down) }
            AdbInput.onStick = { lx, ly, rx, ry -> onStick(lx, ly, rx, ry) }
        }
        if (enabled && AdbSh.state.value.connected) {
            AdbInput.start()
            ensureLoop()
        }
        bump()
    }

    /** Turns the menu on from the app page or overlay. */
    suspend fun enable(ctx: Context, ask: Boolean = true): Boolean {
        val c = ctx.applicationContext
        restore(c)
        prefs(c)!!.edit().putBoolean("enabled", true).apply()
        enabled = true
        enabledFlow.value = true
        bump()
        AdbMenuService.start(c)
        ensureLoop()
        val ok = AdbSh.connect(c, ask)
        if (!ok) notice(AdbSh.state.value.note)
        return ok
    }

    fun disable(ctx: Context) {
        val c = ctx.applicationContext
        restore(c)
        prefs(c)!!.edit().putBoolean("enabled", false).apply()
        enabledFlow.value = false
        enabled = false
        overlayVisible.value = false
        stopPulse()
        AdbInput.stop()
        // Stop the movement loop and wait for an in-flight step to finish,
        // then build the neutral cleanup while holding the engine lock.
        loopRunning = false
        val cleanup = synchronized(this) { cleanupAll() }
        AdbMenuService.stop(c)
        // Flush the cleanup before the shell goes away so headlock and scale
        // can never stay stuck on the headset.
        Thread({ AdbSh.shutdown(cleanup) }, "ge-adb-off").apply { isDaemon = true }.start()
        bump()
    }

    @Synchronized
    fun onShell(ok: Boolean) {
        if (ok) {
            if (enabled) {
                // Clear anything a previous session or link drop left behind
                // before putting this session's state on.
                AdbSh.exec(HEADLOCK_OFF)
                AdbSh.exec(SCALE_NEUTRAL)
                lastScaleCmd = ""
                applyWorldScale()
                reapplyAll()
                AdbInput.start()
                ensureLoop()
            }
        } else {
            AdbInput.stop()
            clearInputs()
            latched.clear()
            headlockOn = false
            loopRunning = false
            bump()
        }
    }

    @Synchronized
    private fun clearInputs() {
        rTrig = false; lTrig = false; rGrip = false; lGrip = false
        aBtn = false; bBtn = false; xBtn = false; yBtn = false
        stickLX = 0f; stickLY = 0f; stickRX = 0f; stickRY = 0f
        chargeHold = 0f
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
        bump()
    }

    fun setOpenKey(key: Int) {
        prefs()?.edit()?.putInt("open_key", key)?.apply()
        bump()
    }

    @Synchronized
    fun setMod(f: AdbFeature, on: Boolean) = setModId(f.id, on)

    @Synchronized
    fun setModId(id: String, on: Boolean) {
        val p = prefs() ?: return
        p.edit().putBoolean("m_$id", on).apply()
        if (!on) {
            latched.remove(id)
            onDisarm(id)
        }
        applyWorldScale()
        if (on) ensureLoop()
        bump()
    }

    private fun onDisarm(id: String) {
        if (id == GHOST_MONKE || id == FREEZE_BODY) frozen = false
        if (id == ORBIT) orbitSet = false
        if (id == VEL_FLY || id == GLIDE) { velZ = 0f; velY = 0f; velX = 0f }
        if (id == SPIN_X || id == SPIN_Y || id == SPIN_Z || id == SPIN_ALL) {
            spinZ = 0f; spinY = 0f; spinX = 0f; rotZ = 0f; rotY = 0f; rotX = 0f
        }
    }

    fun setModChoice(f: AdbFeature, i: Int) {
        if (i < 0 || i >= f.labels.size) return
        prefs()?.edit()?.putInt("mc_${f.id}", i)?.apply()
        applyWorldScale()
        bump()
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

    private fun reapplyAll() {
        if (!AdbSh.state.value.connected) return
        val cmds = ArrayList<String>()
        for (f in ALL) {
            when (f.type) {
                AdbType.PROP_TOGGLE -> if (propOn(f)) cmds.add("setprop ${f.prop} ${f.onVal}")
                AdbType.PROP_CHOICE -> {
                    val i = propChoice(f)
                    if (i != f.def && i < f.values.size) cmds.add("setprop ${f.prop} ${f.values[i]}")
                }
                else -> {}
            }
        }
        if (cmds.isNotEmpty()) AdbSh.exec(cmds.joinToString(";"))
    }

    // ---- overlay toggle

    fun toggleOverlay() {
        val c = appCtx ?: return
        if (!Settings.canDrawOverlays(c)) { notice("grant overlay permission in the app"); return }
        overlayVisible.value = !overlayVisible.value
    }

    // ---- input

    private fun inputActive(code: Int): Boolean = when (code) {
        AdbInput.RT -> rTrig
        AdbInput.LT -> lTrig
        AdbInput.RG -> rGrip
        AdbInput.LG -> lGrip
        AdbInput.A -> aBtn
        AdbInput.B -> bBtn
        AdbInput.X -> xBtn
        AdbInput.Y -> yBtn
        AdbInput.RSTICK -> Math.abs(stickRX) + Math.abs(stickRY) > 0.01f
        AdbInput.LSTICK -> Math.abs(stickLX) + Math.abs(stickLY) > 0.01f
        AdbInput.RT_LT -> rTrig && lTrig
        else -> false
    }

    fun firing(id: String): Boolean {
        if (!isOn(id)) return false
        val f = byId[id] ?: return false
        if (f.type != AdbType.MOD_TOGGLE) return false
        return when (f.mode) {
            2 -> latched[id] == true
            1 -> false
            else -> inputActive(keyOf(f))
        }
    }

    fun isLatched(id: String): Boolean = latched[id] == true

    @Synchronized
    fun onStick(lx: Float, ly: Float, rx: Float, ry: Float) {
        stickLX = lx; stickLY = ly; stickRX = rx; stickRY = ry
        if (Math.abs(lx) + Math.abs(ly) > 0.01f) lastInputLabel = "L Stick"
        if (Math.abs(rx) + Math.abs(ry) > 0.01f) lastInputLabel = "R Stick"
        if (needsFrameLocked()) ensureLoop()
    }

    @Synchronized
    fun onKey(code: Int, down: Boolean) {
        when (code) {
            AdbInput.RT -> rTrig = down
            AdbInput.LT -> lTrig = down
            AdbInput.RG -> rGrip = down
            AdbInput.LG -> lGrip = down
            AdbInput.A -> aBtn = down
            AdbInput.B -> bBtn = down
            AdbInput.X -> xBtn = down
            AdbInput.Y -> yBtn = down
            else -> return
        }
        if (down) {
            lastInputLabel = AdbInput.label(code)
            if (code == openKey) toggleOverlay()
            handlePress(code)
            if (rTrig && lTrig) handlePress(AdbInput.RT_LT)
        } else if (!rTrig && !rGrip && isOn(CHARGE)) {
            val h = chargeHold
            if (h > 0.15f) {
                burst(0f, 0f, -minOf(3.0f, h) * 14f)
                chargeHold = 0f
            }
        }
        applyWorldScale()
        if (needsFrameLocked()) ensureLoop()
        bump()
    }

    private fun handlePress(code: Int) {
        val fDash = DASH_VALUES[clampI(choice(C_DASH, 2), DASH_VALUES.size)]
        val fBlink = BLINK_VALUES[clampI(choice(C_BLINK, 1), BLINK_VALUES.size)]
        for (tab in TABS) for (f in tab) {
            if (f.type == AdbType.MOD_TOGGLE && keyOf(f) == code && isOn(f.id)) {
                if (f.mode == 2) {
                    val z = !isLatched(f.id)
                    latched[f.id] = z
                    if (f.id == ORBIT && z) {
                        orbitCX = posX; orbitCZ = posZ; orbitPhase = 0f; orbitSet = true
                    }
                    notice(f.title + if (z) " on" else " off")
                } else if (f.mode == 1) {
                    when (f.id) {
                        DASH -> burst(0f, 0f, -fDash)
                        BLINK -> burst(0f, 0f, -fBlink)
                        PHASE -> burst(0f, 0f, (-fBlink) * 1.6f)
                        LAUNCH -> burst(0f, 0.8f * fDash, 0f)
                        MOONJUMP -> { velY = 9.0f; velZ = -2.5f; engage() }
                        LEDGE -> burst(0f, 2.5f, -1.4f)
                        YEET -> burst(18f, 18f, -18f)
                        STOMP -> burst(0f, -25f, 0f)
                        VOID_LAUNCH -> burst(0f, 60f, -60f)
                        ESCAPE -> burst(0f, 12f, 35f)
                        PANIC_UP -> burst(0f, 40f, 0f)
                        TAG_DODGE -> { jukeSign = -jukeSign; burst(jukeSign * 20f, 4f, 0f) }
                        RUBBER -> rubber(20f)
                        BACKFLIP -> startFlip(0, 1f)
                        FRONTFLIP -> startFlip(0, -1f)
                        SIDEFLIP -> startFlip(2, 1f)
                        T360 -> startFlip(1, 1f)
                        SKY_BASE -> burst(0f, SKY_VALUES[clampI(choice(C_SKY, 1), SKY_VALUES.size)], 0f)
                        UNDER_MAP -> burst(0f, -10f, 0f)
                        RECALL_SAVE -> {
                            recallX = posX; recallY = posY; recallZ = posZ; hasRecall = true
                            notice("Recall point saved")
                        }
                        RECALL_GO -> {
                            if (hasRecall) {
                                tgtX = recallX; tgtY = recallY; tgtZ = recallZ
                                engage(); ensureLoop(); notice("Recalled")
                            } else notice("No recall point yet")
                        }
                        CHARGE -> chargeHold = 0f
                    }
                }
            }
        }
    }

    private fun burst(fx: Float, fy: Float, fz: Float) {
        tgtX += fx; tgtY += fy; tgtZ += fz
        engage()
        ensureLoop()
    }

    private fun rubber(f: Float) {
        tgtZ -= f
        engage()
        ensureLoop()
        Thread({
            try { Thread.sleep(280L) } catch (e: InterruptedException) {}
            synchronized(this@AdbMenu) { tgtZ += f }
        }, "ge-rubber").apply { isDaemon = true }.start()
    }

    private fun startFlip(axis: Int, dir: Float) {
        flipping = true
        flipAxis = axis
        flipDir = dir
        flipPhase = 0f
        engage()
        ensureLoop()
    }

    // ---- world scale

    private fun isScaleMod(id: String): Boolean =
        id == TINY_MONKE || id == GIANT_MONKE || id == TALL || id == SHORT || id == SIDE_SHIFT

    @Synchronized
    private fun applyWorldScale() {
        var ipd = NEUTRAL_IPD
        if (firing(TINY_MONKE)) ipd = 0.03f
        if (firing(GIANT_MONKE)) ipd = 0.13f
        val hi = clampI(choice(C_HEIGHT, 1), HEIGHT_VALUES.size)
        var vert = if (firing(TALL)) HEIGHT_VALUES[hi] else 0f
        if (firing(SHORT)) vert -= HEIGHT_VALUES[hi]
        val horiz = if (firing(SIDE_SHIFT)) 0.5f else 0f
        curIpd = ipd; curVert = vert; curHoriz = horiz
        if (AdbSh.state.value.connected) {
            val s = "setprop debug.oculus.ipd ${fmt(ipd)};setprop debug.oculus.vertOffsetMeters ${fmt(vert)};setprop debug.oculus.horizOffsetMeters ${fmt(horiz)}"
            if (s != lastScaleCmd) {
                AdbSh.exec(s)
                lastScaleCmd = s
            }
        }
    }

    private fun scaleStatus(): String =
        String.format(Locale.US, "ipd %.3f  world %.0f%%", curIpd, (NEUTRAL_IPD / curIpd) * 100f)

    // ---- loop

    private fun anyHeadlockFiring(): Boolean {
        for (f in ALL) {
            if (f.type == AdbType.MOD_TOGGLE && isOn(f.id) && !isScaleMod(f.id) && firing(f.id)) return true
        }
        return false
    }

    private fun needsFrameLocked(): Boolean {
        return flipping || anyHeadlockFiring() ||
            (Math.abs(tgtX - posX) + Math.abs(tgtY - posY) + Math.abs(tgtZ - posZ)) > 0.001f
    }

    fun needsFrame(): Boolean = synchronized(this) { needsFrameLocked() }

    private fun ensureLoop() {
        if (!enabled || loopRunning || !AdbSh.state.value.connected) return
        loopRunning = true
        Thread({
            while (loopRunning && enabled) {
                try {
                    val go = needsFrame()
                    if (go) {
                        synchronized(this@AdbMenu) { if (loopRunning) step() }
                    } else {
                        synchronized(this@AdbMenu) { if (headlockOn) forceRelease() }
                    }
                } catch (t: Throwable) {
                }
                try { Thread.sleep(TICK_MS) } catch (e: InterruptedException) { break }
            }
            loopRunning = false
        }, "ge-adb-move").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }.start()
    }

    @Synchronized
    private fun step() {
        val f5 = SPEED_VALUES[clampI(choice(C_SPEED, 1), SPEED_VALUES.size)] * (if (firing(SPEED_DEMON)) 2.6f else 1f)
        val f6 = ACCEL_VALUES[clampI(choice(C_ACCEL, 1), ACCEL_VALUES.size)]
        val f7 = CLIMB_VALUES[clampI(choice(C_CLIMB, 1), CLIMB_VALUES.size)]
        val f8 = SHAKE_VALUES[clampI(choice(C_SHAKE, 1), SHAKE_VALUES.size)]
        val f9 = SPIN_VALUES[clampI(choice(C_SPIN, 1), SPIN_VALUES.size)]
        phase += TICK

        val z4 = firing(GHOST_MONKE) || firing(FREEZE_BODY) || firing(ANCHOR)
        if (z4 && !frozen) {
            freezeX = posX; freezeY = posY; freezeZ = posZ; frozen = true
        }
        if (!z4 && frozen) {
            frozen = false
            tgtX = posX; tgtY = posY; tgtZ = posZ
        }
        if (firing(STUMP_SIM)) {
            val f10 = STUMP_VALUES[clampI(choice(C_STUMP, 1), STUMP_VALUES.size)]
            if (rTrig) { tgtZ -= f10 * TICK; stumpPhase += 0.104166664f }
            if (lTrig) { tgtZ += f10 * 0.7f * TICK; stumpPhase += 0.07638889f }
        }
        if (firing(FLY)) {
            tgtZ -= (1.7f * f5) * TICK
            if (lTrig) tgtY += f5 * f7 * TICK
        }
        if (firing(HOVER)) {
            tgtZ -= f5 * TICK
            if (lTrig) tgtY += f5 * f7 * TICK
        }
        if (firing(NOCLIP)) {
            tgtZ -= (1.4f * f5) * TICK
            tgtX += stickRX * f5 * TICK
            tgtZ += stickRY * f5 * TICK
        }
        if (firing(STICK_FLY)) {
            tgtX += stickRX * f5 * TICK
            tgtZ += stickRY * f5 * TICK
            tgtY -= ((stickLY * f5) * f7) * TICK
        }
        if (firing(STRAFE)) {
            tgtX += stickLX * f5 * TICK
        }
        if (firing(AUTO_FWD)) {
            tgtZ -= (0.55f * f5) * TICK
        }
        if (firing(SLOWFALL)) {
            tgtY -= (0.18f * f5) * TICK
        }
        if (firing(AIR_BRAKE)) {
            velX *= 0.8f; velY *= 0.8f; velZ *= 0.8f
        }
        if (firing(VEL_FLY)) {
            velZ -= f6 * TICK
            if (lTrig) velY += f7 * f6 * TICK
            velX = cap(velX); velY = cap(velY); velZ = cap(velZ)
            tgtX += velX * TICK; tgtY += velY * TICK; tgtZ += velZ * TICK
        }
        if (firing(GLIDE)) {
            velZ -= (f6 * 0.7f) * TICK
            velX *= 0.993f; velY *= 0.989f; velZ *= 0.993f
            velX = cap(velX); velY = cap(velY); velZ = cap(velZ)
            tgtX += velX * TICK; tgtY += velY * TICK; tgtZ += velZ * TICK
        }
        if (firing(CLIMB_ASSIST)) {
            tgtY += f5 * 1.1f * TICK
        }
        if (firing(WALL_RUN)) {
            tgtY += f5 * 0.7f * TICK
            tgtZ -= (f5 * 0.9f) * TICK
        }
        if (firing(SURF)) {
            tgtZ -= (1.5f * f5) * TICK
            tgtY += Math.sin((phase * 2.2f).toDouble()).toFloat() * 0.4f * TICK
        }
        var f11 = 0f
        if (firing(BUNNY_HOP)) {
            if (tgtY < 0.05f) velY = 6.0f
            velY -= 0.055555556f
            tgtY += velY * TICK
            if (tgtY < 0f) tgtY = 0f
            tgtZ -= (1.2f * f5) * TICK
        }
        var f12 = 0.6f
        if (firing(SWIM)) {
            swimPhase += 0.044444446f
            tgtZ -= ((Math.abs(Math.sin(swimPhase.toDouble()).toFloat()) * f5) * 0.6f) * TICK
            tgtY += Math.sin((swimPhase * 2.0f).toDouble()).toFloat() * f5 * 0.12f * TICK
        }
        if (firing(ZIGZAG)) {
            tgtX += Math.sin((phase * 5.5f).toDouble()).toFloat() * f5 * 0.9f * TICK
            tgtZ -= f5 * TICK
        }
        if (firing(ORBIT) && orbitSet) {
            val f13 = orbitPhase + ((f5 / 3.5f) * 0.022222223f)
            orbitPhase = f13
            tgtX = orbitCX + Math.cos(f13.toDouble()).toFloat() * 2.5f
            tgtZ = orbitCZ + Math.sin(orbitPhase.toDouble()).toFloat() * 2.5f
        }
        if (firing(JUKE)) {
            val now = System.currentTimeMillis()
            if (now - lastJuke > 220) { lastJuke = now; jukeSign = -jukeSign }
            tgtX += jukeSign * f5 * 1.6f * TICK
        }
        if (firing(STROBE)) {
            val now = System.currentTimeMillis()
            if (now - lastStrobe > 140) {
                lastStrobe = now
                tgtX += ((Math.random() - 0.5).toFloat()) * 2.4f
                tgtZ += ((Math.random() - 0.5).toFloat()) * 2.4f
            }
        }
        if (firing(CHARGE)) chargeHold += TICK

        if (frozen) {
            posX = freezeX; posY = freezeY; posZ = freezeZ
            tgtX = freezeX; tgtY = freezeY; tgtZ = freezeZ
        } else {
            val f14 = SMOOTH_VALUES[clampI(choice(C_SMOOTH, 2), SMOOTH_VALUES.size)]
            posX += (tgtX - posX) * f14
            posY += (tgtY - posY) * f14
            posZ += (tgtZ - posZ) * f14
            if (Math.abs(tgtX - posX) < 5.0E-4f) posX = tgtX
            if (Math.abs(tgtY - posY) < 5.0E-4f) posY = tgtY
            if (Math.abs(tgtZ - posZ) < 5.0E-4f) posZ = tgtZ
        }

        shakePhase += 1.0f
        var f = 0f
        var f2 = 0f
        var f3 = 0f
        if (firing(SPAZ)) {
            f = Math.sin((shakePhase * 3.1f).toDouble()).toFloat() * f8
            f2 = Math.cos((shakePhase * 2.3f).toDouble()).toFloat() * f8
            f3 = Math.sin((shakePhase * 4.7f).toDouble()).toFloat() * f8
        }
        if (firing(WOBBLE)) {
            f += Math.sin((phase * 1.6f).toDouble()).toFloat() * f8 * 2.2f
            f3 += Math.cos((phase * 1.1f).toDouble()).toFloat() * f8 * 2.2f
        }
        if (firing(QUAKE)) {
            f2 += Math.sin((shakePhase * 6.2f).toDouble()).toFloat() * f8 * 1.6f
        }
        if (firing(VIBRATE)) {
            f += Math.sin((shakePhase * 14.0f).toDouble()).toFloat() * f8 * 0.35f
            f2 += Math.cos((shakePhase * 17.0f).toDouble()).toFloat() * f8 * 0.35f
        }
        var f4 = f2
        if (firing(STUMP_SIM) && (rTrig || lTrig)) {
            f4 = f2 + Math.abs(Math.sin(stumpPhase.toDouble()).toFloat()) * 0.09f
            f += Math.sin((stumpPhase * 0.5f).toDouble()).toFloat() * 0.05f
        }
        var z = false
        if (firing(SPIN_Y) || firing(SPIN_ALL)) { spinY += f9 * TICK; z = true }
        var z2 = z
        if (firing(SPIN_X) || firing(SPIN_ALL)) { spinX += f9 * TICK; z2 = true }
        if (firing(SPIN_Z) || firing(SPIN_ALL)) { spinZ += f9 * 0.7f * TICK; z2 = true }
        spinX = wrap(spinX)
        spinY = wrap(spinY)
        var wrapZ = wrap(spinZ)
        spinZ = wrapZ
        var f15 = spinX
        var f16 = spinY
        if (firing(HEADBANG)) { f15 += Math.sin((phase * 6.5f).toDouble()).toFloat() * 22f; z2 = true }
        if (firing(UPSIDE)) { wrapZ += 180f; z2 = true }
        if (firing(TILT)) { wrapZ += TILT_VALUES[clampI(choice(C_TILT, 1), TILT_VALUES.size)]; z2 = true }
        if (firing(LEAN)) {
            wrapZ += -clampF(velX * 3.5f, -35f, 35f)
            f15 += clampF(velZ * 2.0f, -25f, 25f)
            z2 = true
        }
        if (firing(TOPDOWN)) { f15 += 70f; z2 = true }
        if (firing(LOWANGLE)) { f15 -= 25f; z2 = true }
        var z3 = z2
        if (firing(STUMP_SIM) && (rTrig || lTrig)) {
            wrapZ += Math.sin(stumpPhase.toDouble()).toFloat() * 3.5f
            z3 = true
        }
        if (flipping) {
            val f17 = flipPhase + 7.5f
            flipPhase = f17
            val f18 = flipDir * f17
            when (flipAxis) {
                0 -> f15 += f18
                1 -> f16 += f18
                else -> wrapZ += f18
            }
            if (f17 >= 360f) { flipping = false; flipPhase = 0f }
            z3 = true
        }
        rotX = f15; rotY = f16; rotZ = wrapZ

        val thirdIdx = clampI(choice(C_THIRD, 1), THIRD_VALUES.size)
        var f19 = if (firing(THIRD)) THIRD_VALUES[thirdIdx] else 0f
        if (firing(SHOULDER)) {
            f19 += THIRD_VALUES[thirdIdx] * 0.8f
            f11 = 0.35f
        } else {
            f12 = 0f
        }
        if (firing(TOPDOWN)) f11 += THIRD_VALUES[thirdIdx] * 1.6f
        if (firing(LOWANGLE)) f11 -= 0.7f
        if (firing(SPECTATE)) { f11 += 6f; f19 += 6f }

        engage()
        val sb = StringBuilder(180)
        sb.append("setprop debug.oculus.headlock.translation.x ").append(fmt(posX + f + f12))
        sb.append(";setprop debug.oculus.headlock.translation.y ").append(fmt(posY + f4 + f11))
        sb.append(";setprop debug.oculus.headlock.translation.z ").append(fmt(posZ + f3 + f19))
        if (z3) {
            sb.append(";setprop debug.oculus.headlock.rotation.x ").append(fmt(rotX))
            sb.append(";setprop debug.oculus.headlock.rotation.y ").append(fmt(rotY))
            sb.append(";setprop debug.oculus.headlock.rotation.z ").append(fmt(rotZ))
        }
        val cmd = sb.toString()
        if (cmd != lastMoveCmd) {
            AdbSh.move(cmd)
            lastMoveCmd = cmd
        }
        velX = (velX * 0.85f) + (((tgtX - posX) / TICK) * 0.15f)
        velZ = (velZ * 0.85f) + (((tgtZ - posZ) / TICK) * 0.15f)
    }

    private fun engage() {
        if (!headlockOn) {
            headlockOn = true
            AdbSh.exec("setprop debug.oculus.headlock 1")
        }
    }

    @Synchronized
    fun forceRelease() {
        lastMoveCmd = ""
        posZ = 0f; posY = 0f; posX = 0f
        tgtZ = 0f; tgtY = 0f; tgtX = 0f
        velZ = 0f; velY = 0f; velX = 0f
        rotZ = 0f; rotY = 0f; rotX = 0f
        spinZ = 0f; spinY = 0f; spinX = 0f
        frozen = false
        if (!AdbSh.state.value.connected) {
            headlockOn = false
        } else if (headlockOn) {
            AdbSh.exec(HEADLOCK_OFF)
            headlockOn = false
        }
    }

    // ---- resets and actions

    @Synchronized
    fun resetPosition() {
        posZ = 0f; posY = 0f; posX = 0f
        tgtZ = 0f; tgtY = 0f; tgtX = 0f
        velZ = 0f; velY = 0f; velX = 0f
        rotZ = 0f; rotY = 0f; rotX = 0f
        spinZ = 0f; spinY = 0f; spinX = 0f
        flipping = false; flipPhase = 0f; frozen = false
        forceRelease()
        bump()
    }

    @Synchronized
    fun resetWorldScale() {
        latched[TINY_MONKE] = false
        latched[GIANT_MONKE] = false
        latched[TALL] = false
        latched[SHORT] = false
        latched[SIDE_SHIFT] = false
        curIpd = NEUTRAL_IPD; curVert = 0f; curHoriz = 0f
        lastScaleCmd = ""
        if (AdbSh.state.value.connected) AdbSh.exec(SCALE_NEUTRAL)
        bump()
    }

    @Synchronized
    fun resetAllMods() {
        val p = prefs()
        if (p != null) {
            val e = p.edit()
            for (f in ALL) if (f.type == AdbType.MOD_TOGGLE) e.putBoolean("m_${f.id}", false)
            e.apply()
        }
        latched.clear()
        clearInputs()
        hasRecall = false
        frozen = false
        orbitSet = false
        resetWorldScale()
        resetPosition()
        bump()
    }

    private fun neutralCommands(): List<String> {
        val cmds = ArrayList<String>()
        for (f in ALL) {
            if (f.type == AdbType.PROP_TOGGLE) cmds.add("setprop ${f.prop} ${f.offVal}")
            else if (f.type == AdbType.PROP_CHOICE && f.def < f.values.size) cmds.add("setprop ${f.prop} ${f.values[f.def]}")
        }
        cmds.add("setprop debug.oculus.headlock.translation.x 0")
        cmds.add("setprop debug.oculus.headlock.translation.y 0")
        cmds.add("setprop debug.oculus.headlock.translation.z 0")
        cmds.add("setprop debug.oculus.headlock.rotation.x 0")
        cmds.add("setprop debug.oculus.headlock.rotation.y 0")
        cmds.add("setprop debug.oculus.headlock.rotation.z 0")
        cmds.add("setprop debug.oculus.headlock 0")
        cmds.add("setprop debug.oculus.ipd 0.0640")
        cmds.add("setprop debug.oculus.vertOffsetMeters 0.0000")
        cmds.add("setprop debug.oculus.horizOffsetMeters 0.0000")
        return cmds
    }

    @Synchronized
    private fun resetAllProps() {
        val p = prefs() ?: return
        val e = p.edit()
        for (f in ALL) {
            if (f.type == AdbType.PROP_TOGGLE) e.putBoolean("p_${f.id}", false)
            else if (f.type == AdbType.PROP_CHOICE) e.putInt("pc_${f.id}", f.def)
        }
        e.apply()
        if (AdbSh.state.value.connected) {
            neutralCommands().chunked(12).forEach { AdbSh.exec(it.joinToString(";")) }
        }
        headlockOn = false
        lastMoveCmd = ""
        lastScaleCmd = ""
        bump()
    }

    @Synchronized
    private fun fullReset() {
        resetAllMods()
        resetAllProps()
    }

    /** Resets every pref and local engine field, and returns the one shell line that undoes all prop/headlock/scale state. */
    private fun cleanupAll(): String {
        val p = prefs()
        if (p != null) {
            val e = p.edit()
            for (f in ALL) {
                when (f.type) {
                    AdbType.MOD_TOGGLE -> e.putBoolean("m_${f.id}", false)
                    AdbType.PROP_TOGGLE -> e.putBoolean("p_${f.id}", false)
                    AdbType.PROP_CHOICE -> e.putInt("pc_${f.id}", f.def)
                    else -> {}
                }
            }
            e.apply()
        }
        latched.clear()
        clearInputs()
        hasRecall = false; frozen = false; orbitSet = false; flipping = false
        posZ = 0f; posY = 0f; posX = 0f
        tgtZ = 0f; tgtY = 0f; tgtX = 0f
        velZ = 0f; velY = 0f; velX = 0f
        rotZ = 0f; rotY = 0f; rotX = 0f
        spinZ = 0f; spinY = 0f; spinX = 0f
        curIpd = NEUTRAL_IPD; curVert = 0f; curHoriz = 0f
        headlockOn = false
        lastMoveCmd = ""
        lastScaleCmd = ""
        return neutralCommands().joinToString(";")
    }

    fun reconnectAsync(ctx: Context) {
        val c = ctx.applicationContext
        Thread({
            AdbSh.disconnect()
            runBlocking { AdbSh.connect(c, false) }
        }, "ge-adb-reconnect").apply { isDaemon = true }.start()
    }

    private fun sleepWifi(ms: Int) {
        if (!AdbSh.state.value.connected) return
        val sec = if (ms % 1000 == 0) (ms / 1000).toString() else String.format(Locale.US, "%.3f", ms / 1000f)
        AdbSh.exec("(svc wifi disable; sleep $sec; svc wifi enable) >/dev/null 2>&1 &")
    }

    private fun startPulse() {
        if (pulsing) { notice("Already pulsing"); return }
        pulsing = true
        notice("Pulse mode on")
        Thread({
            var n = 0
            while (n < 10 && pulsing) {
                sleepWifi(700)
                try { Thread.sleep(2200L) } catch (e: InterruptedException) { break }
                n++
            }
            if (pulsing) { pulsing = false; notice("Pulse finished") }
        }, "ge-wifi-pulse").apply { isDaemon = true }.start()
    }

    private fun stopPulse() {
        if (!pulsing) return
        pulsing = false
        if (AdbSh.state.value.connected) AdbSh.exec("svc wifi enable")
        notice("Pulse stopped")
    }

    private fun copyCoords(ctx: Context, precise: Boolean) {
        val text = if (precise) coordStringPrecise() else coordString()
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Goldeneyes ADB menu", text))
            notice("Copied $text")
        }
    }

    fun action(ctx: Context, id: String) {
        val f = byId[id] ?: return
        when (id) {
            "sp_copy" -> copyCoords(ctx, false)
            "sp_copy_precise" -> copyCoords(ctx, true)
            "sp_reset" -> { resetPosition(); notice("Coordinates zeroed") }
            "st_reset_pos" -> { resetPosition(); notice("Position reset") }
            "st_reset_scale" -> { resetWorldScale(); notice("Scale reset") }
            "st_reset_mods" -> { resetAllMods(); notice("All mods disarmed") }
            "st_reset_all" -> { fullReset(); notice("Full reset") }
            "st_relearn" -> { AdbInput.relearn(); notice("Press A then X") }
            "st_reconnect" -> { reconnectAsync(ctx); notice("Reconnecting shell") }
            "st_overlay_off" -> {
                disable(ctx)
                notice("Goldeneyes ADB menu off")
            }
            "op_ping_micro" -> { sleepWifi(250); notice("Blip 250ms") }
            "op_ping_short" -> { sleepWifi(1000); notice("Blip 1s") }
            "op_ping_med" -> { sleepWifi(3000); notice("Blip 3s") }
            "op_ping_long" -> { sleepWifi(6000); notice("Blip 6s") }
            "op_ping_pulse" -> startPulse()
            "op_ping_stop" -> stopPulse()
            else -> if (f.cmd.isNotBlank()) {
                AdbSh.exec(f.cmd)
                notice(f.title)
            }
        }
        bump()
    }

    // ---- live values

    fun coordString(): String = String.format(Locale.US, "%.2f, %.2f, %.2f", posX, posY, posZ)

    fun coordStringPrecise(): String =
        String.format(Locale.US, "X %.4f  Y %.4f  Z %.4f", posX, posY, posZ)

    fun directionLabel(): String {
        if (frozen) return "Frozen"
        val dx = tgtX - posX
        val dy = tgtY - posY
        val dz = tgtZ - posZ
        val ax = Math.abs(dx)
        val ay = Math.abs(dy)
        val az = Math.abs(dz)
        if (Math.max(ax, Math.max(ay, az)) < 0.002f) return "Idle"
        if (az < ax || az < ay) return if (ax >= ay) (if (dx > 0f) "Right" else "Left") else (if (dy > 0f) "Up" else "Down")
        return if (dz < 0f) "Forward" else "Back"
    }

    fun armedCount(): Int = ALL.count { it.type == AdbType.MOD_TOGGLE && isOn(it.id) }

    fun firingCount(): Int = ALL.count { it.type == AdbType.MOD_TOGGLE && firing(it.id) }

    fun activeSummary(): String {
        val a = armedCount()
        return if (a == 0) "none armed" else "$a armed, ${firingCount()} firing"
    }

    fun firingNow(): String {
        val sb = StringBuilder()
        val seen = HashSet<String>()
        for (f in ALL) {
            if (f.type == AdbType.MOD_TOGGLE && firing(f.id) && seen.add(f.id)) {
                if (sb.isNotEmpty()) sb.append(", ")
                sb.append(f.title)
            }
        }
        return if (sb.isEmpty()) "nothing" else sb.toString()
    }

    fun headlockActive(): Boolean = headlockOn

    fun infoValue(id: String): String = when (id) {
        "st_i_conn" -> {
            val s = AdbSh.state.value
            if (s.connected) "connected (${s.note})" else s.note
        }
        "st_i_firing" -> firingNow()
        "st_i_headlock" -> if (headlockOn) "ON (mod firing)" else "off"
        "st_i_input" -> lastInputLabel
        "st_i_armed" -> activeSummary()
        "sp_i_coords" -> coordString()
        "sp_i_precise" -> coordStringPrecise()
        "sp_i_dir" -> directionLabel()
        "sp_i_state" -> if (firing(STUMP_SIM)) "walking " + directionLabel() else "hold RT and LT"
        "pl_i_how" -> "ADB long arms removed. Real long arms: gtagmenu.js (Arm Reach), no headlock"
        "pl_i_scale" -> scaleStatus() + if (headlockOn) "  (headlock on)" else ""
        "op_i_net" -> "drops YOUR link briefly, they see lag"
        "op_i_pulse" -> if (pulsing) "pulsing" else "idle"
        "st_i_count" -> "$featureCount features"
        "st_i_build" -> "Goldeneyes ADB menu 2.0.8"
        else -> ""
    }

    private fun clampI(i: Int, n: Int): Int = if (i < 0) 0 else if (i >= n) n - 1 else i

    private fun fmt(v0: Float): String {
        var f = v0
        if (f.isNaN() || f.isInfinite()) f = 0f
        if (f > 1000000f) f = 1000000f
        if (f < -1000000f) f = -1000000f
        return String.format(Locale.US, "%.4f", f)
    }

    private fun wrap(v0: Float): Float {
        var f = v0
        while (f >= 360f) f -= 360f
        while (f <= -360f) f += 360f
        return f
    }

    private fun clampF(f: Float, lo: Float, hi: Float): Float = if (f < lo) lo else if (f > hi) hi else f

    private fun cap(f: Float): Float = if (f > 40f) 40f else if (f < -40f) -40f else f
}
