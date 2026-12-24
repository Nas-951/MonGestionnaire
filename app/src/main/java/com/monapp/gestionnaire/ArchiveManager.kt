package com.monapp.gestionnaire

/*
 * ============================================================
 *  1) LECTURE / EXTRACTION D'ARCHIVES (zip, tar, 7z, gz, rar, iso)
 *  2) VISIONNEUSE IMAGES + LECTEUR VIDÉO/AUDIO
 *  3) RACINE ANDROID EN LECTURE (via su si téléphone rooté)
 * ============================================================
 */

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.*
import java.util.zip.ZipFile

data class ArchiveEntry(val path: String, val isDir: Boolean, val size: Long)

enum class ConflictPolicy { RENAME, SKIP, OVERWRITE }

private fun normPath(p: String) = p.replace('\\', '/')

/** Règles communes à tous les formats : destination, sélection, doublons, annulation. */
class ExtractContext(
    val destDir: File,
    val policy: ConflictPolicy = ConflictPolicy.RENAME,
    val only: Set<String>? = null,
    val onProgress: (Int, String) -> Unit = { _, _ -> },
    val isCancelled: () -> Boolean = { false },
    val password: String? = null
) {
    var count = 0
        private set
    var skipped = 0
        private set

    private val selected = only?.map { normPath(it).trimEnd('/') }

    fun abortIfCancelled() {
        if (isCancelled()) throw java.util.concurrent.CancellationException("Extraction annulée")
    }

    private fun wants(name: String): Boolean {
        val sel = selected ?: return true
        val n = normPath(name).trimEnd('/')
        return sel.any { n == it || n.startsWith("$it/") }
    }

    fun dir(name: String) {
        abortIfCancelled()
        if (only == null) ArchiveManager.safeDest(destDir, name)?.mkdirs()
    }

    /** Fichier de sortie à écrire, ou null s'il faut l'ignorer. */
    fun fileFor(name: String): File? {
        abortIfCancelled()
        if (!wants(name)) return null
        var out = ArchiveManager.safeDest(destDir, name) ?: return null
        if (out.isDirectory) {
            skipped++
            return null
        }
        if (out.exists()) {
            when (policy) {
                ConflictPolicy.SKIP -> {
                    skipped++
                    return null
                }
                ConflictPolicy.RENAME -> out = uniqueDest(out.parentFile ?: destDir, out.name)
                ConflictPolicy.OVERWRITE -> {}
            }
        }
        out.parentFile?.mkdirs()
        return out
    }

    fun write(out: File, reader: (ByteArray) -> Int) {
        try {
            out.outputStream().use { os ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    abortIfCancelled()
                    val n = reader(buf)
                    if (n < 0) break
                    os.write(buf, 0, n)
                }
            }
        } catch (e: Throwable) {
            out.delete()
            throw e
        }
    }

    fun done(name: String) {
        count++
        onProgress(count, name)
    }
}


object ArchiveManager {

    val SUPPORTED = listOf(
        "zip", "jar", "aar", "war", "ear",
        "tar", "tgz", "tbz", "tbz2", "txz", "tzst",
        "gz", "bz2", "xz", "zst", "lz4", "lzma", "z",
        "7z", "rar", "cab", "lzh", "lha", "xar", "cpio", "deb", "rpm",
        "iso", "img"
    )

    // Formats lus par libarchive (RAR4, RAR5 et formats moins courants)
    private val LIBARCHIVE_ONLY = setOf(
        "rar", "cab", "lzh", "lha", "xar", "cpio", "deb", "rpm",
        "tbz", "tbz2", "txz", "tzst", "zst", "lz4", "lzma", "z"
    )

    fun isArchive(file: File) = file.extension.lowercase() in SUPPORTED || splitBaseName(file) != null

    // ----- Archives en plusieurs volumes : nom.ext.001, nom.ext.002... -----
    private val splitRegex = Regex("^(.+)\\.(\\d{3,})$")
    private val joinedTemps = HashMap<String, File>()

    /** Pour « nom.zip.001 », renvoie « nom.zip » ; sinon null. */
    fun splitBaseName(file: File): String? {
        val m = splitRegex.matchEntire(file.name) ?: return null
        val base = m.groupValues[1]
        return if (File(base).extension.lowercase() in SUPPORTED) base else null
    }

    /** Nom sans extension, sans « .001 » ni « .tar » : sert de nom de dossier. */
    fun displayBaseName(file: File): String {
        var name = File(splitBaseName(file) ?: file.name).nameWithoutExtension
        if (name.endsWith(".tar", ignoreCase = true)) name = name.dropLast(4)
        return name
    }

