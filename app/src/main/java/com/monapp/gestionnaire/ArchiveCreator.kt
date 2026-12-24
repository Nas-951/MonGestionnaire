package com.monapp.gestionnaire

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry as LaEntry
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

enum class PackFormat(val title: String, val ext: String, val note: String, val single: Boolean = false) {
    ZIP("ZIP", ".zip", "Compatible partout, mot de passe possible"),
    SEVEN_Z("7z", ".7z", "Meilleure compression"),
    TAR("TAR", ".tar", "Sans compression"),
    TAR_GZ("TAR.GZ", ".tar.gz", "Courant sous Linux et Android"),
    TAR_BZ2("TAR.BZ2", ".tar.bz2", "Forte compression, plus lent"),
    TAR_XZ("TAR.XZ", ".tar.xz", "Très forte compression"),
    TAR_ZST("TAR.ZST", ".tar.zst", "Rapide et efficace"),
    ISO("ISO", ".iso", "Image disque (CD/DVD)"),
    GZ("GZ", ".gz", "Un seul fichier", true),
    BZ2("BZ2", ".bz2", "Un seul fichier", true),
    XZ("XZ", ".xz", "Un seul fichier", true)
}

enum class PackLevel(val title: String) { FAST("Rapide"), NORMAL("Normal"), MAX("Maximum") }

data class PackEntry(val file: File, val name: String, val isDir: Boolean)

object ArchiveWriter {
    private const val CHUNK = 64 * 1024
    private const val PERM_DIR = 493   // 0755
    private const val PERM_FILE = 420  // 0644

