package ai.venice.goldeneyes

/**
 * Reads the headset's controller events from `getevent -lt` text lines and
 * turns them into button presses and stick values. Triggers can arrive as
 * BTN_TR2 / BTN_TL2 buttons or as analog ABS_RZ / ABS_Z axes, depending on
 * the controller firmware, so both paths are decoded.
 */
object AdbInput {
    const val NONE = 0
    const val RT = 1
    const val LT = 2
    const val RG = 3
    const val LG = 4
    const val A = 5
    const val B = 6
    const val X = 7
    const val Y = 8
    const val RSTICK = 9
    const val LSTICK = 10
    const val RT_LT = 11

    val KEYS = listOf(RT, LT, RG, LG, A, B, X, Y, RSTICK, LSTICK, RT_LT)

    /** (key code, down) */
    var onKey: (Int, Boolean) -> Unit = { _, _ -> }

    /** (left x, left y, right x, right y), normalized to -1..1 */
    var onStick: (Float, Float, Float, Float) -> Unit = { _, _, _, _ -> }

    @Volatile private var nodeLeft: String? = null
    @Volatile private var nodeRight: String? = null
    private var axMax = 255L
    private var rTrigOn = false
    private var lTrigOn = false
    private var lx = 0f
    private var ly = 0f
    private var rx = 0f
    private var ry = 0f

    fun start() {
        AdbSh.startEventReader("getevent -lt") { line -> parse(line) }
    }

    fun stop() {
        AdbSh.stopEventReader()
    }

    /** Forget the left/right controller node guess; the next press teaches it. */
    fun relearn() {
        nodeLeft = null
        nodeRight = null
    }

    fun label(code: Int): String = when (code) {
        RT -> "Right Trigger"
        LT -> "Left Trigger"
        RG -> "Right Grip"
        LG -> "Left Grip"
        A -> "A Button"
        B -> "B Button"
        X -> "X Button"
        Y -> "Y Button"
        RSTICK -> "R Stick"
        LSTICK -> "L Stick"
        RT_LT -> "RT + LT"
        else -> "None"
    }

    fun chip(code: Int): String = when (code) {
        RT -> "RT"
        LT -> "LT"
        RG -> "RG"
        LG -> "LG"
        A -> "A"
        B -> "B"
        X -> "X"
        Y -> "Y"
        RSTICK -> "R3"
        LSTICK -> "L3"
        RT_LT -> "RT+LT"
        else -> "none"
    }

    fun parse(line: String) {
        val nodeIdx = line.indexOf("/dev/input/")
        val node = if (nodeIdx >= 0) {
            val colon = line.indexOf(':', nodeIdx)
            if (colon > nodeIdx) line.substring(nodeIdx, colon) else null
        } else null
        val tok = line.trim().split(WS)
        var type: String? = null
        var code: String? = null
        var value: String? = null
        var i = 0
        while (i < tok.size) {
            if (tok[i].startsWith("EV_")) {
                type = tok[i]
                code = tok.getOrNull(i + 1)
                value = tok.getOrNull(i + 2)
                break
            }
            i++
        }
        if (type == null || code == null || value == null) return

        if (type == "EV_KEY") {
            val down = value == "DOWN"
            val up = value == "UP"
            if (!down && !up) return
            learnNode(node, code)
            val k = mapKey(code, node) ?: return
            onKey(k, down)
        } else if (type == "EV_ABS") {
            val raw = value.trim().toLongOrNull(16) ?: return
            // getevent prints signed axis values as 32-bit hex (hat -1 is ffffffff).
            val v = if (raw >= 0x80000000L) raw - 0x100000000L else raw
            if (code == "ABS_HAT0X" || code == "ABS_HAT0Y") {
                val hv = when (v) { 1L -> 1f; -1L -> -1f; else -> 0f }
                if (code == "ABS_HAT0X") lx = hv else ly = hv
                onStick(lx, ly, rx, ry)
                return
            }
            if (v > axMax) axMax = v
            val mx = axisMax()
            val f = v.toFloat() / mx
            if (code == "ABS_RZ" || code == "ABS_GAS") {
                val now = if (!rTrigOn) f > 0.55f else f > 0.35f
                if (now != rTrigOn) {
                    rTrigOn = now
                    onKey(RT, now)
                }
                return
            }
            if (code == "ABS_Z" || code == "ABS_BRAKE") {
                val now = if (!lTrigOn) f > 0.55f else f > 0.35f
                if (now != lTrigOn) {
                    lTrigOn = now
                    onKey(LT, now)
                }
                return
            }
            val norm = norm(v)
            val rightNode = node != null && node == nodeRight
            when (code) {
                "ABS_X" -> if (rightNode) rx = dead(norm) else lx = dead(norm)
                "ABS_Y" -> if (rightNode) ry = dead(norm) else ly = dead(norm)
                "ABS_RX" -> rx = dead(norm)
                "ABS_RY" -> ry = dead(norm)
                else -> return
            }
            onStick(lx, ly, rx, ry)
        }
    }

    private fun axisMax(): Float = when {
        axMax > 4096L -> 65535f
        axMax > 255L -> 4095f
        else -> 255f
    }

    private fun norm(v: Long): Float {
        val f = axisMax() / 2.0f
        if (f <= 0f) return 0f
        return (v.toFloat() - f) / f
    }

    private fun dead(v: Float): Float = if (Math.abs(v) < 0.15f) 0f else v

    // Node learning matches the Delta reference bytecode: A/B (and BTN_A/B) teach
    // the right controller node, X/Y teach the left one.
    private fun learnNode(node: String?, code: String) {
        if (node == null) return
        if (nodeRight == null) {
            if (code == "BTN_SOUTH" || code == "BTN_EAST" || code == "BTN_A" || code == "BTN_B") nodeRight = node
        }
        if (nodeLeft == null) {
            if (code == "BTN_NORTH" || code == "BTN_WEST" || code == "BTN_X" || code == "BTN_Y") nodeLeft = node
        }
    }

    // Key names match Delta's mapKey (checked against its dex bytecode):
    // TR2/TL2 are grips, TR/TL are the triggers (told apart by node), and
    // TRIGGER_HAPPY1/2 are the right/left triggers. Stick clicks are kept as
    // their own keys so they can be bound separately.
    private fun mapKey(code: String, node: String?): Int? = when (code) {
        "BTN_TR2" -> RG
        "BTN_TL2" -> LG
        "BTN_SOUTH", "BTN_A", "KEY_A" -> A
        "BTN_EAST", "BTN_B", "KEY_B" -> B
        "BTN_NORTH", "BTN_X", "KEY_X" -> X
        "BTN_WEST", "BTN_Y", "KEY_Y" -> Y
        "BTN_THUMBL" -> LSTICK
        "BTN_THUMBR" -> RSTICK
        "BTN_TR" -> if (node != null && node == nodeLeft) LT else RT
        "BTN_TL" -> if (node != null && node == nodeRight) RT else LT
        "BTN_TRIGGER_HAPPY1" -> RT
        "BTN_TRIGGER_HAPPY2" -> LT
        else -> null
    }

    private val WS = Regex("\\s+")
}
