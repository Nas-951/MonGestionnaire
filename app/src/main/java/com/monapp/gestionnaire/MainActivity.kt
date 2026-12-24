package com.monapp.gestionnaire

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Size
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.text.SimpleDateFormat
import java.util.*

enum class ClipboardAction { COPY, CUT }
data class ClipboardState(val file: File, val action: ClipboardAction)

private data class ChipShortcut(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val iconTint: Color,
    val targetDir: File? = null,
    val extensions: Set<String>? = null
)

private data class FileRowMeta(
    val file: File,
    val isReadOnly: Boolean,
    val aliasTarget: String?,
    val subtitle: String
)

private object ThumbnailCache {
    private val cache = object : LinkedHashMap<String, ImageBitmap>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean {
            return size > 120
        }
    }

    @Synchronized
    fun get(key: String): ImageBitmap? = cache[key]

    @Synchronized
    fun put(key: String, bitmap: ImageBitmap) {
        cache[key] = bitmap
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("mon_gestionnaire_prefs", Context.MODE_PRIVATE)
        val initialDark = prefs.getBoolean("dark_theme", false)
        enableEdgeToEdge(
            statusBarStyle = if (initialDark) {
                SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            } else {
                SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
            },
            navigationBarStyle = if (initialDark) {
                SystemBarStyle.dark(AndroidColor.parseColor("#121212"))
            } else {
                SystemBarStyle.light(AndroidColor.parseColor("#F5F5F5"), AndroidColor.parseColor("#E0E0E0"))
            }
        )
        setContent {
            var darkTheme by remember { mutableStateOf(initialDark) }

            LaunchedEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                    navigationBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(AndroidColor.parseColor("#121212"))
                    } else {
                        SystemBarStyle.light(AndroidColor.parseColor("#F5F5F5"), AndroidColor.parseColor("#E0E0E0"))
                    }
                )
            }

            MaterialTheme(
                colorScheme = if (darkTheme) darkColorScheme() else lightColorScheme()
            ) {
                FileManagerApp(
                    darkTheme = darkTheme,
                    onToggleTheme = {
                        darkTheme = !darkTheme
                        prefs.edit().putBoolean("dark_theme", darkTheme).apply()
                    }
                )
            }
        }
    }
}

private val ROOT_SYSTEM_CANDIDATES = listOf(
    "system", "system_ext", "vendor", "vendor_dlkm", "product", "odm", "odm_dlkm",
    "storage", "sdcard", "mnt", "metadata", "apex", "bootstrap-apex", "linkerconfig",
    "mi_ext", "cust", "tmp", "config", "dev", "proc", "sys", "data", "cache", "acct",
    "bin", "d", "etc", "init", "lib", "lib64", "lost+found", "oem", "postinstall",
    "res", "sbin", "ueventd.rc"
)

private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "avi", "mov", "webm")
private val AUDIO_EXTENSIONS = setOf("mp3", "wav", "ogg", "m4a", "flac")
private val DOC_EXTENSIONS = setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "md")
private val SKIPPED_SCAN_DIRS = setOf("android", ".thumbnails", "cache", ".cache", ".git", ".corbeilleapp")

private fun sharedStorageRootPath(): String {
    return try {
        Environment.getExternalStorageDirectory().canonicalPath
    } catch (_: Exception) {
        Environment.getExternalStorageDirectory().absolutePath
    }
}

private fun isSharedStoragePath(file: File, sharedRoot: String = sharedStorageRootPath()): Boolean {
    val targetPath = try {
        file.canonicalPath
    } catch (_: Exception) {
        file.absolutePath
    }
    return targetPath == sharedRoot || targetPath.startsWith("$sharedRoot/")
}

private fun isSystemReadOnlyPath(file: File, sharedRoot: String = sharedStorageRootPath()): Boolean {
    return !isSharedStoragePath(file, sharedRoot)
}

private fun isPathWritableQuick(dir: File, sharedRoot: String = sharedStorageRootPath()): Boolean {
    if (!isSharedStoragePath(dir, sharedRoot)) return false
    return dir.exists() && dir.isDirectory && dir.canWrite()
}

private fun canWriteDirectory(dir: File, sharedRoot: String = sharedStorageRootPath()): Boolean {
    if (!isPathWritableQuick(dir, sharedRoot)) return false
    return try {
        val probe = File(dir, ".mg_write_probe_${System.nanoTime()}")
        val created = probe.createNewFile()
        if (created) probe.delete()
        created
    } catch (_: Exception) {
        false
    }
}

private fun resolveAliasTarget(file: File): String? {
    val canonical = try {
        file.canonicalPath
    } catch (_: Exception) {
        null
    }
    return if (!canonical.isNullOrBlank() && canonical != file.absolutePath) canonical else null
}

private fun buildFileRowMeta(file: File, sharedRoot: String): FileRowMeta {
    val readOnly = isSystemReadOnlyPath(file, sharedRoot)
    val aliasTarget = if (file.isDirectory) resolveAliasTarget(file) else null
    val roBadge = if (readOnly) " \u00b7 RO" else ""
    val subtitle = when {
        file.isDirectory -> "Dossier$roBadge${aliasTarget?.let { " -> $it" } ?: ""}"
        else -> "${formatSize(file.length())} \u00b7 ${formatDate(file.lastModified())}$roBadge"
    }
    return FileRowMeta(
        file = file,
        isReadOnly = readOnly,
        aliasTarget = aliasTarget,
        subtitle = subtitle
    )
}