    private fun tempKey(file: File): String =
        Integer.toHexString((file.parentFile?.absolutePath + "/" + (splitBaseName(file) ?: file.name)).hashCode())

    /** Colle les volumes dans un fichier temporaire pour pouvoir les lire comme une seule archive. */
    @Synchronized
    private fun resolve(file: File): File {
        val base = splitBaseName(file) ?: return file
        val dir = file.parentFile ?: return file
        val width = splitRegex.matchEntire(file.name)!!.groupValues[2].length
        val parts = ArrayList<File>()
        var i = 1
        while (true) {
            val p = File(dir, base + "." + i.toString().padStart(width, '0'))
            if (!p.isFile) break
            parts.add(p)
            i++
        }
        if (parts.isEmpty()) throw IllegalStateException("Premier volume (.001) introuvable")
        val total = parts.sumOf { it.length() }
        val key = tempKey(file)
        joinedTemps[key]?.let { if (it.isFile && it.length() == total) return it }
        val root = File(System.getProperty("java.io.tmpdir") ?: dir.absolutePath, "volumes")
        val sub = File(root, key).apply { mkdirs() }
        val out = File(sub, base)
        try {
            out.outputStream().use { os ->
                val buf = ByteArray(1 shl 20)
                for (p in parts) {
                    p.inputStream().use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            os.write(buf, 0, n)
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            out.delete()
            throw e
        }
        joinedTemps[key] = out
        return out
    }

    /** Supprime le fichier temporaire créé pour une archive en volumes. */
    @Synchronized
    fun release(file: File) {
        if (splitBaseName(file) == null) return
        val key = tempKey(file)
        joinedTemps.remove(key)?.let {
            it.delete()
            it.parentFile?.delete()
        }
    }

    fun list(file: File, password: String? = null): List<ArchiveEntry> {
        val real = resolve(file)
        if (password.isNullOrEmpty()) return listReal(real)
        return when (real.extension.lowercase()) {
            // L'index d'un ZIP n'est pas chiffré : la lecture normale suffit
            "zip", "jar", "aar", "war", "ear" -> listReal(real)
            "7z" -> list7z(real, password)
            else -> LibArchiveSupport.list(real, password)
        }
    }

    /** Vrai si l'archive est protégée par un mot de passe. */
    fun needsPassword(file: File): Boolean {
        val real = resolve(file)
        if (real.extension.equals("7z", ignoreCase = true)) {
            return try {
                SevenZFile(real).use { sz ->
                    var e = sz.nextEntry
                    while (e != null) {
                        if (!e.isDirectory && e.size > 0) {
                            sz.read()
                            return false
                        }
                        e = sz.nextEntry
                    }
                    false
                }
            } catch (e: Throwable) {
                val m = e.message ?: ""
                m.contains("ncrypt", true) || m.contains("assword", true)
            }
        }
        return try {
            LibArchiveSupport.hasEncryptedEntries(real)
        } catch (e: Throwable) {
            val m = e.message ?: ""
            m.contains("assphrase", true) || m.contains("ncrypt", true) || m.contains("assword", true)
        }
    }

    /** Vérifie un mot de passe sans extraire l'archive (7z : non vérifiable, accepté). */
    fun checkPassword(file: File, password: String): Boolean {
        val real = resolve(file)
        if (real.extension.equals("7z", ignoreCase = true)) return true
        return try {
            LibArchiveSupport.passwordOk(real, password)
        } catch (_: Throwable) {
            true
        }
    }

    fun extract(file: File, ctx: ExtractContext): Int = extractReal(resolve(file), ctx)

    private fun listReal(file: File): List<ArchiveEntry> = when (file.extension.lowercase()) {
        "rar" -> listRarSafe(file)
        in LIBARCHIVE_ONLY -> LibArchiveSupport.list(file)
        "zip", "jar", "aar", "war", "ear" -> listZip(file)
        "tar" -> listTar(file, null)
        "tgz" -> listTar(file, "gzip")
        "gz" -> if (file.nameWithoutExtension.endsWith(".tar")) listTar(file, "gzip")
                else listOf(ArchiveEntry(file.nameWithoutExtension, false, guessSize(file)))
        "bz2" -> if (file.nameWithoutExtension.endsWith(".tar")) listTar(file, "bzip2")
                 else listOf(ArchiveEntry(file.nameWithoutExtension, false, guessSize(file)))
        "xz" -> if (file.nameWithoutExtension.endsWith(".tar")) listTar(file, "xz")
                else listOf(ArchiveEntry(file.nameWithoutExtension, false, guessSize(file)))
        "7z" -> list7zSafe(file)
        "iso", "img" -> Iso9660Reader(file).list()
        else -> emptyList()
    }

    private fun extractReal(file: File, ctx: ExtractContext): Int = when (file.extension.lowercase()) {
        "rar" -> extractRarSafe(file, ctx)
        in LIBARCHIVE_ONLY -> LibArchiveSupport.extract(file, ctx)
        "zip", "jar", "aar", "war", "ear" -> extractZipSmart(file, ctx)
        "tar", "tgz" -> extractTar(file, ctx)
        "gz", "bz2", "xz" ->
            if (file.nameWithoutExtension.endsWith(".tar", ignoreCase = true)) extractTar(file, ctx)
            else extractSingle(file, ctx)
        "7z" -> extract7zSafe(file, ctx)
        "iso", "img" -> Iso9660Reader(file).extractAll(ctx)
        else -> 0
    }

    // libarchive d'abord (RAR5 inclus), puis l'ancienne bibliothèque en secours
    private fun listRarSafe(file: File): List<ArchiveEntry> {
        val first = runCatching { LibArchiveSupport.list(file) }
        if (first.isSuccess && first.getOrThrow().isNotEmpty()) return first.getOrThrow()
        val second = runCatching { listRar(file) }.getOrDefault(emptyList())
        if (second.isNotEmpty()) return second
        first.exceptionOrNull()?.let { throw it }
        return emptyList()
    }

    private fun extractRarSafe(file: File, ctx: ExtractContext): Int {
        try {
            return LibArchiveSupport.extract(file, ctx)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (ctx.count > 0) throw e
            return try {
                extractRar(file, ctx)
            } catch (_: Throwable) {
                throw e
            }
        }
    }

    // 7z : commons-compress d'abord, libarchive en secours
    private fun list7zSafe(file: File): List<ArchiveEntry> {
        val first = list7z(file)
        if (first.isNotEmpty()) return first
        return runCatching { LibArchiveSupport.list(file) }.getOrDefault(emptyList())
    }

    private fun extract7zSafe(file: File, ctx: ExtractContext): Int {
        try {
            return extract7z(file, ctx)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (ctx.count > 0) throw e
            return try {
                LibArchiveSupport.extract(file, ctx)
            } catch (_: Throwable) {
                throw e
            }
        }
    }

    private fun guessSize(f: File): Long = f.length() * 4

    private fun listZip(file: File): List<ArchiveEntry> = try {
        ZipFile(file).use { zf ->
            zf.entries().asSequence().map { e ->
                ArchiveEntry(e.name, e.isDirectory, e.size)
            }.toList()
        }
    } catch (_: Exception) { emptyList() }

    private fun extractSingle(file: File, ctx: ExtractContext): Int {
        val compression = when (file.extension.lowercase()) {
            "gz" -> "gzip"
            "bz2" -> "bzip2"
            else -> "xz"
        }
        val name = file.nameWithoutExtension
        val out = ctx.fileFor(name) ?: return ctx.count
        openTarStream(file, compression).use { input -> ctx.write(out) { input.read(it) } }
        ctx.done(name)
        return ctx.count
    }

    // ZIP chiffré (AES, ZipCrypto) : libarchive ; sinon lecteur Java
    private fun extractZipSmart(file: File, ctx: ExtractContext): Int {
        val encrypted = runCatching { LibArchiveSupport.hasEncryptedEntries(file) }.getOrDefault(false)
        return if (encrypted) LibArchiveSupport.extract(file, ctx) else extractZip(file, ctx)
    }

    private fun extractZip(file: File, ctx: ExtractContext): Int {
        ZipFile(file).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (e.isDirectory) {
                    ctx.dir(e.name)
                    continue
                }
                val out = ctx.fileFor(e.name) ?: continue
                zf.getInputStream(e).use { input -> ctx.write(out) { input.read(it) } }
                ctx.done(e.name)
            }
        }
        return ctx.count
    }

