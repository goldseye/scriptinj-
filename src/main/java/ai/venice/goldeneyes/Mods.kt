package ai.venice.goldeneyes

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.RandomAccessFile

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
    private const val ELF_HEADER = 64

    fun dir(ctx: Context): File = File(ctx.filesDir, "mods").apply { mkdirs() }

    fun isModName(name: String): Boolean =
        name.endsWith(".so", ignoreCase = true) || name.endsWith(".dll", ignoreCase = true)

    fun list(ctx: Context): List<File> =
        dir(ctx).listFiles()?.filter { it.isFile && isModName(it.name) }
            ?.sortedBy { it.name.lowercase() } ?: emptyList()

    private fun u16(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)

    private fun u32(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xff) or
            ((b[o + 1].toLong() and 0xff) shl 8) or
            ((b[o + 2].toLong() and 0xff) shl 16) or
            ((b[o + 3].toLong() and 0xff) shl 24)

    private fun i64(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xff) or
            ((b[o + 1].toLong() and 0xff) shl 8) or
            ((b[o + 2].toLong() and 0xff) shl 16) or
            ((b[o + 3].toLong() and 0xff) shl 24) or
            ((b[o + 4].toLong() and 0xff) shl 32) or
            ((b[o + 5].toLong() and 0xff) shl 40) or
            ((b[o + 6].toLong() and 0xff) shl 48) or
            ((b[o + 7].toLong() and 0xff) shl 56)

    private fun readHeader(f: File): ByteArray? {
        val h = ByteArray(ELF_HEADER)
        return runCatching {
            RandomAccessFile(f, "r").use { r ->
                var n = 0
                while (n < h.size) {
                    val got = r.read(h, n, h.size - n)
                    if (got < 0) break
                    n += got
                }
                if (n < h.size) null else h
            }
        }.getOrNull()
    }

    private fun startsWithElf(b: ByteArray): Boolean =
        b.size >= 6 && b[0] == 0x7f.toByte() && b[1] == 0x45.toByte() &&
            b[2] == 0x4c.toByte() && b[3] == 0x46.toByte()

    /**
     * Null when the file is a whole 64-bit little-endian AArch64 ELF shared
     * library; otherwise a reason the user can act on. The header checks alone
     * would accept a truncated download, which only fails later in the game.
     */
    fun problem(f: File, displayName: String = f.name): String? {
        val raw = displayName
        val len = f.length()
        if (len < ELF_HEADER) return "$raw is too small to be a mod."
        val h = readHeader(f) ?: return "$raw could not be read. copy the mod file again."
        if (!startsWithElf(h)) {
            if (h[0] == 0x4d.toByte() && h[1] == 0x5a.toByte()) {
                return "$raw is a mod made for a PC game. Goldeneyes only loads mods made for Quest (.dll or .so)."
            }
            return "$raw is not a Quest mod. pick a .dll or .so file made for Quest."
        }
        // ELFCLASS64 and ELFDATA2LSB. 32-bit mods and big-endian mods cannot
        // load in a 64-bit little-endian Quest game process.
        if (h[4].toInt() != 2 || h[5].toInt() != 1) {
            return "$raw is not made for Quest. pick a 64-bit Quest mod (.dll or .so)."
        }
        val machine = u16(h, 18)
        if (machine != 0xb7) {
            return "$raw is not made for Quest. pick a 64-bit Quest mod (.dll or .so)."
        }
        // ET_DYN (3): shared libraries. ET_EXEC and ET_REL cannot be loaded as
        // a mod library by the linker.
        if (u16(h, 16) != 3) {
            return "$raw is not a shared mod library. pick a .dll or .so shared library made for Quest."
        }
        val ehSize = u16(h, 52)
        val phEnt = u16(h, 54)
        val phNum = u16(h, 56)
        val phOff = i64(h, 32)
        if (ehSize != ELF_HEADER || phEnt != 56 || phNum <= 0 || phNum > 4096) {
            return "$raw is damaged or incomplete. copy the mod file again."
        }
        val tableSize = phEnt.toLong() * phNum
        if (phOff < 0 || phOff > len - tableSize) {
            return "$raw is damaged or incomplete. copy the mod file again."
        }
        var loads = 0
        var dynamic = 0
        val ph = ByteArray(56)
        val bad = runCatching {
            RandomAccessFile(f, "r").use { r ->
                r.seek(phOff)
                for (i in 0 until phNum) {
                    r.readFully(ph)
                    val type = u32(ph, 0)
                    if (type == 1L) {
                        loads++
                        val off = i64(ph, 8)
                        val fileSz = i64(ph, 32)
                        if (off < 0 || fileSz < 0 || off > len - fileSz) return@runCatching true
                    } else if (type == 2L) {
                        dynamic++
                        val off = i64(ph, 8)
                        val fileSz = i64(ph, 32)
                        if (off < 0 || fileSz < 0 || off > len - fileSz) return@runCatching true
                    }
                }
                false
            }
        }.getOrDefault(true)
        if (bad || loads == 0 || dynamic == 0) {
            return "$raw is damaged or incomplete. copy the mod file again."
        }
        return null
    }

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
     * assemblies (MZ), other non-ELF files and damaged files are refused with a
     * reason the user can act on. The file is copied to a temporary file first,
     * so a large import does not need to fit in memory. Returns the new file
     * name, or null and the reason.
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
        val dir = dir(ctx)
        dir.mkdirs()
        // Remove partial files left by a stopped import. They never show in
        // the list, but they would take space in the mods folder.
        runCatching {
            val cutoff = System.currentTimeMillis() - 60 * 60 * 1000L
            dir.listFiles { f ->
                f.isFile && f.name.startsWith(".import-") && f.name.endsWith(".part") && f.lastModified() < cutoff
            }?.forEach { it.delete() }
        }
        val tmp = File(dir, ".import-${System.nanoTime()}.part")
        var err: String?
        var valid = false
        try {
            val input = ctx.contentResolver.openInputStream(uri)
            if (input == null) {
                err = "the app could not open this file. try again."
            } else {
                var tooBig = false
                input.use { i ->
                    tmp.outputStream().use { o ->
                        val buf = ByteArray(16384)
                        var total = 0L
                        while (true) {
                            val n = i.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_BYTES) {
                                tooBig = true
                                break
                            }
                            o.write(buf, 0, n)
                        }
                    }
                }
                if (tooBig) {
                    err = "this file is too large. the limit is 128 MB."
                } else {
                    err = problem(tmp, raw)
                    valid = err == null
                }
            }
        } catch (e: Throwable) {
            err = "the app could not save the mod: ${e.message ?: "no details"}"
            valid = false
        } finally {
            if (!valid) tmp.delete()
        }
        if (!valid) return null to (err ?: "the app could not import this mod.")
        var name = "$stemName$ext"
        var n = 1
        while (File(dir, name).exists()) {
            name = "$stemName-$n$ext"
            n++
        }
        val target = File(dir, name)
        var targetCreated = false
        val saved = runCatching {
            if (!tmp.renameTo(target)) {
                if (target.exists()) throw IllegalStateException("the mod file name is already in use")
                targetCreated = true
                tmp.copyTo(target, overwrite = false)
                tmp.delete()
            }
        }
        if (saved.isFailure) {
            if (targetCreated) runCatching { target.delete() }
            tmp.delete()
            return null to "the app could not save the mod: ${saved.exceptionOrNull()?.message ?: "no details"}"
        }
        return name to null
    }
}