    fun collect(roots: List<File>, base: File): List<PackEntry> {
        val out = ArrayList<PackEntry>()
        fun walk(f: File) {
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) return
            val rel = f.relativeTo(base).path.replace(File.separatorChar, '/')
            if (f.isDirectory) {
                out.add(PackEntry(f, "$rel/", true))
                f.listFiles()?.sortedBy { it.name }?.forEach { walk(it) }
            } else if (f.isFile) {
                out.add(PackEntry(f, rel, false))
            }
        }
        roots.forEach { walk(it) }
        return out
    }

    private fun levelValue(format: PackFormat, level: PackLevel): Int = when (format) {
        PackFormat.TAR_ZST -> when (level) {
            PackLevel.FAST -> 1
            PackLevel.NORMAL -> 6
            PackLevel.MAX -> 12
        }
        else -> when (level) {
            PackLevel.FAST -> 1
            PackLevel.NORMAL -> 6
            PackLevel.MAX -> 9
        }
    }

    private fun option(archive: Long, text: String, required: Boolean) {
        try {
            Archive.writeSetOptions(archive, text.toByteArray())
        } catch (e: Throwable) {
            if (required) throw e
        }
    }

    private fun writeChunk(archive: Long, shared: ByteBuffer, buf: ByteArray, n: Int) {
        val bb = if (n == CHUNK) shared else ByteBuffer.allocateDirect(n)
        bb.clear()
        bb.put(buf, 0, n)
        bb.flip()
        Archive.writeData(archive, bb)
    }

    /**
     * Découpe l'archive en volumes nom.ext.001, .002... en partant de la fin et en raccourcissant
     * l'original au fur et à mesure : il faut seulement la place d'un volume en plus.
     */
    fun split(archiveFile: File, partSize: Long, onStep: (String) -> Unit): List<File> {
        val total = archiveFile.length()
        if (partSize <= 0 || total <= partSize) return listOf(archiveFile)
        val n = ((total + partSize - 1) / partSize).toInt()
        val width = maxOf(3, n.toString().length)
        val dir = archiveFile.parentFile ?: throw Exception("Dossier introuvable")
        fun partFile(i: Int) = File(dir, archiveFile.name + "." + i.toString().padStart(width, '0'))
        for (i in 1..n) {
            if (partFile(i).exists()) throw Exception("Un volume existe déjà : ${partFile(i).name}")
        }
        val parts = ArrayList<File>()
        RandomAccessFile(archiveFile, "rw").use { raf ->
            val buf = ByteArray(1 shl 20)
            for (i in n - 1 downTo 0) {
                val start = i.toLong() * partSize
                val part = partFile(i + 1)
                onStep("Volume ${i + 1} / $n")
                raf.seek(start)
                var left = raf.length() - start
                try {
                    FileOutputStream(part).use { os ->
                        while (left > 0) {
                            val r = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (r < 0) break
                            os.write(buf, 0, r)
                            left -= r
                        }
                    }
                } catch (e: Throwable) {
                    part.delete()
                    throw e
                }
                raf.setLength(start)
                parts.add(part)
            }
        }
        archiveFile.delete()
        return parts.sortedBy { it.name }
    }

    fun create(
        entries: List<PackEntry>,
        out: File,
        format: PackFormat,
        level: PackLevel,
        password: String?,
        volumeName: String,
        onProgress: (Long, Long, String) -> Unit,
        isCancelled: () -> Boolean
    ): Int {
        val archive = Archive.writeNew()
        var count = 0
        var success = false
        try {
            val lv = levelValue(format, level)
            when (format) {
                PackFormat.ZIP -> {
                    Archive.writeSetFormatZip(archive)
                    option(archive, "zip:compression-level=$lv", false)
                    if (!password.isNullOrEmpty()) {
                        option(archive, "zip:encryption=aes256", true)
                        Archive.writeSetPassphrase(archive, password.toByteArray())
                    }
                }
                PackFormat.SEVEN_Z -> {
                    Archive.writeSetFormat7zip(archive)
                    option(archive, "7zip:compression-level=$lv", false)
                }
                PackFormat.TAR -> Archive.writeSetFormatPaxRestricted(archive)
                PackFormat.TAR_GZ -> {
                    Archive.writeSetFormatPaxRestricted(archive)
                    Archive.writeAddFilterGzip(archive)
                    option(archive, "gzip:compression-level=$lv", false)
                }
                PackFormat.TAR_BZ2 -> {
                    Archive.writeSetFormatPaxRestricted(archive)
                    Archive.writeAddFilterBzip2(archive)
                    option(archive, "bzip2:compression-level=$lv", false)
                }
                PackFormat.TAR_XZ -> {
                    Archive.writeSetFormatPaxRestricted(archive)
                    Archive.writeAddFilterXz(archive)
                    option(archive, "xz:compression-level=$lv", false)
                }
                PackFormat.TAR_ZST -> {
                    Archive.writeSetFormatPaxRestricted(archive)
                    Archive.writeAddFilterZstd(archive)
                    option(archive, "zstd:compression-level=$lv", false)
                }
                PackFormat.ISO -> {
                    Archive.writeSetFormatIso9660(archive)
                    option(archive, "iso9660:volume-id=$volumeName", false)
                }
                PackFormat.GZ -> {
                    Archive.writeSetFormatRaw(archive)
                    Archive.writeAddFilterGzip(archive)
                    option(archive, "gzip:compression-level=$lv", false)
                }
                PackFormat.BZ2 -> {
                    Archive.writeSetFormatRaw(archive)
                    Archive.writeAddFilterBzip2(archive)
                    option(archive, "bzip2:compression-level=$lv", false)
                }
                PackFormat.XZ -> {
                    Archive.writeSetFormatRaw(archive)
                    Archive.writeAddFilterXz(archive)
                    option(archive, "xz:compression-level=$lv", false)
                }
            }
            Archive.writeOpenFileName(archive, out.absolutePath.toByteArray())

            val outCanonical = runCatching { out.canonicalPath }.getOrNull()
            val toWrite = entries.filter { e ->
                !(format.single && e.isDir) && runCatching { e.file.canonicalPath }.getOrNull() != outCanonical
            }
            val total = toWrite.filter { !it.isDir }.sumOf { it.file.length() }
            var done = 0L
            val buf = ByteArray(CHUNK)
            val shared = ByteBuffer.allocateDirect(CHUNK)

            for (pe in toWrite) {
                if (isCancelled()) throw java.util.concurrent.CancellationException("Création annulée")
                val entry = LaEntry.new1()
                try {
                    val size = if (pe.isDir) 0L else pe.file.length()
                    LaEntry.setPathnameUtf8(entry, pe.name)
                    LaEntry.setFiletype(entry, if (pe.isDir) LaEntry.AE_IFDIR else LaEntry.AE_IFREG)
                    LaEntry.setPerm(entry, if (pe.isDir) PERM_DIR else PERM_FILE)
                    LaEntry.setSize(entry, size)
                    LaEntry.setMtime(entry, pe.file.lastModified() / 1000, 0L)
                    Archive.writeHeader(archive, entry)
                    if (!pe.isDir && size > 0) {
                        try {
                            FileInputStream(pe.file).use { input ->
                                var left = size
                                while (left > 0) {
                                    if (isCancelled()) {
                                        throw java.util.concurrent.CancellationException("Création annulée")
                                    }
                                    val want = minOf(CHUNK.toLong(), left).toInt()
                                    var n = input.read(buf, 0, want)
                                    if (n < 0) {
                                        // Fichier devenu plus court : on complète avec des zéros
                                        java.util.Arrays.fill(buf, 0, want, 0.toByte())
                                        n = want
                                    }
                                    writeChunk(archive, shared, buf, n)
                                    left -= n
                                    done += n
                                    onProgress(done, total, pe.name)
                                }
                            }
                        } catch (e: java.util.concurrent.CancellationException) {
                            throw e
                        } catch (e: java.io.IOException) {
                            throw Exception("Lecture impossible : ${pe.name}", e)
                        }
                    }
                    Archive.writeFinishEntry(archive)
                } finally {
                    LaEntry.free(entry)
                }
                if (!pe.isDir) {
                    count++
                    onProgress(done, total, pe.name)
                }
            }
            Archive.writeClose(archive)
            success = true
            return count
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Throwable) {
            val detail = runCatching {
                Archive.errorString(archive)?.let { String(it, Charsets.UTF_8) }
            }.getOrNull()
            throw Exception(detail ?: e.message ?: e.javaClass.simpleName, e)
        } finally {
            runCatching { Archive.free(archive) }
            if (!success) out.delete()
        }
    }
}