private fun listRootEntries(showHidden: Boolean): List<File> {
    val root = File("/")
    val discovered = LinkedHashMap<String, File>()
    val sharedRoot = sharedStorageRootPath()

    root.listFiles()?.forEach { child ->
        discovered[child.name] = child
    }

    try {
        val mountsFile = File("/proc/mounts")
        if (mountsFile.exists() && mountsFile.canRead()) {
            BufferedReader(FileReader(mountsFile)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val parts = line!!.split(" ")
                    if (parts.size >= 2) {
                        val mountPoint = parts[1].replace("\\040", " ")
                        if (mountPoint.startsWith("/") && mountPoint != "/") {
                            val topSegment = mountPoint.removePrefix("/").substringBefore("/")
                            if (topSegment.isNotBlank() && !discovered.containsKey(topSegment)) {
                                val candidate = File("/", topSegment)
                                if (candidate.exists()) {
                                    discovered[topSegment] = candidate
                                }
                            }
                        }
                    }
                }
            }
        }
    } catch (_: Exception) { }

    ROOT_SYSTEM_CANDIDATES.forEach { name ->
        if (!discovered.containsKey(name)) {
            val candidate = File("/", name)
            if (candidate.exists()) {
                discovered[name] = candidate
            }
        }
    }

    return discovered.values
        .filter { showHidden || !it.name.startsWith(".") }
        .sortedWith(
            compareBy<File>({ isSystemReadOnlyPath(it, sharedRoot) }, { !it.isDirectory }, { it.name.lowercase() })
        )
}

private fun listDirectoryEntries(dir: File, showHidden: Boolean): List<File> {
    if (dir.path == "/") return listRootEntries(showHidden)
    return try {
        (dir.listFiles() ?: emptyArray())
            .filter { showHidden || !it.name.startsWith(".") }
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
    } catch (_: Exception) {
        emptyList()
    }
}

private fun collectFilesByExtensions(
    root: File,
    extensions: Set<String>,
    showHidden: Boolean,
    maxDepth: Int = 4,
    depth: Int = 0
): List<File> {
    if (!root.exists() || depth > maxDepth) return emptyList()
    val matches = mutableListOf<File>()
    val children = try { root.listFiles() } catch (_: Exception) { null } ?: return emptyList()
    for (child in children) {
        val lowerName = child.name.lowercase()
        if (!showHidden && (child.name.startsWith(".") || lowerName in SKIPPED_SCAN_DIRS)) continue
        if (child.isFile && child.extension.lowercase() in extensions) {
            matches.add(child)
        } else if (child.isDirectory && depth < maxDepth) {
            matches.addAll(collectFilesByExtensions(child, extensions, showHidden, maxDepth, depth + 1))
        }
    }
    return matches.sortedByDescending { it.lastModified() }.take(150)
}

private fun decodeThumbnailSafe(file: File): ImageBitmap? {
    val cacheKey = "${file.absolutePath}_${file.lastModified()}"
    ThumbnailCache.get(cacheKey)?.let { return it }

    val ext = file.extension.lowercase()
    return try {
        val rawBitmap: Bitmap? = when {
            ext in IMAGE_EXTENSIONS -> {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    null
                } else {
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= 128 && bounds.outHeight / (sample * 2) >= 128) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    BitmapFactory.decodeFile(file.absolutePath, opts)
                }
            }
            ext in VIDEO_EXTENSIONS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                ThumbnailUtils.createVideoThumbnail(file, Size(160, 160), null)
            }
            ext in VIDEO_EXTENSIONS -> {
                @Suppress("DEPRECATION")
                ThumbnailUtils.createVideoThumbnail(file.absolutePath, MediaStore.Images.Thumbnails.MINI_KIND)
            }
            else -> null
        }
        rawBitmap?.asImageBitmap()?.also { ThumbnailCache.put(cacheKey, it) }
    } catch (_: Exception) {
        null
    }
}

private fun readKernelFileSafe(file: File, maxLines: Int = 600, maxChars: Int = 120_000): String {
    return try {
        val sb = StringBuilder()
        var lineCount = 0
        BufferedReader(FileReader(file)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null && lineCount < maxLines && sb.length < maxChars) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
                lineCount++
            }
        }
        if (sb.length >= maxChars) {
            sb.take(maxChars).toString() + "\n\n...(sortie tronqu\u00e9e)"
        } else if (sb.isEmpty()) {
            "(Fichier virtuel ou vide)"
        } else {
            sb.toString()
        }
    } catch (_: Exception) {
        "Lecture restreinte par le syst\u00e8me (acc\u00e8s refus\u00e9 ou fichier virtuel)."
    }
}

private fun queryDisplayName(context: Context, uri: Uri): String? {
    return try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else null
        }
    } catch (_: Exception) {
        null
    }
}

