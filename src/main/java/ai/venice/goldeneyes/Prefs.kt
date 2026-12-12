package ai.venice.goldeneyes

import android.content.Context

/** One small prefs file for the interface only. Wireless keeps its own. */
object Prefs {
    private const val NAME = "ge_ui"

    private fun p(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun dark(ctx: Context): Boolean = p(ctx).getBoolean("dark", false)
    fun setDark(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("dark", v).apply() }

    fun sound(ctx: Context): Boolean = p(ctx).getBoolean("sound", true)
    fun setSound(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("sound", v).apply() }

    /** 0 off, 1 balanced, 2 max. */
    fun stealth(ctx: Context): Int = p(ctx).getInt("stealth", 1)
    fun setStealth(ctx: Context, v: Int) { p(ctx).edit().putInt("stealth", v).apply() }

    /** File name of the script the patch and spawn screens load. */
    fun defaultScript(ctx: Context): String =
        p(ctx).getString("default", "tomahawk.js") ?: "tomahawk.js"
    fun setDefaultScript(ctx: Context, v: String) { p(ctx).edit().putString("default", v).apply() }

    /** Milliseconds between launch and the guard arming. */
    fun delay(ctx: Context): Int = p(ctx).getInt("delay", 6000)
    fun setDelay(ctx: Context, v: Int) { p(ctx).edit().putInt("delay", v.coerceIn(0, 60_000)).apply() }
}
