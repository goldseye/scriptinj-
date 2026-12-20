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

    private fun toggleSet(ctx: Context, key: String, name: String): Boolean {
        val set = p(ctx).getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
        val now = if (name in set) { set.remove(name); false } else { set.add(name); true }
        p(ctx).edit().putStringSet(key, set).apply()
        return now
    }

    /** Mod file names the user pinned to the top of mod lists. */
    fun pinnedMods(ctx: Context): Set<String> =
        p(ctx).getStringSet("pin_mods", emptySet())?.toSet() ?: emptySet()
    fun togglePinnedMod(ctx: Context, name: String): Boolean = toggleSet(ctx, "pin_mods", name)
    fun removePinnedMod(ctx: Context, name: String) {
        val set = pinnedMods(ctx).toMutableSet()
        if (set.remove(name)) p(ctx).edit().putStringSet("pin_mods", set).apply()
    }
    fun renamePinnedMod(ctx: Context, from: String, to: String) {
        val set = pinnedMods(ctx).toMutableSet()
        if (!set.remove(from)) return
        set.add(to)
        p(ctx).edit().putStringSet("pin_mods", set).apply()
    }

    /** Game package names pinned to the top of the game picker. */
    fun pinnedGames(ctx: Context): Set<String> =
        p(ctx).getStringSet("pin_games", emptySet())?.toSet() ?: emptySet()
    fun togglePinnedGame(ctx: Context, pkg: String) { toggleSet(ctx, "pin_games", pkg) }

    /** Mod file names in the saved mod list, in their load order. */
    fun savedModList(ctx: Context): List<String> =
        p(ctx).getString("saved_mod_list", "")?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
    fun setSavedModList(ctx: Context, names: List<String>) {
        p(ctx).edit().putString("saved_mod_list", names.joinToString("\n")).apply()
    }
    fun clearSavedModList(ctx: Context) { p(ctx).edit().remove("saved_mod_list").apply() }
    fun removeSavedMod(ctx: Context, name: String) {
        val list = savedModList(ctx)
        if (name in list) setSavedModList(ctx, list.filter { it != name })
    }
    fun renameSavedMod(ctx: Context, from: String, to: String) {
        val list = savedModList(ctx)
        val next = list.map { if (it == from) to else it }.distinct()
        if (next != list) setSavedModList(ctx, next)
    }
}
