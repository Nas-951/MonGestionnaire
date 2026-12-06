package com.monapp.gestionnaire

/*
 * ============================================================
 *  1) LECTURE / EXTRACTION D'ARCHIVES (zip, tar, 7z, gz, rar, iso)
 *  2) VISIONNEUSE IMAGES + LECTEUR VIDÉO/AUDIO
 *  3) RACINE ANDROID EN LECTURE (via su si téléphone rooté)
 * ============================================================
 *
 * build.gradle (module app), dans dependencies :
 *    implementation("org.apache.commons:commons-compress:1.26.0")
 *    implementation("org.tukaani:xz:1.9")                 // 7z / xz
 *    implementation("com.github.junrar:junrar:7.5.5")     // rar
 *    implementation("io.coil-kt:coil-compose:2.6.0")      // images
 *    implementation("androidx.media3:media3-exoplayer:1.3.1")
 *    implementation("androidx.media3:media3-ui:1.3.1")
 *
 * Copie ce fichier entier en ArchiveManager.kt (même package).
 * Intégrations dans MainActivity.kt : voir les commentaires
 * « INTÉGRATION » dans chaque partie.
 * ============================================================
 */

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

/* ============================================================
 *  PARTIE 1 — MOTEUR D'ARCHIVES
 * ============================================================ */

data class ArchiveEntry(val path: String, val isDir: Boolean, val size: Long)

object ArchiveManager {

    val SUPPORTED = listOf("zip", "jar", "tar", "tgz", "gz", "bz2", "xz", "7z", "rar", "iso", "img")

    fun isArchive(file: File) = file.extension.lowercase() in SUPPORTED

    /** Liste le contenu de l'archive. */
    fun list(file: File): List<ArchiveEntry> = when (file.extension.lowercase()) {
        "zip", "jar" -> listZip(file)
        "tar" -> listTar(file, null)
        "tgz" -> listTar(file, "gzip")
        "gz" -> if (file.nameWithoutExtension.endsWith(".tar")) listTar(file, "gzip")
                else listOf(ArchiveEntry(file.nameWithoutExtension, false, guessSize(file)))
        "bz2" -> if (file.nameWithoutExtension.endsWith(".tar")) listTar(file, "bzip2")
                 else emptyList()
        "xz" -> if (file.nameWithoutExtension.endsWith(".tar")) listTar(file, "xz") else emptyList()
        "7z" -> list7z(file)
        "rar" -> listRar(file)
        "iso", "img" -> Iso9660Reader(file).list()
        else -> emptyList()
    }

    /** Extrait TOUTE l'archive dans destDir. Renvoie le nombre de fichiers extraits. */
    fun extract(file: File, destDir: File): Int = when (file.extension.lowercase()) {
        "zip", "jar" -> extractZip(file, destDir)
        "tar", "tgz", "gz", "bz2", "xz" -> extractTar(file, destDir)
        "7z" -> extract7z(file, destDir)
        "rar" -> extractRar(file, destDir)
        "iso", "img" -> Iso9660Reader(file).extractAll(destDir)
        else -> 0
    }

    private fun guessSize(f: File): Long = f.length() * 4

    /* ---- ZIP ---- */
    private fun listZip(file: File): List<ArchiveEntry> = try {
        ZipFile(file).use { zf ->
            zf.entries().asSequence().map { e ->
                ArchiveEntry(e.name, e.isDirectory, e.size)
            }.toList()
        }
    } catch (_: Exception) { emptyList() }

