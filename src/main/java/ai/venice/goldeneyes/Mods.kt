package ai.venice.goldeneyes

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Native mod libraries ("dll mods") that the guard loads when a patched game
 * starts.
 *
 * Quest Unity games are IL2CPP: they cannot load managed .NET assemblies
 * without a .NET runtime. Native mods are ELF shared libraries, usually named
 * .so or .dll. They are embedded in the patched copy under lib/arm64-v8a and
 * loaded once the game engine is up, so the install extracts them where the
 * linker can reach them. Both .dll and .so names are accepted and kept, so a
 * mod that ships as a .dll file is still loaded as a native library.
 */
object Mods {
    const val MAX_BYTES = 128L * 1024 * 1024
    private const val PREFIX = "gemod_"

    fun dir(ctx: Context): File = File(ctx.filesDir, "mods").apply { mkdirs() }

    fun isModName(name: String): Boolean =
        name.endsWith(".so", ignoreCase = true) || name.endsWith(".dll", ignoreCase = true)

    fun list(ctx: Context): List<File> =
        dir(ctx).listFiles()?.filter { it.isFile && isModName(it.name) }
            ?.sortedBy { it.name.lowercase() } ?: emptyList()

    private fun elf64(bytes: ByteArray): Boolean =
        bytes.size >= 64 && bytes[0] == 0x7f.toByte() && bytes[1] == 0x45.toByte() &&
            bytes[2] == 0x4c.toByte() && bytes[3] == 0x46.toByte() && bytes[4] == 2.toByte() && bytes[5] == 1.toByte()

    /** True for an ELF64 little-endian AArch64 shared object: what Quest games can load. */
    private fun arm64(bytes: ByteArray): Boolean {
        if (!elf64(bytes)) return false
        val machine = (bytes[18].toInt() and 0xff) or ((bytes[19].toInt() and 0xff) shl 8)
        // ET_DYN (3): shared libraries and PIE executables. ET_EXEC and ET_REL
        // files import cleanly but the linker cannot load them as a library.
        val eType = (bytes[16].toInt() and 0xff) or ((bytes[17].toInt() and 0xff) shl 8)
        return machine == 0xb7 && eType == 3
    }

    fun isElf(f: File): Boolean = runCatching {
        val b = ByteArray(64)
        f.inputStream().use { input ->
            var n = 0
            while (n < b.size) {
                val r = input.read(b, n, b.size - n)
                if (r < 0) break
                n += r
            }
            arm64(b)
        }
    }.getOrDefault(false)

    private fun stem(raw: String): String {
        var s = raw.substringAfterLast('/').substringAfterLast('\\')
        for (ext in listOf(".so", ".dll")) {
            if (s.endsWith(ext, ignoreCase = true)) s = s.dropLast(ext.length)
        }
        val clean = s.replace(Regex("[^A-Za-z0-9_]"), "_").trim('_').take(40)
        return clean.ifBlank { "mod" }
    }

    /** Library name inside the patched apk, without the lib prefix and .so suffix. */
    fun libName(fileName: String): String = PREFIX + stem(fileName)

    /**
     * Copies a picked dll mod into the mods folder. Native arm64 libraries are
     * accepted with a .dll or .so name and keep their extension. Managed .NET
     * assemblies (MZ) and other non-ELF files are refused with a reason the
     * user can act on. Returns the new file name, or null and the reason.
     */
    fun importMod(ctx: Context, uri: Uri): Pair<String?, String?> {
        var picked = "mod.dll"
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (i >= 0) c.getString(i)?.takeIf { it.isNotBlank() }?.let { picked = it }
                }
            }
        }
        val raw = picked.substringAfterLast('/').substringAfterLast('\\')
        val safe = raw.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_').ifBlank { "mod.dll" }
        val lower = safe.lowercase()
        val ext = when {
            lower.endsWith(".dll") -> ".dll"
            lower.endsWith(".so") -> ".so"
            else -> ".so"
        }
        var stemName = if (lower.endsWith(".dll") || lower.endsWith(".so")) safe.dropLast(4) else safe
        stemName = stemName.trim('.', '_').ifBlank { "mod" }.take(50)
        var tooBig = false
        val bytes = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_BYTES) {
                        tooBig = true
                        return@use null
                    }
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }.getOrNull()
        if (tooBig) return null to "the picked dll is larger than 128 MB"
        if (bytes == null) return null to "could not read the picked dll"
        if (bytes.size < 64) return null to "the picked file is too small to be a dll mod"
        if (!elf64(bytes)) {
            val managed = bytes[0] == 0x4d.toByte() && bytes[1] == 0x5a.toByte()
            return null to if (managed)
                "$raw is a managed .NET dll: the dll loader loads native arm64 dll mods only. .NET dlls need MelonLoader's .NET runtime, which vr games do not have"
            else "$raw is not a native dll mod (.dll or .so arm64 library)"
        }
        if (!arm64(bytes)) return null to "$raw is not a 64-bit arm64 shared library: vr games load arm64 dll mods only"
        val dir = dir(ctx)
        var name = "$stemName$ext"
        var n = 1
        while (File(dir, name).exists()) {
            name = "$stemName-$n$ext"
            n++
        }
        val saved = runCatching { File(dir, name).writeBytes(bytes) }
        if (saved.isFailure) {
            return null to "could not save the dll: ${saved.exceptionOrNull()?.message ?: "unknown error"}"
        }
        return name to null
    }
}