    internal fun safeDest(destDir: File, name: String): File? {
        val out = File(destDir, name)
        if (!out.canonicalPath.startsWith(destDir.canonicalPath + File.separator) &&
            out.canonicalPath != destDir.canonicalPath) return null
        return out
    }

    private fun openTarStream(file: File, compression: String?): InputStream {
        val raw = FileInputStream(file)
        return when (compression) {
            "gzip" -> GzipCompressorInputStream(raw)
            "bzip2" -> BZip2CompressorInputStream(raw)
            "xz" -> XZCompressorInputStream(raw)
            else -> raw
        }
    }

    private fun listTar(file: File, compression: String?): List<ArchiveEntry> = try {
        TarArchiveInputStream(openTarStream(file, compression)).use { tin ->
            val out = mutableListOf<ArchiveEntry>()
            var e: TarArchiveEntry? = tin.nextTarEntry
            while (e != null) {
                out.add(ArchiveEntry(e.name, e.isDirectory, e.size))
                e = tin.nextTarEntry
            }
            out
        }
    } catch (_: Exception) { emptyList() }

    private fun extractTar(file: File, ctx: ExtractContext): Int {
        val compression = when (file.extension.lowercase()) {
            "tgz" -> "gzip"
            "gz" -> "gzip"
            "bz2" -> "bzip2"
            "xz" -> "xz"
            else -> null
        }
        TarArchiveInputStream(openTarStream(file, compression)).use { tin ->
            var e: TarArchiveEntry? = tin.nextTarEntry
            while (e != null) {
                if (e.isDirectory) {
                    ctx.dir(e.name)
                } else if (e.isFile) {
                    val out = ctx.fileFor(e.name)
                    if (out != null) {
                        ctx.write(out) { tin.read(it) }
                        ctx.done(e.name)
                    }
                }
                e = tin.nextTarEntry
            }
        }
        return ctx.count
    }