    private fun extractZip(file: File, destDir: File): Int {
        var count = 0
        ZipFile(file).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                val out = safeDest(destDir, e.name) ?: continue
                if (e.isDirectory) { out.mkdirs(); continue }
                out.parentFile?.mkdirs()
                zf.getInputStream(e).use { input -> out.outputStream().use { input.copyTo(it) } }
                count++
            }
        }
        return count
    }

    /** Protège contre le Zip Slip (chemins ../../ hors du dossier de destination). */
    private fun safeDest(destDir: File, name: String): File? {
        val out = File(destDir, name)
        if (!out.canonicalPath.startsWith(destDir.canonicalPath + File.separator) &&
            out.canonicalPath != destDir.canonicalPath) return null
        return out
    }

    /* ---- TAR (+ compression) ---- */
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
            while (e != null) { out.add(ArchiveEntry(e.name, e.isDirectory, e.size)); e = tin.nextTarEntry }
            out
        }
    } catch (_: Exception) { emptyList() }

    private fun extractTar(file: File, destDir: File): Int {
    var count = 0
    val compression = when (file.extension.lowercase()) {
        "tgz" -> "gzip"
        "gz" -> "gzip"
        "bz2" -> "bzip2"
        "xz" -> "xz"
        else -> null
    }

    try {
        TarArchiveInputStream(openTarStream(file, compression)).use { tin ->
            var e: TarArchiveEntry? = tin.nextTarEntry
            while (true) {
                val currentEntry = e ?: break
                val out = safeDest(destDir, currentEntry.name)
                if (out != null) {
                    if (currentEntry.isDirectory) {
                        out.mkdirs()
                    } else {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { tin.copyTo(it) }
                        count++
                    }
                }
                e = tin.nextTarEntry
            }
        }
    } catch (_: Exception) {
    }

    return count
}

    /* ---- 7Z ---- */
    private fun list7z(file: File): List<ArchiveEntry> = try {
        SevenZFile(file).use { sz ->
            sz.entries.filterNotNull().map { e ->
                ArchiveEntry(e.name, e.isDirectory, e.size)
            }
        }
    } catch (_: Exception) { emptyList() }

    private fun extract7z(file: File, destDir: File): Int {
        var count = 0
        try {
            SevenZFile(file).use { sz ->
                var e = sz.nextEntry
                while (e != null) {
                    val out = safeDest(destDir, e.name) ?: run { e = sz.nextEntry; continue }
                    if (e.isDirectory) { out.mkdirs() }
                    else {
                        out.parentFile?.mkdirs()
                        val data = ByteArray(e.size.toInt())
                        sz.read(data)
                        out.writeBytes(data)
                        count++
                    }
                    e = sz.nextEntry
                }
            }
        } catch (_: Exception) { }
        return count
    }

    /* ---- RAR ---- */
    private fun listRar(file: File): List<ArchiveEntry> = try {
        com.github.junrar.Archive(file).use { rar ->
            rar.fileHeaders.map { h ->
                ArchiveEntry(h.fileNameString ?: "", h.isDirectory, h.unpSize)
            }
        }
    } catch (_: Exception) { emptyList() }

    private fun extractRar(file: File, destDir: File): Int {
        var count = 0
        try {
            com.github.junrar.Archive(file).use { rar ->
                for (h in rar.fileHeaders) {
                    val name = h.fileNameString ?: continue
                    val out = safeDest(destDir, name) ?: continue
                    if (h.isDirectory) { out.mkdirs(); continue }
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { rar.extractFile(h, it) }
                    count++
                }
            }
        } catch (_: Exception) { }
        return count
    }
}

/* ---- Lecteur ISO9660 minimal (iso, img) ---- */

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
        return parseRecord(rec, nameOverride = null) ?: return null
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
        // ISO9660 : "FICHIER.;1" -> "fichier" (on ne retire QUE le suffixe de version
        // et le point final, jamais le point des extensions au milieu)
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

    /** Liste les entrées d'un dossier identifié par (lba, size). */
    private fun listDir(lba: Long, size: Long): List<DirRecord> {
        val out = mutableListOf<DirRecord>()
        val data = readSectors(lba, ((size + SECTOR - 1) / SECTOR).toInt())
        var off = 0
        while (off < data.size) {
            val len = data[off].toInt() and 0xFF
            if (len == 0) { // fin de secteur : passe au secteur suivant
                off = ((off / SECTOR) + 1) * SECTOR
                if (off >= data.size) break
                continue
            }
            val rec = data.copyOfRange(off, off + len)
            val r = parseRecord(rec, null) ?: run { off += len; continue }
            if (r.name != "\u0000" && r.name != "\u0001") {
                if (r.name != "." && r.name != "..") out.add(r)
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
                if (r.isDir && depth < 6) walk(r.lba, r.size, "$path/", depth + 1)
            }
        }
        walk(root.lba, root.size, "", 0)
        return out.sortedWith(compareBy({ !it.isDir }, { it.path }))
    }

    /** Extrait toute l'ISO. */
    fun extractAll(destDir: File): Int {
        var count = 0
        val root = readRootRecord() ?: return 0
        fun walk(lba: Long, size: Long, prefix: String, depth: Int) {
            if (depth > 6) return
            for (r in listDir(lba, size)) {
                val path = prefix + r.name
                val out = File(destDir, path)
                if (r.isDir) {
                    out.mkdirs()
                    if (depth < 6) walk(r.lba, r.size, "$path/", depth + 1)
                } else {
                    out.parentFile?.mkdirs()
                    RandomAccessFile(file, "r").use { raf ->
                        raf.seek(r.lba * SECTOR)
                        val buf = ByteArray(r.size.toInt().coerceAtMost(50 * 1024 * 1024))
                        raf.readFully(buf)
                        out.writeBytes(buf)
                    }
                    count++
                }
            }
        }
        walk(root.lba, root.size, "", 0)
        return count
    }

    /** Extrait un seul fichier (par chemin relatif dans l'ISO). */
    fun extractFile(relativePath: String, dest: File): Boolean {
        val parts = relativePath.split("/")
        var dir = readRootRecord() ?: return false
        var record: DirRecord? = null
        var current = dir
        for (i in parts.indices) {
            val found = listDir(current.lba, current.size).find { it.name == parts[i] }
            if (found == null) return false
            if (i == parts.lastIndex) record = found else if (found.isDir) current = found else return false
        }
        val r = record ?: return false
        dest.parentFile?.mkdirs()
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(r.lba * SECTOR)
            val buf = ByteArray(r.size.toInt().coerceAtMost(50 * 1024 * 1024))
            raf.readFully(buf)
            dest.writeBytes(buf)
        }
        return true
    }
}