private data class PackOutcome(
    val file: File?,
    val count: Int,
    val size: Long,
    val error: String?,
    val cancelled: Boolean,
    val parts: Int = 1
)

private fun uniqueOut(dir: File, base: String, ext: String): File {
    var f = File(dir, base + ext)
    var i = 1
    while (f.exists()) {
        f = File(dir, "$base ($i)$ext")
        i++
    }
    return f
}

private fun volumeId(name: String): String {
    val s = name.uppercase().map { if (it in 'A'..'Z' || it in '0'..'9' || it == '_') it else '_' }.joinToString("")
    return s.take(32).ifEmpty { "ARCHIVE" }
}

@Composable
fun CompressScreen(target: File, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val baseDir = target.parentFile ?: Environment.getExternalStorageDirectory()

    val siblings = remember(baseDir) {
        (baseDir.listFiles()?.toList() ?: emptyList())
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
    }
    var selected by remember { mutableStateOf(setOf(target.absolutePath)) }
    var summary by remember { mutableStateOf("Calcul…") }
    var showOptions by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var progressBytes by remember { mutableStateOf(0L) }
    var totalBytes by remember { mutableStateOf(0L) }
    var currentName by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<PackOutcome?>(null) }
    val cancelFlag = remember { AtomicBoolean(false) }

    DisposableEffect(Unit) { onDispose { cancelFlag.set(true) } }

    val selectedFiles = remember(siblings, selected) { siblings.filter { it.absolutePath in selected } }

    LaunchedEffect(selected) {
        summary = "Calcul…"
        summary = withContext(Dispatchers.IO) {
            val entries = ArchiveWriter.collect(selectedFiles, baseDir)
            val files = entries.filter { !it.isDir }
            "${files.size} fichier(s) · ${formatSize(files.sumOf { it.file.length() })}"
        }
    }

    fun start(dest: File, format: PackFormat, level: PackLevel, name: String, password: String?, partSize: Long?) {
        showOptions = false
        running = true
        progressBytes = 0L
        totalBytes = 0L
        currentName = ""
        cancelFlag.set(false)
        val roots = selectedFiles
        scope.launch {
            var outFile: File? = null
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    dest.mkdirs()
                    val entries = ArchiveWriter.collect(roots, baseDir)
                    val out = uniqueOut(dest, name, format.ext)
                    outFile = out
                    val n = ArchiveWriter.create(
                        entries = entries,
                        out = out,
                        format = format,
                        level = level,
                        password = password,
                        volumeName = volumeId(name),
                        onProgress = { done, total, current ->
                            progressBytes = done
                            totalBytes = total
                            currentName = current
                        },
                        isCancelled = { cancelFlag.get() }
                    )
                    val pieces = if (partSize != null) {
                        currentName = "Division en volumes…"
                        ArchiveWriter.split(out, partSize) { currentName = it }
                    } else {
                        listOf(out)
                    }
                    Triple(pieces, n, pieces.sumOf { it.length() })
                }
            }
            val ex = r.exceptionOrNull()
            val cancelled = ex is java.util.concurrent.CancellationException
            val done = r.getOrNull()
            result = PackOutcome(
                file = done?.first?.firstOrNull(),
                count = done?.second ?: 0,
                size = done?.third ?: 0L,
                parts = done?.first?.size ?: 1,
                error = if (ex == null || cancelled) null else (ex.message ?: ex.javaClass.simpleName),
                cancelled = cancelled
            )
            running = false
        }
    }

    FullScreenDialog(onDismissRequest = { if (showOptions) showOptions = false else if (!running) onClose() }) {
        if (showOptions) {
        val onlyOneFile = selectedFiles.size == 1 && selectedFiles[0].isFile
        val suggested = if (selectedFiles.size == 1) {
            if (selectedFiles[0].isFile) selectedFiles[0].nameWithoutExtension else selectedFiles[0].name
        } else {
            baseDir.name.ifEmpty { "archive" }
        }
        PackOptionsPage(
            baseDir = baseDir,
            suggestedName = suggested,
            singleFileOk = onlyOneFile,
            summary = summary,
            onDismiss = { showOptions = false },
            onConfirm = { dest, format, level, name, pw, part -> start(dest, format, level, name, pw, part) }
        )
            } else {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { if (!running) onClose() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Créer une archive", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${selectedFiles.size} élément(s) · $summary",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = { showOptions = true },
                        enabled = selectedFiles.isNotEmpty() && !running
                    ) { Text("Continuer") }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { selected = siblings.map { it.absolutePath }.toSet() }) { Text("Tout") }
                    TextButton(onClick = { selected = emptySet() }) { Text("Aucun") }
                    Spacer(Modifier.weight(1f))
                    Text(
                        baseDir.name.ifEmpty { "/" },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(8.dp))
                }
                LazyColumn(modifier = Modifier.weight(1f)) {
                    items(siblings, key = { it.absolutePath }) { f ->
                        val checked = f.absolutePath in selected
                        val toggle = {
                            selected = if (checked) selected - f.absolutePath else selected + f.absolutePath
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { toggle() }
                                .padding(end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = checked, onCheckedChange = { toggle() })
                            Icon(
                                if (f.isDirectory) Icons.Filled.Folder else Icons.Filled.InsertDriveFile,
                                contentDescription = null,
                                tint = if (f.isDirectory) Color(0xFFF97316) else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                f.name,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (f.isFile) {
                                Text(
                                    formatSize(f.length()),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
                Button(
                    onClick = { showOptions = true },
                    enabled = selectedFiles.isNotEmpty() && !running,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                ) {
                    Icon(Icons.Filled.Archive, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Continuer (${selectedFiles.size})…")
                }
            }
        }
    }



    if (running) {
        val fraction = if (totalBytes > 0) (progressBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Création en cours…") },
            text = {
                Column {
                    Text(
                        currentName.ifEmpty { "Préparation…" },
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(12.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(3.dp))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp))
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "${formatSize(progressBytes)} / ${formatSize(totalBytes)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { cancelFlag.set(true) }) { Text("Annuler") } }
        )
    }

    result?.let { r ->
        AlertDialog(
            onDismissRequest = {},
            title = {
                Text(
                    when {
                        r.cancelled -> "Création annulée"
                        r.error != null -> "Échec de la création"
                        else -> "Archive créée"
                    }
                )
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    if (r.error != null) {
                        Text("Erreur : ${r.error}", color = MaterialTheme.colorScheme.error)
                    } else if (!r.cancelled && r.file != null) {
                        Text("${r.count} fichier(s) · ${formatSize(r.size)}")
                        if (r.parts > 1) Text("${r.parts} volumes")
                        Spacer(Modifier.height(8.dp))
                        Text(
                            r.file.absolutePath,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text("Aucun fichier n'a été conservé.")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    result = null
                    onClose()
                }) { Text("OK") }
            },
            dismissButton = {
                if (r.file != null && r.error == null && !r.cancelled) {
                    TextButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("chemin", r.file.absolutePath))
                        Toast.makeText(context, "Chemin copié", Toast.LENGTH_SHORT).show()
                    }) { Text("Copier le chemin") }
                }
            }
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Spacer(Modifier.height(18.dp))
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun PackOptionsPage(
    baseDir: File,
    suggestedName: String,
    singleFileOk: Boolean,
    summary: String,
    onDismiss: () -> Unit,
    onConfirm: (File, PackFormat, PackLevel, String, String?, Long?) -> Unit
) {
    val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    var format by remember { mutableStateOf(PackFormat.ZIP) }
    var level by remember { mutableStateOf(PackLevel.NORMAL) }
    var name by remember { mutableStateOf(suggestedName) }
    var password by remember { mutableStateOf("") }
    var base by remember { mutableStateOf(if (canExtractTo(baseDir)) BaseKind.HERE else BaseKind.DOWNLOADS) }
    var custom by remember { mutableStateOf<File?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    var formatMenu by remember { mutableStateOf(false) }
    var split by remember { mutableStateOf(false) }
    var sizeText by remember { mutableStateOf("100") }
    var unitGb by remember { mutableStateOf(false) }

    val destDir: File? = when (base) {
        BaseKind.HERE -> baseDir
        BaseKind.DOWNLOADS -> downloads
        BaseKind.CUSTOM -> custom
    }
    val writable = destDir != null && canExtractTo(destDir)
    val cleanName = name.trim()
    val nameOk = isValidFileName(cleanName)
    val sizeValue = sizeText.toLongOrNull()
    val partBytes: Long? = if (split && sizeValue != null && sizeValue > 0) {
        sizeValue * (if (unitGb) 1_073_741_824L else 1_048_576L)
    } else null
    val splitOk = !split || partBytes != null
    val levelUsed = format != PackFormat.TAR && format != PackFormat.ISO

    val focus = LocalFocusManager.current
    val doneActions = KeyboardActions(onDone = { focus.clearFocus() })
    val reason: String? = when {
        !nameOk -> "Nom d'archive invalide."
        !splitOk -> "Indiquez la taille d'un volume (nombre supérieur à 0)."
        destDir == null -> "Choisissez un dossier de destination."
        !writable -> "Ce dossier n'est pas modifiable : choisissez-en un autre."
        else -> null
    }
    val canCreate = reason == null

    fun create() {
        val f = if (format.single && !singleFileOk) PackFormat.ZIP else format
        destDir?.let { onConfirm(it, f, level, cleanName, password.ifEmpty { null }, partBytes) }
    }

    val recap = buildString {
        append(format.title)
        if (levelUsed) append(" · ").append(level.title)
        if (format == PackFormat.ZIP && password.isNotEmpty()) append(" · mot de passe")
        if (split && sizeValue != null) append(" · volumes de ").append(sizeValue).append(if (unitGb) " Go" else " Mo")
        if (destDir != null) append("\n").append(File(destDir, cleanName + format.ext).absolutePath)
    }

    Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Options de l'archive", style = MaterialTheme.typography.titleMedium)
                        Text(
                            summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = { create() }, enabled = canCreate) { Text("Créer") }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    SectionTitle("Nom")
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text("Nom de l'archive") },
                        suffix = { Text(format.ext) },
                        isError = !nameOk,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = doneActions,
                        modifier = Modifier.fillMaxWidth()
                    )

                    SectionTitle("Format")
                    Box {
                        OutlinedButton(
                            onClick = { formatMenu = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "${format.title} — ${format.note}",
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                        }
                        DropdownMenu(expanded = formatMenu, onDismissRequest = { formatMenu = false }) {
                            PackFormat.values().forEach { f ->
                                val ok = !f.single || singleFileOk
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(f.title)
                                            Text(
                                                if (ok) f.note else "${f.note} (sélectionnez un seul fichier)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    },
                                    enabled = ok,
                                    onClick = {
                                        format = f
                                        formatMenu = false
                                    }
                                )
                            }
                        }
                    }
                    Text(
                        "RAR : création impossible, ce format est fermé et réservé à WinRAR.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    SectionTitle("Taille des volumes")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Diviser en plusieurs volumes", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (split) "Activé" else "Désactivé : un seul fichier",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = split, onCheckedChange = { split = it })
                    }
                    if (split) {
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = sizeText,
                                onValueChange = { sizeText = it.filter { c -> c.isDigit() }.take(6) },
                                singleLine = true,
                                label = { Text("Taille d'un volume") },
                                isError = !splitOk,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Number,
                                    imeAction = ImeAction.Done
                                ),
                                keyboardActions = doneActions,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            Row(
                                modifier = Modifier.clickable { unitGb = false },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = !unitGb, onClick = { unitGb = false })
                                Text("Mo", style = MaterialTheme.typography.bodyMedium)
                            }
                            Row(
                                modifier = Modifier.clickable { unitGb = true },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = unitGb, onClick = { unitGb = true })
                                Text("Go", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        Row {
                            TextButton(onClick = { sizeText = "100"; unitGb = false }) { Text("100 Mo") }
                            TextButton(onClick = { sizeText = "700"; unitGb = false }) { Text("700 Mo") }
                            TextButton(onClick = { sizeText = "1"; unitGb = true }) { Text("1 Go") }
                            TextButton(onClick = { sizeText = "3900"; unitGb = false }) { Text("FAT32") }
                        }
                        Text(
                            "Les volumes s'appellent nom.ext.001, .002… Pour les rouvrir, ouvrez le .001 dans l'application (ou joignez-les avec 7-Zip). Gardez-les tous dans le même dossier.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (levelUsed) {
                        SectionTitle("Compression")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PackLevel.values().forEach { l ->
                                Row(
                                    modifier = Modifier
                                        .clickable { level = l }
                                        .padding(end = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(selected = level == l, onClick = { level = l })
                                    Text(l.title, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }

                    if (format == PackFormat.ZIP) {
                        SectionTitle("Mot de passe (facultatif)")
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            singleLine = true,
                            label = { Text("Mot de passe") },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = doneActions,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            "Chiffrement AES-256. Certains outils (explorateur Windows) ne l'ouvrent pas : utilisez 7-Zip.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    SectionTitle("Enregistrer dans")
                    OptionRow(
                        selected = base == BaseKind.HERE,
                        title = "Dossier actuel",
                        subtitle = if (canExtractTo(baseDir)) baseDir.absolutePath else "Lecture seule",
                        enabled = canExtractTo(baseDir),
                        onClick = { base = BaseKind.HERE }
                    )
                    OptionRow(
                        selected = base == BaseKind.DOWNLOADS,
                        title = "Téléchargements",
                        subtitle = downloads.absolutePath,
                        onClick = { base = BaseKind.DOWNLOADS }
                    )
                    OptionRow(
                        selected = base == BaseKind.CUSTOM,
                        title = "Choisir un dossier…",
                        subtitle = custom?.absolutePath ?: "Aucun dossier choisi",
                        onClick = {
                            base = BaseKind.CUSTOM
                            showPicker = true
                        }
                    )
                    if (destDir != null && !writable) {
                        Text(
                            "Ce dossier n'est pas modifiable.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        recap,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (reason != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            reason,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { create() },
                        enabled = canCreate,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Créer l'archive") }
                }
            }

    if (showPicker) {
        FolderPickerDialog(
            start = custom,
            onDismiss = {
                showPicker = false
                if (custom == null) base = if (canExtractTo(baseDir)) BaseKind.HERE else BaseKind.DOWNLOADS
            },
            onPick = {
                custom = it
                base = BaseKind.CUSTOM
                showPicker = false
            }
        )
    }
}