    private fun list7z(file: File, password: String? = null): List<ArchiveEntry> = try {
        (if (password.isNullOrEmpty()) SevenZFile(file) else SevenZFile(file, password.toCharArray())).use { sz ->
            sz.entries.filterNotNull().map { e ->
                ArchiveEntry(e.name, e.isDirectory, e.size)
            }
        }
    } catch (_: Exception) { emptyList() }

    private fun extract7z(file: File, ctx: ExtractContext): Int {
        (if (ctx.password.isNullOrEmpty()) SevenZFile(file) else SevenZFile(file, ctx.password.toCharArray())).use { sz ->
            var e = sz.nextEntry
            while (e != null) {
                if (e.isDirectory) {
                    ctx.dir(e.name)
                } else {
                    val out = ctx.fileFor(e.name)
                    if (out != null) {
                        ctx.write(out) { sz.read(it) }
                        ctx.done(e.name)
                    }
                }
                e = sz.nextEntry
            }
        }
        return ctx.count
    }

    private fun listRar(file: File): List<ArchiveEntry> = try {
        com.github.junrar.Archive(file).use { rar ->
            rar.fileHeaders.map { h ->
                ArchiveEntry(h.fileNameString ?: "", h.isDirectory, h.unpSize)
            }
        }
    } catch (_: Exception) { emptyList() }

    private fun extractRar(file: File, ctx: ExtractContext): Int {
        com.github.junrar.Archive(file).use { rar ->
            for (h in rar.fileHeaders) {
                val name = h.fileNameString ?: continue
                if (h.isDirectory) {
                    ctx.dir(name)
                    continue
                }
                val out = ctx.fileFor(name) ?: continue
                try {
                    FileOutputStream(out).use { rar.extractFile(h, it) }
                } catch (e: Exception) {
                    out.delete()
                    throw e
                }
                ctx.done(name)
            }
        }
        return ctx.count
    }
}

class Iso9660Reader(private val file: File) {

    companion object {
        const val SECTOR = 2048
    }

    private data class DirRecord(val name: String, val lba: Long, val size: Long, val isDir: Boolean)