/* ============================================================
 *  ÉCRAN ARCHIVE : liste le contenu + bouton Extraire
 *
 *  INTÉGRATION (MainActivity.kt) :
 *  - état :  var archiveTarget by remember { mutableStateOf<File?>(null) }
 *  - dans les onClick de fichier (liste + grille), AVANT selectedFileForAction :
 *        if (ArchiveManager.isArchive(file)) { archiveTarget = file; return@onClick }
 *  - en bas de FileManagerApp :
 *        archiveTarget?.let { f -> ArchiveViewerScreen(f) { archiveTarget = null; refreshTrigger++ } }
 * ============================================================ */

@Composable
fun ArchiveViewerScreen(file: File, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<ArchiveEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var extracting by remember { mutableStateOf(false) }

    LaunchedEffect(file.absolutePath) {
        entries = withContext(Dispatchers.IO) {
            runCatching { ArchiveManager.list(file) }.getOrDefault(emptyList())
        }
        loading = false
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Text("🗜️ ${file.name}", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        },
        text = {
            Column {
                if (loading) {
                    CircularProgressIndicator()
                } else if (entries.isEmpty()) {
                    Text("Archive vide ou format non reconnu.", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("${entries.size} entrée(s)", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        items(entries, key = { it.path }) { e ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (e.isDir) Icons.Filled.Folder else Icons.Filled.InsertDriveFile,
                                    contentDescription = null,
                                    tint = if (e.isDir) Color(0xFFF97316) else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(e.path, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                if (!e.isDir) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(formatSize(e.size), style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                if (extracting) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !loading && entries.isNotEmpty() && !extracting,
                onClick = {
                    extracting = true
                    scope.launch {
                        val dest = File(
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                            file.nameWithoutExtension
                        )
                        dest.mkdirs()
                        val n = withContext(Dispatchers.IO) {
                            runCatching { ArchiveManager.extract(file, dest) }.getOrDefault(0)
                        }
                        extracting = false
                        Toast.makeText(
                            context,
                            if (n > 0) "$n fichier(s) extraits dans Download/${dest.name}"
                            else "Extraction impossible",
                            Toast.LENGTH_LONG
                        ).show()
                        onClose()
                    }
                }
            ) {
                Text("📦 Extraire")
            }
        },
        dismissButton = {
            TextButton(onClick = onClose) { Text("Fermer") }
        }
    )
}

/* ============================================================
 *  PARTIE 2 — VISIONNEUSE IMAGE + LECTEUR VIDÉO/AUDIO
 *
 *  INTÉGRATION (MainActivity.kt) :
 *  - états :
 *        var imageTarget by remember { mutableStateOf<File?>(null) }
 *        var mediaTarget by remember { mutableStateOf<File?>(null) }
 *  - dans les onClick de fichier, AVANT selectedFileForAction :
 *        val ext = file.extension.lowercase()
 *        when {
 *            file.isFile && ext in listOf("jpg","jpeg","png","gif","webp") ->
 *                imageTarget = file
 *            file.isFile && ext in listOf("mp4","mkv","avi","mov","webm","mp3","wav","ogg","m4a","flac") ->
 *                mediaTarget = file
 *            ...
 *        }
 *  - en bas de FileManagerApp :
 *        imageTarget?.let { f -> ImageViewerScreen(f) { imageTarget = null } }
 *        mediaTarget?.let { f -> MediaPlayerScreen(f) { mediaTarget = null } }
 * ============================================================ */

@Composable
fun ImageViewerScreen(file: File, onClose: () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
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
                    .padding(16.dp)
            )
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Fermer", tint = Color.White)
            }
        }
    }
}

@Composable
fun MediaPlayerScreen(file: File, onClose: () -> Unit) {
    val context = LocalContext.current
    val isVideo = file.extension.lowercase() in listOf("mp4", "mkv", "avi", "mov", "webm")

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
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            if (isVideo) {
                AndroidView(
                    factory = { ctx -> PlayerView(ctx).apply { this.player = player } },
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
                        factory = { ctx -> PlayerView(ctx).apply { this.player = player } },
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
                    Icon(Icons.Filled.Close, contentDescription = "Fermer", tint = Color.White)
                }
                Text(file.name, color = Color.White, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/* ============================================================
 *  PARTIE 3 — RACINE ANDROID EN LECTURE (via su si rooté)
 *
 * Sans root, Android bloque /system, /data... listFiles() renvoie
 * null. Avec un téléphone rooté, on lit via la commande su (lecture
 * seule : ls et cat, jamais d'écriture).
 *
 * INTÉGRATION (MainActivity.kt) :
 * - état :
 *       var rootFiles by remember { mutableStateOf<List<File>>(emptyList()) }
 *       var rootLoading by remember { mutableStateOf(false) }
 *       var rootMode by remember { mutableStateOf("") } // "root" ou "normal"
 * - LaunchedEffect (avec les autres) :
 *       LaunchedEffect(selectedCategory, refreshTrigger) {
 *           if (selectedCategory == "Racine") {
 *               rootLoading = true
 *               rootMode = ""
 *               rootFiles = withContext(Dispatchers.IO) { RootHelper.smartList() }
 *               rootLoading = false
 *           }
 *       }
 * - dans displayedFiles, remplace "Racine" -> File("/") par :
 *       "Racine" -> rootFiles
 * - indicateur de chargement : ajoute (rootLoading && selectedCategory == "Racine")
 *   à la condition du CircularProgressIndicator existant.
 * ============================================================ */

object RootHelper {

    fun isRootAvailable(): Boolean = try {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "true"))
        val ok = p.waitFor() == 0
        p.destroy()
        ok
    } catch (_: Exception) { false }

    /** Liste "/" : essai normal (File API), puis via su si vide et rooté. */
    fun smartList(): List<File> {
        val direct = File("/").listFiles()?.filter { !it.name.startsWith(".") }
        if (!direct.isNullOrEmpty()) return direct
        if (!isRootAvailable()) return emptyList()
        return suList("/")
    }

    /** Liste un chemin via su (lecture seule). */
    fun suList(path: String): List<File> = try {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "ls -1A '$path'"))
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        p.destroy()
        out.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { File(path.trimEnd('/'), it) }
    } catch (_: Exception) { emptyList() }

    /** Lit le contenu d'un fichier via su (cat), pour les fichiers texte système. */
    fun suRead(path: String, maxChars: Int = 200_000): String? = try {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat '$path'"))
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        p.destroy()
        if (out.length > maxChars) out.take(maxChars) + "\n...(tronqué)" else out
    } catch (_: Exception) { null }

    /**
     * Ouvre un fichier système : le copie d'abord dans le cache de l'app
     * via su, puis renvoie le fichier local lisible (pour l'éditeur ou
     * une visionneuse). Lecture seule : rien n'est modifié sur /.
     */
    fun copyToCache(path: String, context: Context): File? {
        val name = path.substringAfterLast('/')
        val dest = File(context.cacheDir, "root_$name")
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat '$path'"))
            dest.outputStream().use { out -> p.inputStream.copyTo(out) }
            p.waitFor()
            p.destroy()
            if (dest.length() > 0) dest else { dest.delete(); null }
        } catch (_: Exception) { dest.delete(); null }
    }
}

/* ============================================================
 *  RÉCAPITULATIF DES DÉPENDANCES (build.gradle) :
 *  implementation("org.apache.commons:commons-compress:1.26.0")
 *  implementation("org.tukaani:xz:1.9")
 *  implementation("com.github.junrar:junrar:7.5.5")
 *  implementation("io.coil-kt:coil-compose:2.6.0")
 *  implementation("androidx.media3:media3-exoplayer:1.3.1")
 *  implementation("androidx.media3:media3-ui:1.3.1")
 * ============================================================ */
