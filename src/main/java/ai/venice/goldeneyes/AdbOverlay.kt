package ai.venice.goldeneyes

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * The in-game Goldeneyes game menu overlay, built with plain views so it
 * stays light on the headset. It can be closed at any time and reopened
 * with the open-key (default A); it is optional, the same features are on
 * the app page.
 */
class AdbOverlay(private val ctx: Context, private val onClose: () -> Unit) {
    val root = FrameLayout(ctx)
    private val dm = ctx.resources.displayMetrics
    private fun dp(v: Int) = (v * dm.density).toInt()

    private val gold = Color.parseColor("#E8B44A")
    private val ink = Color.parseColor("#F4EFE4")
    private val muted = Color.parseColor("#989283")
    private val panel = Color.parseColor("#24242B")
    private val chipBg = Color.parseColor("#34343E")
    private val darkInk = Color.parseColor("#141418")
    private val bg = Color.parseColor("#F0141418")

    private var tab = 0
    private val content = LinearLayout(ctx)
    private val tabRow = LinearLayout(ctx)
    private val footer = TextView(ctx)
    private val openKeyView = TextView(ctx)
    private val infoViews = HashMap<String, TextView>()
    private val switches = HashMap<String, Switch>()
    private val keyChips = HashMap<String, TextView>()
    private val handler = Handler(Looper.getMainLooper())
    private var updating = false

    private val ticker = object : Runnable {
        override fun run() {
            refreshLive()
            handler.postDelayed(this, 450L)
        }
    }