    private fun readSectors(lba: Long, count: Int = 1): ByteArray {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(lba * SECTOR)
            val buf = ByteArray(SECTOR * count)
            raf.readFully(buf)
            return buf
        }
    }

    private fun readRootRecord(): DirRecord? {
        val pvd = readSectors(16)
        if (String(pvd, 1, 5, Charsets.US_ASCII) != "CD001") return null
        val rec = pvd.copyOfRange(156, 156 + 34)
        return parseRecord(rec, nameOverride = null)
    }

    private fun parseRecord(rec: ByteArray, nameOverride: String?): DirRecord? {
        val len = rec[0].toInt() and 0xFF
        if (len < 34) return null

        val lba = le32(rec, 2)
        val size = le32(rec, 10)
        val flags = rec[25].toInt() and 0xFF
        val nameLen = rec[32].toInt() and 0xFF
        var name = String(rec, 33, nameLen, Charsets.US_ASCII)

        if (nameOverride != null) name = nameOverride
        name = name.replace(";1", "")
        if (name.endsWith(".")) name = name.dropLast(1)
        if (name.isEmpty()) name = "/"

        return DirRecord(name, lba, size, (flags and 2) != 0)
    }

    private fun le32(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFF) or
        ((b[off + 1].toLong() and 0xFF) shl 8) or
        ((b[off + 2].toLong() and 0xFF) shl 16) or
        ((b[off + 3].toLong() and 0xFF) shl 24)

    private fun listDir(lba: Long, size: Long): List<DirRecord> {
        val out = mutableListOf<DirRecord>()
        val data = readSectors(lba, ((size + SECTOR - 1) / SECTOR).toInt())
        var off = 0

        while (off < data.size) {
            val len = data[off].toInt() and 0xFF

            if (len == 0) {
                off = ((off / SECTOR) + 1) * SECTOR
                if (off >= data.size) break
                continue
            }

            if (off + len > data.size) break

            val rec = data.copyOfRange(off, off + len)
            val record = parseRecord(rec, null)

            if (record == null) {
                off += len
                continue
            }

            if (record.name != "\u0000" && record.name != "\u0001" &&
                record.name != "." && record.name != "..") {
                out.add(record)
            }

            off += len
        }

        return out
    }

    fun list(): List<ArchiveEntry> {
        val root = readRootRecord() ?: return emptyList()
        val out = mutableListOf<ArchiveEntry>()

        fun walk(lba: Long, size: Long, prefix: String, depth: Int) {
            if (depth > 6) return
            for (r in listDir(lba, size)) {
                val path = prefix + r.name
                out.add(ArchiveEntry(path, r.isDir, r.size))
                if (r.isDir && depth < 6) {
                    walk(r.lba, r.size, "$path/", depth + 1)
                }
            }
        }

        walk(root.lba, root.size, "", 0)
        return out.sortedWith(compareBy({ !it.isDir }, { it.path }))
    }

    fun extractAll(ctx: ExtractContext): Int {
        val root = readRootRecord() ?: return 0

        fun walk(lba: Long, size: Long, prefix: String, depth: Int) {
            if (depth > 6) return
            for (r in listDir(lba, size)) {
                val path = prefix + r.name
                if (r.isDir) {
                    ctx.dir(path)
                    if (depth < 6) walk(r.lba, r.size, "$path/", depth + 1)
                } else {
                    val out = ctx.fileFor(path) ?: continue
                    RandomAccessFile(file, "r").use { raf ->
                        raf.seek(r.lba * SECTOR)
                        var left = r.size
                        ctx.write(out) { buf ->
                            if (left <= 0) {
                                -1
                            } else {
                                val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n > 0) left -= n
                                n
                            }
                        }
                    }
                    ctx.done(path)
                }
            }
        }

        walk(root.lba, root.size, "", 0)
        return ctx.count
    }

    fun extractFile(relativePath: String, dest: File): Boolean {
        val parts = relativePath.split("/")

        var dir = readRootRecord() ?: return false
        var record: DirRecord? = null
        var current = dir

        for (i in parts.indices) {
            val found = listDir(current.lba, current.size).find { it.name == parts[i] }
            if (found == null) return false

            if (i == parts.lastIndex) {
                record = found
            } else if (found.isDir) {
                current = found
            } else {
                return false
            }
        }

        val r = record ?: return false
        dest.parentFile?.mkdirs()

        RandomAccessFile(file, "r").use { raf ->
            raf.seek(r.lba * SECTOR)
            dest.outputStream().use { os ->
                            val buf = ByteArray(64 * 1024)
                            var left = r.size
                            while (left > 0) {
                                val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n < 0) break
                                os.write(buf, 0, n)
                                left -= n
                            }
                        }
        }

        return true
    }
}

@Composable
fun ImageViewerScreen(file: File, onClose: () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(onClick = onClose)
        ) {
            AsyncImage(
                model = file,
                contentDescription = file.name,
                modifier = Modifier.fillMaxSize()
            )
            Text(
                file.name,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(16.dp)
            )
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Fermer",
                    tint = Color.White
                )
            }
        }
    }
}

@Composable
fun MediaPlayerScreen(file: File, onClose: () -> Unit) {
    val context = LocalContext.current
    val isVideo = file.extension.lowercase() in listOf(
        "mp4", "mkv", "avi", "mov", "webm"
    )

    val player = remember(file.absolutePath) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(Unit) {
        onDispose { player.release() }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .systemBarsPadding()
        ) {
            if (isVideo) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            this.player = player
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Filled.MusicNote,
                        contentDescription = null,
                        tint = Color(0xFF6366F1),
                        modifier = Modifier.size(80.dp)
                    )
                    Spacer(Modifier.height(24.dp))
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                this.player = player
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "Fermer",
                        tint = Color.White
                    )
                }
                Text(
                    file.name,
                    color = Color.White,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
