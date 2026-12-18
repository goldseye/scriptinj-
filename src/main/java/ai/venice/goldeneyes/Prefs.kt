package ai.venice.goldeneyes

import android.content.Context

/** One small prefs file for the interface only. Wireless keeps its own. */
object Prefs {
    private const val NAME = "ge_ui"

    private fun p(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun dark(ctx: Context): Boolean = p(ctx).getBoolean("dark", true)
    fun setDark(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("dark", v).apply() }

    fun sound(ctx: Context): Boolean = p(ctx).getBoolean("sound", true)
    fun setSound(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("sound", v).apply() }

    /** 0 gold, 1 ice, 2 jade, 3 rose, 4 violet. */
    fun accent(ctx: Context): Int = p(ctx).getInt("accent", 0).coerceIn(0, ACCENT_COUNT - 1)
    fun setAccent(ctx: Context, v: Int) { p(ctx).edit().putInt("accent", v.coerceIn(0, ACCENT_COUNT - 1)).apply() }
    const val ACCENT_COUNT = 5

    /** 0 normal, 1 large, 2 huge. */
    fun textSize(ctx: Context): Int = p(ctx).getInt("textsize", 0).coerceIn(0, 2)
    fun setTextSize(ctx: Context, v: Int) { p(ctx).edit().putInt("textsize", v.coerceIn(0, 2)).apply() }

    /** True when a patched copy goes to the installer by default. */
    fun installAfterBuild(ctx: Context): Boolean = p(ctx).getBoolean("install_after_build", true)
    fun setInstallAfterBuild(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("install_after_build", v).apply() }

    /** 0 basic, 1 balanced, 2 max. Hiding is always on; this sets extra depth. */
    fun stealth(ctx: Context): Int = p(ctx).getInt("stealth", 1).coerceIn(0, 2)
    fun setStealth(ctx: Context, v: Int) { p(ctx).edit().putInt("stealth", v).apply() }

    /** File name of the script the patch and spawn screens load. */
    fun defaultScript(ctx: Context): String =
        p(ctx).getString("default", "tomahawk.js") ?: "tomahawk.js"
    fun setDefaultScript(ctx: Context, v: String) { p(ctx).edit().putString("default", v).apply() }

    /** Milliseconds between launch and the guard arming. */
    fun delay(ctx: Context): Int = p(ctx).getInt("delay", 6000).coerceIn(0, 20_000)
    fun setDelay(ctx: Context, v: Int) { p(ctx).edit().putInt("delay", v.coerceIn(0, 20_000)).apply() }

    /** True while root-only buttons and sections stay hidden. On by default without root. */
    fun hideRoot(ctx: Context): Boolean = p(ctx).getBoolean("hide_root", true)
    fun setHideRoot(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("hide_root", v).apply() }

    /** True after the shipped presets were copied once. */
    fun seeded(ctx: Context): Boolean = p(ctx).getBoolean("seeded", false)
    fun setSeeded(ctx: Context) { p(ctx).edit().putBoolean("seeded", true).apply() }
}