private fun importUriToDirectory(context: Context, uri: Uri, destDir: File): File? {
    return try {
        val rawName = queryDisplayName(context, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "fichier_importe_${System.currentTimeMillis()}"
        val cleanName = rawName.replace('/', '_').ifBlank { "fichier_importe" }
        val target = uniqueDest(destDir, cleanName)
        destDir.mkdirs()
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: return null
        target
    } catch (_: Exception) {
        null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileManagerApp(darkTheme: Boolean, onToggleTheme: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("mon_gestionnaire_prefs", Context.MODE_PRIVATE) }

    val rootStorageDir = remember { Environment.getExternalStorageDirectory() }
    val sharedRootPath = remember { sharedStorageRootPath() }
    val trashRootDir = remember { File(rootStorageDir, ".CorbeilleApp") }
    val trashMetaDir = remember { File(trashRootDir, ".meta") }

    val chips = remember(rootStorageDir) {
        listOf(
            ChipShortcut("tous", "Tous", Icons.Filled.Apps, Color(0xFF4F46E5), targetDir = rootStorageDir),
            ChipShortcut("images", "Images", Icons.Filled.Image, Color(0xFFEC4899), extensions = IMAGE_EXTENSIONS),
            ChipShortcut("videos", "Vid\u00e9os", Icons.Filled.VideoLibrary, Color(0xFFF59E0B), extensions = VIDEO_EXTENSIONS),
            ChipShortcut("audio", "Audio", Icons.Filled.MusicNote, Color(0xFF10B981), extensions = AUDIO_EXTENSIONS),
            ChipShortcut("documents", "Documents", Icons.Filled.Description, Color(0xFF3B82F6), extensions = DOC_EXTENSIONS),
            ChipShortcut("pdf", "PDF", Icons.Filled.PictureAsPdf, Color(0xFFEF4444), extensions = setOf("pdf")),
            ChipShortcut("apk", "APK", Icons.Filled.Android, Color(0xFF84CC16), extensions = setOf("apk")),
            ChipShortcut("archives", "Archives", Icons.Filled.FolderZip, Color(0xFFF97316), extensions = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz")),
            ChipShortcut("telechargements", "T\u00e9l\u00e9chargements", Icons.Filled.Download, Color(0xFF8B5CF6), targetDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)),
            ChipShortcut("racine", "Racine", Icons.Filled.FormatListBulleted, Color(0xFF0EA5E9), targetDir = File("/"))
        )
    }

    var hasStoragePermission by remember { mutableStateOf(checkStoragePermission(context)) }
    var currentDir by remember { mutableStateOf(rootStorageDir) }
    var activeChipId by remember { mutableStateOf("tous") }
    var activeExtensions by remember { mutableStateOf<Set<String>?>(null) }
    var showHidden by remember { mutableStateOf(false) }
    var compactView by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf("Fichiers") }
    var searchQuery by remember { mutableStateOf("") }
    var refreshTrigger by remember { mutableIntStateOf(0) }
    var fabMenuExpanded by remember { mutableStateOf(false) }

    var favorites by remember {
        mutableStateOf(prefs.getStringSet("favorites", emptySet())?.toSet() ?: emptySet())
    }
    var clipboard by remember { mutableStateOf<ClipboardState?>(null) }

    var selectedFileForAction by remember { mutableStateOf<File?>(null) }
    var showCreateDialog by remember { mutableStateOf<String?>(null) }
    var newItemName by remember { mutableStateOf("") }
    var newNoteContent by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<File?>(null) }
    var renameText by remember { mutableStateOf("") }

    var archiveTarget by remember { mutableStateOf<File?>(null) }
    var compressTarget by remember { mutableStateOf<File?>(null) }
    var imageTarget by remember { mutableStateOf<File?>(null) }
    var mediaTarget by remember { mutableStateOf<File?>(null) }
    var editorTarget by remember { mutableStateOf<File?>(null) }
    var kernelPreviewTarget by remember { mutableStateOf<File?>(null) }
    var kernelPreviewText by remember { mutableStateOf("") }

    val legacyPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasStoragePermission = checkStoragePermission(context)
        refreshTrigger++
    }

    val allFilesPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        hasStoragePermission = checkStoragePermission(context)
        refreshTrigger++
    }

    val importFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            if (!canWriteDirectory(currentDir, sharedRootPath)) {
                Toast.makeText(context, "Dossier en lecture seule", Toast.LENGTH_SHORT).show()
                return@rememberLauncherForActivityResult
            }
            scope.launch {
                val imported = withContext(Dispatchers.IO) {
                    importUriToDirectory(context, uri, currentDir)
                }
                if (imported != null) {
                    Toast.makeText(context, "Import\u00e9 : ${imported.name}", Toast.LENGTH_SHORT).show()
                    refreshTrigger++
                } else {
                    Toast.makeText(context, "\u00c9chec de l'importation", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun requestAllStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:${context.packageName}")
                }
                allFilesPermissionLauncher.launch(intent)
            } catch (_: Exception) {
                allFilesPermissionLauncher.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            legacyPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }

    fun pasteClipboardHere() {
        val clip = clipboard ?: return
        if (!canWriteDirectory(currentDir, sharedRootPath)) {
            Toast.makeText(context, "Dossier en lecture seule", Toast.LENGTH_SHORT).show()
            return
        }
        if (isInsideItself(clip.file, currentDir)) {
            Toast.makeText(context, "Impossible de coller un dossier dans lui-même", Toast.LENGTH_SHORT).show()
            return
        }
        if (clip.action == ClipboardAction.CUT && clip.file.parentFile?.absolutePath == currentDir.absolutePath) {
            Toast.makeText(context, "L'élément est déjà dans ce dossier", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val dest = uniqueDest(currentDir, clip.file.name)
                    if (clip.action == ClipboardAction.COPY) {
                        copyRecursively(clip.file, dest)
                    } else {
                        if (!clip.file.renameTo(dest)) {
                            copyRecursively(clip.file, dest)
                            deleteRecursively(clip.file)
                        }
                    }
                    true
                } catch (_: Exception) {
                    false
                }
            }
            if (ok) {
                if (clip.action == ClipboardAction.CUT) clipboard = null
                refreshTrigger++
                Toast.makeText(context, "Op\u00e9ration termin\u00e9e", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "\u00c9chec de l'op\u00e9ration", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun toggleFavorite(file: File) {
        val updated = favorites.toMutableSet()
        val path = file.absolutePath
        if (updated.contains(path)) {
            updated.remove(path)
            Toast.makeText(context, "Retir\u00e9 des favoris", Toast.LENGTH_SHORT).show()
        } else {
            updated.add(path)
            Toast.makeText(context, "Ajout\u00e9 aux favoris", Toast.LENGTH_SHORT).show()
        }
        favorites = updated
        prefs.edit().putStringSet("favorites", updated).apply()
    }

    fun moveToTrash(file: File) {
        if (isSystemReadOnlyPath(file, sharedRootPath)) {
            Toast.makeText(context, "Partition syst\u00e8me en lecture seule", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    trashRootDir.mkdirs()
                    trashMetaDir.mkdirs()
                    val id = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
                    val dest = File(trashRootDir, "${id}_${file.name}")
                    val moved = file.renameTo(dest)
                    if (!moved) {
                        copyRecursively(file, dest)
                        deleteRecursively(file)
                    }
                    val metaFile = File(trashMetaDir, "${dest.name}.meta")
                    metaFile.writeText("${file.absolutePath}\n${System.currentTimeMillis()}\n${dest.isDirectory}")
                    true
                } catch (_: Exception) {
                    false
                }
            }
            if (ok) {
                Toast.makeText(context, "D\u00e9plac\u00e9 dans la corbeille", Toast.LENGTH_SHORT).show()
                refreshTrigger++
            } else {
                Toast.makeText(context, "Impossible de d\u00e9placer vers la corbeille", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun openFileSmart(file: File) {
        val ext = file.extension.lowercase()
        val isVirtualOrSystem = file.absolutePath.startsWith("/proc/") ||
            file.absolutePath.startsWith("/sys/") ||
            file.absolutePath.startsWith("/dev/")
        when {
            isVirtualOrSystem || ext.isEmpty() -> {
                scope.launch {
                    kernelPreviewText = withContext(Dispatchers.IO) { readKernelFileSafe(file) }
                    kernelPreviewTarget = file
                }
            }
            ArchiveManager.isArchive(file) -> archiveTarget = file
            ext in IMAGE_EXTENSIONS -> imageTarget = file
            ext in (VIDEO_EXTENSIONS + AUDIO_EXTENSIONS) -> mediaTarget = file
            ext in listOf("txt", "md", "log", "json", "xml", "html", "css", "js", "kt", "csv", "ini", "conf", "prop", "sh") -> editorTarget = file
            else -> {
                try {
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        file
                    )
                    val mime = context.contentResolver.getType(uri) ?: "*/*"
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(intent)
                } catch (_: Exception) {
                    scope.launch {
                        kernelPreviewText = withContext(Dispatchers.IO) { readKernelFileSafe(file) }
                        kernelPreviewTarget = file
                    }
                }
            }
        }
    }

    val currentDirWritable = remember(currentDir.absolutePath, refreshTrigger, selectedTab, sharedRootPath) {
        isPathWritableQuick(currentDir, sharedRootPath)
    }

    val currentDirReadOnly = remember(currentDir.absolutePath, selectedTab, sharedRootPath) {
        isSystemReadOnlyPath(currentDir, sharedRootPath)
    }

    val activeChipLabel = remember(activeChipId, chips) {
        chips.firstOrNull { it.id == activeChipId }?.label ?: ""
    }

    BackHandler(enabled = true) {
        when {
            fabMenuExpanded -> fabMenuExpanded = false
            kernelPreviewTarget != null -> kernelPreviewTarget = null
            editorTarget != null -> editorTarget = null
            archiveTarget != null -> archiveTarget = null
            imageTarget != null -> imageTarget = null
            mediaTarget != null -> mediaTarget = null
            selectedFileForAction != null -> selectedFileForAction = null
            renameTarget != null -> renameTarget = null
            showCreateDialog != null -> showCreateDialog = null
            searchQuery.isNotEmpty() -> searchQuery = ""
            activeExtensions != null -> {
                activeExtensions = null
                activeChipId = "tous"
            }
            selectedTab == "Fichiers" && currentDir.absolutePath != rootStorageDir.absolutePath && currentDir.path != "/" -> {
                currentDir = currentDir.parentFile ?: rootStorageDir
            }
            else -> {
                (context as? ComponentActivity)?.finish()
            }
        }
    }

    var rowItems by remember { mutableStateOf<List<FileRowMeta>>(emptyList()) }
    var isLoadingList by remember { mutableStateOf(false) }

    LaunchedEffect(
        currentDir.absolutePath,
        selectedTab,
        refreshTrigger,
        searchQuery,
        hasStoragePermission,
        activeExtensions,
        showHidden,
        favorites
    ) {
        isLoadingList = true
        rowItems = withContext(Dispatchers.IO) {
            val rawList = when (selectedTab) {
                "Fichiers" -> {
                    val base: List<File> = when {
                        searchQuery.isNotBlank() -> searchFilesRecursive(
                            if (activeExtensions != null) rootStorageDir else currentDir,
                            searchQuery.trim(),
                            showHidden = showHidden,
                            maxDepth = 3
                        ).filter { f ->
                            activeExtensions == null || (f.isFile && f.extension.lowercase() in activeExtensions!!)
                        }
                        activeExtensions != null -> collectFilesByExtensions(
                            rootStorageDir,
                            activeExtensions!!,
                            showHidden = showHidden
                        )
                        else -> listDirectoryEntries(currentDir, showHidden = showHidden)
                    }
                    base.filter { it.absolutePath != trashRootDir.absolutePath }
                }
                "R\u00e9cents" -> queryRecentMediaFiles(context, showHidden = showHidden)
                "Favoris" -> favorites.map { File(it) }.filter { it.exists() }
                "Corbeille" -> {
                    if (!trashRootDir.exists()) emptyList()
                    else trashRootDir.listFiles()
                        ?.filter { it.name != ".meta" }
                        ?.sortedByDescending { it.lastModified() }
                        ?: emptyList()
                }
                else -> emptyList()
            }
            rawList.map { buildFileRowMeta(it, sharedRootPath) }
        }
        isLoadingList = false
    }

    val bottomTabs = listOf(
        Triple("Fichiers", Icons.Filled.Folder, Icons.Outlined.Folder),
        Triple("R\u00e9cents", Icons.Filled.History, Icons.Outlined.History),
        Triple("Favoris", Icons.Filled.Star, Icons.Outlined.StarBorder),
        Triple("Stockage", Icons.Filled.PieChart, Icons.Outlined.PieChart),
        Triple("FTP", Icons.Filled.WifiTethering, Icons.Filled.WifiTethering),
        Triple("Corbeille", Icons.Filled.Delete, Icons.Filled.Delete)
    )

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (selectedTab == "Fichiers" && currentDir.absolutePath != rootStorageDir.absolutePath) {
                    IconButton(onClick = {
                        if (activeExtensions != null) {
                            activeExtensions = null
                            activeChipId = "tous"
                        } else {
                            currentDir = currentDir.parentFile ?: rootStorageDir
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                }
                Text(
                    text = if (selectedTab == "Fichiers") "Gestionnaire de\nfichiers" else selectedTab,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { showHidden = !showHidden }) {
                    Icon(
                        imageVector = if (showHidden) Icons.Filled.Visibility else Icons.Outlined.VisibilityOff,
                        contentDescription = "Fichiers cach\u00e9s"
                    )
                }
                IconButton(onClick = onToggleTheme) {
                    Icon(
                        imageVector = if (darkTheme) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                        contentDescription = "Th\u00e8me"
                    )
                }
                IconButton(onClick = { compactView = !compactView }) {
                    Icon(
                        imageVector = if (compactView) Icons.Filled.ViewAgenda else Icons.Filled.GridView,
                        contentDescription = "Affichage"
                    )
                }
                IconButton(onClick = {
                    activeExtensions = null
                    activeChipId = "tous"
                    currentDir = rootStorageDir
                    selectedTab = "Fichiers"
                    refreshTrigger++
                }) {
                    Icon(
                        imageVector = Icons.Filled.Menu,
                        contentDescription = "Accueil"
                    )
                }
            }
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                if (clipboard != null && selectedTab == "Fichiers" && currentDirWritable) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${if (clipboard!!.action == ClipboardAction.COPY) "Copier" else "D\u00e9placer"} : ${clipboard!!.file.name}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            TextButton(onClick = { pasteClipboardHere() }) {
                                Text("Coller")
                            }
                            IconButton(onClick = { clipboard = null }) {
                                Icon(Icons.Filled.Close, contentDescription = "Annuler")
                            }
                        }
                    }
                }

                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    bottomTabs.forEach { (tabName, filledIcon, outlinedIcon) ->
                        val isSelected = selectedTab == tabName
                        NavigationBarItem(
                            selected = isSelected,
                            onClick = { selectedTab = tabName },
                            icon = {
                                Icon(
                                    imageVector = if (isSelected) filledIcon else outlinedIcon,
                                    contentDescription = tabName
                                )
                            },
                            label = {
                                Text(
                                    text = tabName,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            if (selectedTab == "Fichiers" && currentDirWritable) {
                Box {
                    FloatingActionButton(
                        onClick = { fabMenuExpanded = true },
                        shape = RoundedCornerShape(18.dp),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Actions")
                    }

                    DropdownMenu(
                        expanded = fabMenuExpanded,
                        onDismissRequest = { fabMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Nouveau dossier") },
                            leadingIcon = { Icon(Icons.Filled.CreateNewFolder, contentDescription = null) },
                            onClick = {
                                fabMenuExpanded = false
                                newItemName = ""
                                showCreateDialog = "folder"
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Nouvelle note / fichier") },
                            leadingIcon = { Icon(Icons.Filled.NoteAdd, contentDescription = null) },
                            onClick = {
                                fabMenuExpanded = false
                                newItemName = ""
                                newNoteContent = ""
                                showCreateDialog = "note"
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Importer un fichier") },
                            leadingIcon = { Icon(Icons.Filled.FileOpen, contentDescription = null) },
                            onClick = {
                                fabMenuExpanded = false
                                importFileLauncher.launch(arrayOf("*/*"))
                            }
                        )
                        if (clipboard != null) {
                            DropdownMenuItem(
                                text = { Text("Coller (${clipboard!!.file.name})") },
                                leadingIcon = { Icon(Icons.Filled.ContentPaste, contentDescription = null) },
                                onClick = {
                                    fabMenuExpanded = false
                                    pasteClipboardHere()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Actualiser") },
                            leadingIcon = { Icon(Icons.Filled.Refresh, contentDescription = null) },
                            onClick = {
                                fabMenuExpanded = false
                                refreshTrigger++
                            }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (!hasStoragePermission && selectedTab == "Fichiers") {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Acc\u00e8s complet au stockage non accord\u00e9.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { requestAllStorageAccess() }) {
                            Text("Autoriser")
                        }
                    }
                }
            }

            if (selectedTab == "Fichiers") {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Rechercher") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "Effacer")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                )

                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(chips, key = { it.id }) { chip ->
                        val isSelected = activeChipId == chip.id
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier.clickable {
                                activeChipId = chip.id
                                if (chip.extensions != null) {
                                    activeExtensions = chip.extensions
                                } else {
                                    activeExtensions = null
                                    val target = chip.targetDir ?: rootStorageDir
                                    currentDir = target
                                }
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = chip.icon,
                                    contentDescription = null,
                                    tint = chip.iconTint,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = chip.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }

                val pathLabel = if (activeExtensions != null) {
                    "${currentDir.path} \u00b7 Filtre : $activeChipLabel"
                } else {
                    currentDir.path
                }
                Text(
                    text = pathLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            if (isLoadingList && selectedTab != "Stockage" && selectedTab != "FTP") {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            when (selectedTab) {
                "Stockage" -> StorageStatsView(rootStorageDir)
                "FTP" -> FtpHubScreen()
                "Corbeille" -> {
                    if (rowItems.isEmpty() && !isLoadingList) {
                        EmptyStateView("La corbeille est vide.")
                    } else {
                        var confirmEmptyTrash by remember { mutableStateOf(false) }
                        var pendingDelete by remember { mutableStateOf<Pair<File, File>?>(null) }
                        if (confirmEmptyTrash) {
                            AlertDialog(
                                onDismissRequest = { confirmEmptyTrash = false },
                                title = { Text("Vider la corbeille ?") },
                                text = { Text("Tous les éléments seront supprimés définitivement.") },
                                confirmButton = {
                                    TextButton(onClick = {
                                        confirmEmptyTrash = false
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                deleteRecursively(trashRootDir)
                                                trashRootDir.mkdirs()
                                                trashMetaDir.mkdirs()
                                            }
                                            refreshTrigger++
                                            Toast.makeText(context, "Corbeille vidée", Toast.LENGTH_SHORT).show()
                                        }
                                    }) { Text("Vider") }
                                },
                                dismissButton = { TextButton(onClick = { confirmEmptyTrash = false }) { Text("Annuler") } }
                            )
                        }
                        pendingDelete?.let { (toDelete, meta) ->
                            AlertDialog(
                                onDismissRequest = { pendingDelete = null },
                                title = { Text("Supprimer définitivement ?") },
                                text = { Text("Cet élément ne pourra plus être récupéré.") },
                                confirmButton = {
                                    TextButton(onClick = {
                                        pendingDelete = null
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                deleteRecursively(toDelete)
                                                meta.delete()
                                            }
                                            refreshTrigger++
                                        }
                                    }) { Text("Supprimer") }
                                },
                                dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Annuler") } }
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = { confirmEmptyTrash = true }) {
                                Text("Vider la corbeille")
                            }
                        }
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 80.dp)
                        ) {
                            items(rowItems, key = { it.file.absolutePath }) { row ->
                                val trashed = row.file
                                val metaFile = File(trashMetaDir, "${trashed.name}.meta")
                                val metaLines = if (metaFile.exists()) runCatching { metaFile.readLines() }.getOrDefault(emptyList()) else emptyList()
                                val originalPath = metaLines.getOrNull(0) ?: ""
                                val displayName = trashed.name.substringAfter("_", trashed.name)

                                ListItem(
                                    headlineContent = { Text(displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    supportingContent = {
                                        Text(
                                            if (originalPath.isNotBlank()) "Origine : $originalPath" else formatSize(trashed.length()),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    leadingContent = {
                                        FileLeadingVisual(file = trashed)
                                    },
                                    trailingContent = {
                                        Row {
                                            IconButton(onClick = {
                                                scope.launch {
                                                    val restored = withContext(Dispatchers.IO) {
                                                        try {
                                                            val target = if (originalPath.isNotBlank()) {
                                                                val orig = File(originalPath)
                                                                val parent = orig.parentFile ?: rootStorageDir
                                                                parent.mkdirs()
                                                                uniqueDest(parent, orig.name)
                                                            } else {
                                                                uniqueDest(rootStorageDir, displayName)
                                                            }
                                                            if (!trashed.renameTo(target)) {
                                                                copyRecursively(trashed, target)
                                                                deleteRecursively(trashed)
                                                            }
                                                            metaFile.delete()
                                                            true
                                                        } catch (_: Exception) {
                                                            false
                                                        }
                                                    }
                                                    if (restored) {
                                                        refreshTrigger++
                                                        Toast.makeText(context, "\u00c9l\u00e9ment restaur\u00e9", Toast.LENGTH_SHORT).show()
                                                    } else {
                                                        Toast.makeText(context, "Restauration impossible", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            }) {
                                                Icon(Icons.Filled.Restore, contentDescription = "Restaurer")
                                            }
                                            IconButton(onClick = { pendingDelete = Pair(trashed, metaFile) }) {
                                                Icon(Icons.Filled.DeleteForever, contentDescription = "Supprimer d\u00e9finitivement")
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
                else -> {
                    if (rowItems.isEmpty() && !isLoadingList) {
                        EmptyStateView(
                            if (selectedTab == "Fichiers" && currentDirReadOnly && activeExtensions == null) {
                                "Dossier vide ou restreint en lecture seule sans root."
                            } else {
                                "Aucun \u00e9l\u00e9ment \u00e0 afficher."
                            }
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 80.dp)
                        ) {
                            items(rowItems, key = { it.file.absolutePath }) { row ->
                                val file = row.file
                                ListItem(
                                    headlineContent = {
                                        Text(
                                            text = file.name.ifEmpty { file.path },
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    supportingContent = {
                                        if (!compactView) {
                                            Text(
                                                text = row.subtitle,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    },
                                    leadingContent = {
                                        FileLeadingVisual(file = file)
                                    },
                                    trailingContent = {
                                        IconButton(onClick = { selectedFileForAction = file }) {
                                            Icon(Icons.Filled.MoreVert, contentDescription = "Options")
                                        }
                                    },
                                    modifier = Modifier.clickable {
                                        if (file.isDirectory) {
                                            activeExtensions = null
                                            activeChipId = "tous"
                                            currentDir = file
                                        } else {
                                            openFileSmart(file)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    selectedFileForAction?.let { file ->
        val editable = !isSystemReadOnlyPath(file, sharedRootPath) && file.canWrite()
        val isFav = favorites.contains(file.absolutePath)
        AlertDialog(
            onDismissRequest = { selectedFileForAction = null },
            title = {
                Text(
                    text = file.name.ifEmpty { file.path },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = file.absolutePath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!file.isDirectory) {
                        TextButton(onClick = {
                            selectedFileForAction = null
                            openFileSmart(file)
                        }) {
                            Text("Ouvrir")
                        }
                        if (editable) {
                            TextButton(onClick = {
                                selectedFileForAction = null
                                editorTarget = file
                            }) {
                                Text("Modifier")
                            }
                        }
                    } else {
                        TextButton(onClick = {
                            selectedFileForAction = null
                            activeExtensions = null
                            activeChipId = "tous"
                            currentDir = file
                        }) {
                            Text("Ouvrir le dossier")
                        }
                    }

                    TextButton(onClick = {
                        selectedFileForAction = null
                        toggleFavorite(file)
                    }) {
                        Text(if (isFav) "Retirer des favoris" else "Ajouter aux favoris")
                    }

                    if (canWriteDirectory(currentDir, sharedRootPath)) {
                        TextButton(onClick = {
                            selectedFileForAction = null
                            importFileLauncher.launch(arrayOf("*/*"))
                        }) {
                            Text("Importer un fichier ici")
                        }
                    }

                    TextButton(onClick = {
                        selectedFileForAction = null
                        compressTarget = file
                    }) {
                        Text("Compresser…")
                    }

                    TextButton(onClick = {
                        clipboard = ClipboardState(file, ClipboardAction.COPY)
                        selectedFileForAction = null
                        Toast.makeText(context, "Pr\u00eat \u00e0 copier", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("Copier")
                    }

                    if (editable && currentDirWritable) {
                        TextButton(onClick = {
                            clipboard = ClipboardState(file, ClipboardAction.CUT)
                            selectedFileForAction = null
                            Toast.makeText(context, "Pr\u00eat \u00e0 d\u00e9placer", Toast.LENGTH_SHORT).show()
                        }) {
                            Text("D\u00e9placer")
                        }
                        TextButton(onClick = {
                            renameText = file.name
                            renameTarget = file
                            selectedFileForAction = null
                        }) {
                            Text("Renommer")
                        }
                        TextButton(onClick = {
                            selectedFileForAction = null
                            moveToTrash(file)
                        }) {
                            Text("Mettre \u00e0 la corbeille", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedFileForAction = null }) {
                    Text("Fermer")
                }
            }
        )
    }

    if (showCreateDialog != null) {
        val isFolder = showCreateDialog == "folder"
        AlertDialog(
            onDismissRequest = { showCreateDialog = null },
            title = { Text(if (isFolder) "Nouveau dossier" else "Nouvelle note") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newItemName,
                        onValueChange = { newItemName = it },
                        label = { Text(if (isFolder) "Nom du dossier" else "Nom du fichier (ex : note.txt)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (!isFolder) {
                        OutlinedTextField(
                            value = newNoteContent,
                            onValueChange = { newNoteContent = it },
                            label = { Text("Contenu") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 100.dp, max = 200.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = newItemName.trim()
                    if (trimmed.isEmpty() || !currentDirWritable) return@TextButton
                    if (!isValidFileName(trimmed)) {
                        Toast.makeText(context, "Nom invalide", Toast.LENGTH_SHORT).show()
                        return@TextButton
                    }
                    val target = File(currentDir, if (!isFolder && !trimmed.contains('.')) "$trimmed.txt" else trimmed)
                    if (target.exists()) {
                        Toast.makeText(context, "Un élément porte déjà ce nom", Toast.LENGTH_SHORT).show()
                        return@TextButton
                    }
                    val ok = try {
                        if (isFolder) {
                            target.mkdirs()
                        } else {
                            target.writeText(newNoteContent)
                            true
                        }
                    } catch (_: Exception) {
                        false
                    }
                    showCreateDialog = null
                    if (ok) {
                        refreshTrigger++
                        Toast.makeText(context, "Cr\u00e9\u00e9 : ${target.name}", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Cr\u00e9ation impossible", Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Text("Cr\u00e9er")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = null }) {
                    Text("Annuler")
                }
            }
        )
    }

    renameTarget?.let { targetFile ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Renommer") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Nouveau nom") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val clean = renameText.trim()
                    if (clean.isNotEmpty() && targetFile.parentFile != null) {
                        val dest = File(targetFile.parentFile, clean)
                        if (!isValidFileName(clean)) {
                            Toast.makeText(context, "Nom invalide", Toast.LENGTH_SHORT).show()
                            return@TextButton
                        }
                        val sameFile = dest.absolutePath.equals(targetFile.absolutePath, ignoreCase = true)
                        if (dest.exists() && !sameFile) {
                            Toast.makeText(context, "Un élément porte déjà ce nom", Toast.LENGTH_SHORT).show()
                            return@TextButton
                        }
                        val ok = targetFile.renameTo(dest)
                        renameTarget = null
                        if (ok) {
                            refreshTrigger++
                            Toast.makeText(context, "Renomm\u00e9 en ${dest.name}", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "Renommage impossible", Toast.LENGTH_SHORT).show()
                        }
                    }
                }) {
                    Text("Valider")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("Annuler")
                }
            }
        )
    }

    kernelPreviewTarget?.let { kFile ->
        AlertDialog(
            onDismissRequest = { kernelPreviewTarget = null },
            title = {
                Text(
                    text = "${kFile.name} (Lecture seule)",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            text = {
                val vScroll = rememberScrollState()
                val hScroll = rememberScrollState()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 200.dp, max = 420.dp)
                        .verticalScroll(vScroll)
                        .horizontalScroll(hScroll)
                ) {
                    Text(
                        text = kernelPreviewText,
                        softWrap = false,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { kernelPreviewTarget = null }) {
                    Text("Fermer")
                }
            }
        )
    }

    archiveTarget?.let { arch ->
        ArchiveViewerScreen(file = arch, onClose = {
            archiveTarget = null
            refreshTrigger++
        })
    }

    compressTarget?.let { t ->
        CompressScreen(target = t, onClose = {
            compressTarget = null
            refreshTrigger++
        })
    }

    imageTarget?.let { img ->
        ImageViewerScreen(file = img, onClose = { imageTarget = null })
    }

    mediaTarget?.let { media ->
        MediaPlayerScreen(file = media, onClose = { mediaTarget = null })
    }

    editorTarget?.let { ed ->
        TextEditor(file = ed, onClose = {
            editorTarget = null
            refreshTrigger++
        })
    }
}

@Composable
private fun FileLeadingVisual(file: File) {
    val ext = remember(file.absolutePath) { file.extension.lowercase() }
    val isArchive = remember(file.absolutePath) { !file.isDirectory && ArchiveManager.isArchive(file) }
    val supportsPreview = !file.isDirectory && (ext in IMAGE_EXTENSIONS || ext in VIDEO_EXTENSIONS)
    val cacheKey = "${file.absolutePath}_${file.lastModified()}"
    var thumb by remember(cacheKey) {
        mutableStateOf(if (supportsPreview) ThumbnailCache.get(cacheKey) else null)
    }

    LaunchedEffect(cacheKey) {
        if (supportsPreview && thumb == null) {
            thumb = withContext(Dispatchers.IO) { decodeThumbnailSafe(file) }
        }
    }

    if (thumb != null) {
        Image(
            bitmap = thumb!!,
            contentDescription = file.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(8.dp))
        )
    } else {
        val (icon, tint) = when {
            file.isDirectory -> Icons.Filled.Folder to Color(0xFF5B5CE6)
            ext in IMAGE_EXTENSIONS -> Icons.Filled.Image to Color(0xFFEC4899)
            ext in VIDEO_EXTENSIONS -> Icons.Filled.VideoLibrary to Color(0xFFF59E0B)
            ext in AUDIO_EXTENSIONS -> Icons.Filled.MusicNote to Color(0xFF10B981)
            ext == "pdf" -> Icons.Filled.PictureAsPdf to Color(0xFFEF4444)
            ext == "apk" -> Icons.Filled.Android to Color(0xFF84CC16)
            isArchive -> Icons.Filled.FolderZip to Color(0xFFF97316)
            ext in DOC_EXTENSIONS -> Icons.Filled.Description to Color(0xFF3B82F6)
            else -> Icons.AutoMirrored.Filled.InsertDriveFile to MaterialTheme.colorScheme.primary
        }
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(32.dp)
        )
    }
}

@Composable
private fun StorageStatsView(rootDir: File) {
    val stat = remember(rootDir.absolutePath) { StatFs(rootDir.absolutePath) }
    val total = stat.totalBytes
    val free = stat.availableBytes
    val used = (total - free).coerceAtLeast(0L)
    val ratio = if (total > 0L) (used.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Stockage interne", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
        Text("Utilis\u00e9 : ${formatSize(used)} / ${formatSize(total)}")
        Text("Disponible : ${formatSize(free)}")
    }
}

@Composable
private fun EmptyStateView(message: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun checkStoragePermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }
}

private fun queryRecentMediaFiles(context: Context, showHidden: Boolean): List<File> {
    val result = mutableListOf<File>()
    val projection = arrayOf(MediaStore.Files.FileColumns.DATA)
    val sortOrder = "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
    try {
        context.contentResolver.query(
            MediaStore.Files.getContentUri("external"),
            projection,
            null,
            null,
            sortOrder
        )?.use { cursor ->
            val dataIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
            while (cursor.moveToNext() && result.size < 60) {
                if (dataIdx >= 0) {
                    val path = cursor.getString(dataIdx)
                    if (!path.isNullOrBlank()) {
                        val f = File(path)
                        if (f.exists() && f.isFile && (showHidden || !f.name.startsWith("."))) {
                            result.add(f)
                        }
                    }
                }
            }
        }
    } catch (_: Exception) { }
    return result
}

private fun searchFilesRecursive(
    root: File,
    query: String,
    showHidden: Boolean,
    maxDepth: Int,
    depth: Int = 0
): List<File> {
    if (depth > maxDepth) return emptyList()
    val matches = mutableListOf<File>()
    val children = try { root.listFiles() } catch (_: Exception) { null } ?: return emptyList()
    for (child in children) {
        val lowerName = child.name.lowercase()
        if (!showHidden && (child.name.startsWith(".") || lowerName in SKIPPED_SCAN_DIRS)) continue
        if (child.name.contains(query, ignoreCase = true)) {
            matches.add(child)
        }
        if (child.isDirectory && depth < maxDepth) {
            matches.addAll(searchFilesRecursive(child, query, showHidden, maxDepth, depth + 1))
        }
    }
    return matches.take(120)
}

internal fun isValidFileName(name: String): Boolean =
    name.isNotBlank() && name != "." && name != ".." && !name.contains('/') && !name.contains('\u0000')

private fun isInsideItself(src: File, targetDir: File): Boolean {
    if (!src.isDirectory) return false
    return try {
        val s = src.canonicalPath
        val t = targetDir.canonicalPath
        t == s || t.startsWith(s + File.separator)
    } catch (_: Exception) {
        false
    }
}

internal fun uniqueDest(parent: File, name: String): File {
    var candidate = File(parent, name)
    if (!candidate.exists()) return candidate
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var i = 1
    while (candidate.exists()) {
        candidate = File(parent, "$base ($i)$ext")
        i++
    }
    return candidate
}

private fun copyRecursively(src: File, dst: File) {
    if (src.isDirectory) {
        dst.mkdirs()
        src.listFiles()?.forEach { child ->
            copyRecursively(child, File(dst, child.name))
        }
    } else {
        dst.parentFile?.mkdirs()
        src.inputStream().use { input ->
            dst.outputStream().use { output -> input.copyTo(output) }
        }
    }
}

private fun deleteRecursively(target: File) {
    if (target.isDirectory) {
        target.listFiles()?.forEach { deleteRecursively(it) }
    }
    target.delete()
}

fun formatSize(bytes: Long): String {
    if (bytes <= 0L) return "0 o"
    val units = arrayOf("o", "Ko", "Mo", "Go", "To")
    var value = bytes.toDouble()
    var idx = 0
    while (value >= 1024.0 && idx < units.lastIndex) {
        value /= 1024.0
        idx++
    }
    return String.format(Locale.getDefault(), "%.1f %s", value, units[idx])
}

fun formatDate(timestamp: Long): String {
    if (timestamp <= 0L) return ""
    return SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(timestamp))
}