    init {
        root.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor(bg)
            setStroke(dp(2), Color.parseColor("#99E8B44A"))
        }
        root.isClickable = true

        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(12))
        }
        root.addView(outer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(ctx).apply {
            text = "Goldeneyes game menu"
            setTextColor(gold)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        }
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val close = TextView(ctx).apply {
            text = "✕"
            setTextColor(ink)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(dp(12), dp(4), dp(8), dp(6))
            setOnClickListener { onClose() }
        }
        header.addView(close)
        outer.addView(header)

        openKeyView.apply {
            setTextColor(muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(2), 0, dp(8))
        }
        outer.addView(openKeyView)

        val tabScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        tabRow.orientation = LinearLayout.HORIZONTAL
        tabScroll.addView(tabRow)
        outer.addView(tabScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(ctx).apply {
            setPadding(0, dp(8), 0, 0)
        }
        content.orientation = LinearLayout.VERTICAL
        scroll.addView(content)
        outer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        footer.apply {
            setTextColor(muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(Typeface.MONOSPACE)
            setPadding(0, dp(6), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        outer.addView(footer)

        buildTabs()
        render()
    }

    fun params(): WindowManager.LayoutParams {
        val w = Math.min(dp(880), dm.widthPixels - dp(24)).coerceAtLeast(dp(420))
        val h = Math.min(dp(600), dm.heightPixels - dp(24)).coerceAtLeast(dp(340))
        return WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }
    }

    fun startTicker() { handler.post(ticker) }
    fun stopTicker() { handler.removeCallbacks(ticker) }

    private fun label(t: String, color: Int, size: Float, bold: Boolean = false): TextView = TextView(ctx).apply {
        text = t
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun card(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(11), dp(8), dp(11), dp(8))
        background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(panel) }
    }

    private fun addCard(v: View) {
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = dp(5)
        content.addView(v, lp)
    }

    private fun buildTabs() {
        tabRow.removeAllViews()
        AdbMenu.TAB_NAMES.forEachIndexed { i, name ->
            val tv = TextView(ctx).apply {
                text = name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(dp(13), dp(7), dp(13), dp(7))
                setTextColor(if (i == tab) darkInk else ink)
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(if (i == tab) gold else panel)
                }
                setOnClickListener {
                    if (tab != i) {
                        tab = i
                        buildTabs()
                        render()
                    }
                }
            }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginEnd = dp(6)
            tabRow.addView(tv, lp)
        }
    }

    private fun render() {
        content.removeAllViews()
        infoViews.clear()
        switches.clear()
        keyChips.clear()
        for (f in AdbMenu.TABS[tab]) {
            when (f.type) {
                AdbType.SECTION -> {
                    val tv = label(f.title, gold, 11f, true)
                    tv.letterSpacing = 0.12f
                    tv.setPadding(dp(2), dp(8), 0, dp(3))
                    content.addView(tv)
                }
                AdbType.INFO -> {
                    val row = card()
                    row.orientation = LinearLayout.HORIZONTAL
                    row.gravity = Gravity.CENTER_VERTICAL
                    row.addView(label(f.title, muted, 12f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    val value = label(AdbMenu.infoValue(f.id), gold, 11f).apply {
                        typeface = Typeface.MONOSPACE
                        gravity = Gravity.END
                    }
                    row.addView(value)
                    infoViews[f.id] = value
                    addCard(row)
                }
                AdbType.PROP_TOGGLE, AdbType.MOD_TOGGLE -> {
                    val isMod = f.type == AdbType.MOD_TOGGLE
                    val row = card()
                    row.orientation = LinearLayout.HORIZONTAL
                    row.gravity = Gravity.CENTER_VERTICAL
                    val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                    col.addView(label(f.title, ink, 13f, true))
                    col.addView(label(f.desc, muted, 10f))
                    row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    if (isMod) {
                        val chip = label("key " + AdbInput.chip(AdbMenu.keyOf(f)), gold, 11f, true).apply {
                            typeface = Typeface.MONOSPACE
                            setPadding(dp(8), dp(5), dp(8), dp(5))
                            background = GradientDrawable().apply {
                                cornerRadius = dp(8).toFloat()
                                setColor(Color.TRANSPARENT)
                                setStroke(dp(1), gold)
                            }
                            setOnClickListener {
                                val keys = listOf(AdbInput.NONE) + AdbInput.KEYS
                                val cur = AdbMenu.keyOf(f)
                                val next = keys[(keys.indexOf(cur).coerceAtLeast(0) + 1) % keys.size]
                                AdbMenu.setKey(f, next)
                                text = "key " + AdbInput.chip(next)
                            }
                        }
                        val clp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        clp.marginEnd = dp(8)
                        row.addView(chip, clp)
                        keyChips[f.id] = chip
                    }
                    val sw = Switch(ctx)
                    sw.isChecked = if (isMod) AdbMenu.isOn(f.id) else AdbMenu.propOn(f)
                    sw.setOnCheckedChangeListener { _, checked ->
                        if (updating) return@setOnCheckedChangeListener
                        if (isMod) AdbMenu.setMod(f, checked) else AdbMenu.setProp(f, checked)
                    }
                    row.addView(sw)
                    switches[f.id] = sw
                    addCard(row)
                }
                AdbType.PROP_CHOICE, AdbType.MOD_CHOICE -> {
                    val isMod = f.type == AdbType.MOD_CHOICE
                    val col = card()
                    col.addView(label(f.title, ink, 13f, true))
                    col.addView(label(f.desc, muted, 10f))
                    val cur = if (isMod) AdbMenu.choice(f.id, f.def) else AdbMenu.propChoice(f)
                    val chips = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                    f.labels.forEachIndexed { i, lab ->
                        val tv = TextView(ctx).apply {
                            text = lab
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                            setPadding(dp(10), dp(5), dp(10), dp(5))
                            setTextColor(if (i == cur) darkInk else ink)
                            background = GradientDrawable().apply {
                                cornerRadius = dp(12).toFloat()
                                setColor(if (i == cur) gold else chipBg)
                            }
                            setOnClickListener {
                                if (isMod) AdbMenu.setModChoice(f, i) else AdbMenu.setPropChoice(f, i)
                                render()
                            }
                        }
                        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        lp.marginEnd = dp(5)
                        lp.topMargin = dp(6)
                        chips.addView(tv, lp)
                    }
                    val hs = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
                    hs.addView(chips)
                    col.addView(hs)
                    addCard(col)
                }
                AdbType.ACTION -> {
                    val row = card()
                    row.orientation = LinearLayout.HORIZONTAL
                    row.gravity = Gravity.CENTER_VERTICAL
                    row.isClickable = true
                    val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                    col.addView(label(f.title, ink, 13f, true))
                    col.addView(label(f.desc, muted, 10f))
                    row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    if (f.inGame) {
                        val chip = label("key " + AdbInput.chip(AdbMenu.keyOf(f)), gold, 11f, true).apply {
                            typeface = Typeface.MONOSPACE
                            setPadding(dp(8), dp(5), dp(8), dp(5))
                            background = GradientDrawable().apply {
                                cornerRadius = dp(8).toFloat()
                                setColor(Color.TRANSPARENT)
                                setStroke(dp(1), gold)
                            }
                            setOnClickListener {
                                val keys = listOf(AdbInput.NONE) + AdbInput.KEYS
                                val cur = AdbMenu.keyOf(f)
                                val next = keys[(keys.indexOf(cur).coerceAtLeast(0) + 1) % keys.size]
                                AdbMenu.setKey(f, next)
                                text = "key " + AdbInput.chip(next)
                            }
                        }
                        val clp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        clp.marginEnd = dp(8)
                        row.addView(chip, clp)
                        keyChips[f.id] = chip
                    }
                    row.addView(label("›", gold, 20f, true))
                    row.setOnClickListener {
                        AdbMenu.action(ctx, f.id)
                        render()
                    }
                    addCard(row)
                }
            }
        }
        refreshLive()
    }

    private fun refreshLive() {
        updating = true
        try {
            footer.text = "shell: ${AdbMenu.shellModeLabel()}  ·  ${AdbMenu.activeSummary()}\n" +
                "open key: ${AdbInput.chip(AdbMenu.openKey)}  ·  ${AdbMenu.linkLabel()}"
            for ((id, tv) in infoViews) tv.text = AdbMenu.infoValue(id)
            for ((id, sw) in switches) {
                val f = AdbMenu.TABS[tab].firstOrNull { it.id == id }
                val on = if (f != null && f.type == AdbType.PROP_TOGGLE) AdbMenu.propOn(f) else AdbMenu.isOn(id)
                if (sw.isChecked != on) sw.isChecked = on
            }
            for ((id, chip) in keyChips) {
                val f = AdbMenu.TABS[tab].firstOrNull { it.id == id } ?: continue
                val want = "key " + AdbInput.chip(AdbMenu.keyOf(f))
                if (chip.text != want) chip.text = want
            }
        } finally {
            updating = false
        }
    }
}
