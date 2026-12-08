package com.monapp.gestionnaire

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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

private data class QuickShortcut(
    val label: String,
    val targetDir: File,
    val extensionFilter: Set<String>? = null
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val prefs = remember { getSharedPreferences("mon_gestionnaire_prefs", Context.MODE_PRIVATE) }
            var darkTheme by remember { mutableStateOf(prefs.getBoolean("dark_theme", false)) }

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

private fun isSharedStoragePath(file: File): Boolean {
    val sharedRoot = try {
        Environment.getExternalStorageDirectory().canonicalPath
    } catch (_: Exception) {
        Environment.getExternalStorageDirectory().absolutePath
    }
    val targetPath = try {
        file.canonicalPath
    } catch (_: Exception) {
        file.absolutePath
    }
    return targetPath == sharedRoot || targetPath.startsWith("$sharedRoot/")
}

private fun isSystemReadOnlyPath(file: File): Boolean = !isSharedStoragePath(file)

private fun canWriteDirectory(dir: File): Boolean {
    if (!isSharedStoragePath(dir)) return false
    if (!dir.exists() || !dir.isDirectory || !dir.canWrite()) return false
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

private fun listRootEntries(): List<File> {
    val root = File("/")
    val discovered = LinkedHashMap<String, File>()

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

    return discovered.values.sortedWith(
        compareBy<File>({ isSystemReadOnlyPath(it) }, { !it.isDirectory }, { it.name.lowercase() })
    )
}

private fun listDirectoryEntries(dir: File): List<File> {
    if (dir.path == "/") return listRootEntries()
    return try {
        dir.listFiles()?.sortedWith(
            compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })
        ) ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }
}

private fun collectFilesByExtensions(
    root: File,
    extensions: Set<String>,
    maxDepth: Int = 4,
    depth: Int = 0
): List<File> {
    if (!root.exists() || depth > maxDepth) return emptyList()
    val matches = mutableListOf<File>()
    val children = try { root.listFiles() } catch (_: Exception) { null } ?: return emptyList()
    for (child in children) {
        if (child.isFile && child.extension.lowercase() in extensions) {
            matches.add(child)
        } else if (child.isDirectory && depth < maxDepth && !child.name.startsWith(".")) {
            matches.addAll(collectFilesByExtensions(child, extensions, maxDepth, depth + 1))
        }
    }
    return matches.sortedByDescending { it.lastModified() }.take(150)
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
            sb.take(maxChars).toString() + "\n\n...(sortie tronquée)"
        } else if (sb.isEmpty()) {
            "(Fichier virtuel ou vide)"
        } else {
            sb.toString()
        }
    } catch (_: Exception) {
        "Lecture restreinte par le système (accès refusé ou fichier virtuel)."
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
    val trashRootDir = remember { File(rootStorageDir, ".CorbeilleApp") }
    val trashMetaDir = remember { File(trashRootDir, ".meta") }

    val shortcuts = remember(rootStorageDir) {
        listOf(
            QuickShortcut("Interne", rootStorageDir),
            QuickShortcut("Download", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)),
            QuickShortcut("Documents", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)),
            QuickShortcut("DCIM", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)),
            QuickShortcut("Images", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")),
            QuickShortcut("Vidéo", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), setOf("mp4", "mkv", "avi", "mov", "webm")),
            QuickShortcut("Audio", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), setOf("mp3", "wav", "ogg", "m4a", "flac")),
            QuickShortcut("PDF", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), setOf("pdf"))
        )
    }

    var hasStoragePermission by remember { mutableStateOf(checkStoragePermission(context)) }
    var currentDir by remember { mutableStateOf(rootStorageDir) }
    var activeFilterExtensions by remember { mutableStateOf<Set<String>?>(null) }
    var selectedShortcutLabel by remember { mutableStateOf("Interne") }
    var selectedTab by remember { mutableStateOf("Fichiers") }
    var searchQuery by remember { mutableStateOf("") }
    var searchActive by remember { mutableStateOf(false) }
    var refreshTrigger by remember { mutableIntStateOf(0) }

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
            if (!canWriteDirectory(currentDir)) {
                Toast.makeText(context, "Dossier en lecture seule", Toast.LENGTH_SHORT).show()
                return@rememberLauncherForActivityResult
            }
            scope.launch {
                val imported = withContext(Dispatchers.IO) {
                    importUriToDirectory(context, uri, currentDir)
                }
                if (imported != null) {
                    Toast.makeText(context, "Importé : ${imported.name}", Toast.LENGTH_SHORT).show()
                    refreshTrigger++
                } else {
                    Toast.makeText(context, "Échec de l'importation", Toast.LENGTH_SHORT).show()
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

    fun toggleFavorite(file: File) {
        val updated = favorites.toMutableSet()
        val path = file.absolutePath
        if (updated.contains(path)) {
            updated.remove(path)
            Toast.makeText(context, "Retiré des favoris", Toast.LENGTH_SHORT).show()
        } else {
            updated.add(path)
            Toast.makeText(context, "Ajouté aux favoris", Toast.LENGTH_SHORT).show()
        }
        favorites = updated
        prefs.edit().putStringSet("favorites", updated).apply()
    }

    fun moveToTrash(file: File) {
        if (isSystemReadOnlyPath(file)) {
            Toast.makeText(context, "Partition système en lecture seule", Toast.LENGTH_SHORT).show()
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
                Toast.makeText(context, "Déplacé dans la corbeille", Toast.LENGTH_SHORT).show()
                refreshTrigger++
            } else {
                Toast.makeText(context, "Impossible de déplacer vers la corbeille", Toast.LENGTH_SHORT).show()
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
            ext in listOf("jpg", "jpeg", "png", "webp", "gif", "bmp") -> imageTarget = file
            ext in listOf("mp4", "mkv", "avi", "mov", "webm", "mp3", "wav", "ogg", "m4a", "flac") -> mediaTarget = file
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

    val currentDirWritable = remember(currentDir.absolutePath, refreshTrigger, selectedTab) {
        canWriteDirectory(currentDir)
    }

    val currentDirReadOnly = remember(currentDir.absolutePath, selectedTab) {
        isSystemReadOnlyPath(currentDir)
    }

    BackHandler(enabled = true) {
        when {
            kernelPreviewTarget != null -> kernelPreviewTarget = null
            editorTarget != null -> editorTarget = null
            archiveTarget != null -> archiveTarget = null
            imageTarget != null -> imageTarget = null
            mediaTarget != null -> mediaTarget = null
            selectedFileForAction != null -> selectedFileForAction = null
            renameTarget != null -> renameTarget = null
            showCreateDialog != null -> showCreateDialog = null
            searchActive -> {
                searchActive = false
                searchQuery = ""
            }
            activeFilterExtensions != null -> {
                activeFilterExtensions = null
            }
            selectedTab == "Fichiers" && currentDir.absolutePath != rootStorageDir.absolutePath && currentDir.path != "/" -> {
                currentDir = currentDir.parentFile ?: rootStorageDir
            }
            else -> {
                (context as? ComponentActivity)?.finish()
            }
        }
    }

    val itemsList: List<File> by remember(
        currentDir.absolutePath,
        selectedTab,
        refreshTrigger,
        searchQuery,
        hasStoragePermission,
        activeFilterExtensions
    ) {
        mutableStateOf(
            when (selectedTab) {
                "Fichiers" -> {
                    val base = when {
                        searchQuery.isNotBlank() -> searchFilesRecursive(currentDir, searchQuery.trim(), maxDepth = 4)
                        activeFilterExtensions != null -> collectFilesByExtensions(rootStorageDir, activeFilterExtensions!!)
                        else -> listDirectoryEntries(currentDir)
                    }
                    base.filter { it.absolutePath != trashRootDir.absolutePath }
                }
                "Récents" -> queryRecentMediaFiles(context)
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
        )
    }

    val tabs = listOf("Fichiers", "Récents", "Favoris", "Stockage", "FTP", "Corbeille")

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (searchActive) {
                        TextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Rechercher...") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Column {
                            Text(
                                text = when {
                                    selectedTab != "Fichiers" -> selectedTab
                                    activeFilterExtensions != null -> "Filtre : $selectedShortcutLabel"
                                    currentDir.path == "/" -> "/ (Racine)"
                                    currentDir.absolutePath == rootStorageDir.absolutePath -> "Stockage interne"
                                    else -> currentDir.name.ifEmpty { currentDir.path }
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (selectedTab == "Fichiers") {
                                val alias = resolveAliasTarget(currentDir)
                                val status = if (currentDirWritable) "Écriture autorisée" else "Lecture seule"
                                Text(
                                    text = if (alias != null) "$status -> $alias" else "${currentDir.path} · $status",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                },
                navigationIcon = {
                    if (searchActive) {
                        IconButton(onClick = {
                            searchActive = false
                            searchQuery = ""
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Fermer la recherche")
                        }
                    } else if (selectedTab == "Fichiers" && (activeFilterExtensions != null || currentDir.path != "/")) {
                        IconButton(onClick = {
                            if (activeFilterExtensions != null) {
                                activeFilterExtensions = null
                            } else {
                                currentDir = currentDir.parentFile ?: rootStorageDir
                            }
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                        }
                    }
                },
                actions = {
                    if (selectedTab == "Fichiers" && !searchActive) {
                        IconButton(onClick = { searchActive = true }) {
                            Icon(Icons.Filled.Search, contentDescription = "Rechercher")
                        }
                        IconButton(onClick = {
                            activeFilterExtensions = null
                            selectedShortcutLabel = "Interne"
                            currentDir = rootStorageDir
                        }) {
                            Icon(Icons.Filled.Home, contentDescription = "Stockage interne")
                        }
                        if (currentDir.path != "/") {
                            IconButton(onClick = {
                                activeFilterExtensions = null
                                currentDir = File("/")
                            }) {
                                Icon(Icons.Filled.Storage, contentDescription = "Racine système /")
                            }
                        }
                    }
                    IconButton(onClick = { refreshTrigger++ }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Actualiser")
                    }
                    IconButton(onClick = onToggleTheme) {
                        Icon(
                            if (darkTheme) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                            contentDescription = "Thème"
                        )
                    }
                }
            )
        },
        bottomBar = {
            Column {
                if (clipboard != null && selectedTab == "Fichiers" && currentDirWritable) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${if (clipboard!!.action == ClipboardAction.COPY) "Copier" else "Déplacer"} : ${clipboard!!.file.name}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            TextButton(onClick = {
                                val clip = clipboard ?: return@TextButton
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
                                        Toast.makeText(context, "Opération terminée", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, "Échec de l'opération", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }) {
                                Text("Coller")
                            }
                            IconButton(onClick = { clipboard = null }) {
                                Icon(Icons.Filled.Close, contentDescription = "Annuler")
                            }
                        }
                    }
                }

                ScrollableTabRow(
                    selectedTabIndex = tabs.indexOf(selectedTab).coerceAtLeast(0),
                    edgePadding = 8.dp
                ) {
                    tabs.forEach { tab ->
                        Tab(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            text = { Text(tab) }
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            if (selectedTab == "Fichiers" && currentDirWritable) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallFloatingActionButton(onClick = {
                        importFileLauncher.launch(arrayOf("*/*"))
                    }) {
                        Icon(Icons.Filled.FileOpen, contentDescription = "Importer")
                    }
                    SmallFloatingActionButton(onClick = {
                        newNoteContent = ""
                        newItemName = ""
                        showCreateDialog = "note"
                    }) {
                        Icon(Icons.Filled.NoteAdd, contentDescription = "Nouvelle note")
                    }
                    FloatingActionButton(onClick = {
                        newItemName = ""
                        showCreateDialog = "folder"
                    }) {
                        Icon(Icons.Filled.CreateNewFolder, contentDescription = "Nouveau dossier")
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
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Accès complet au stockage non accordé.",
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
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(shortcuts, key = { it.label }) { shortcut ->
                        val selected = selectedShortcutLabel == shortcut.label &&
                            (shortcut.extensionFilter == activeFilterExtensions)
                        FilterChip(
                            selected = selected,
                            onClick = {
                                selectedShortcutLabel = shortcut.label
                                if (shortcut.extensionFilter != null) {
                                    activeFilterExtensions = shortcut.extensionFilter
                                } else {
                                    activeFilterExtensions = null
                                    if (!shortcut.targetDir.exists()) {
                                        shortcut.targetDir.mkdirs()
                                    }
                                    currentDir = shortcut.targetDir
                                }
                            },
                            label = { Text(shortcut.label) }
                        )
                    }
                }
            }

            when (selectedTab) {
                "Stockage" -> StorageStatsView(rootStorageDir)
                "FTP" -> FtpHubScreen()
                "Corbeille" -> {
                    if (itemsList.isEmpty()) {
                        EmptyStateView("La corbeille est vide.")
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        deleteRecursively(trashRootDir)
                                        trashRootDir.mkdirs()
                                        trashMetaDir.mkdirs()
                                    }
                                    refreshTrigger++
                                    Toast.makeText(context, "Corbeille vidée", Toast.LENGTH_SHORT).show()
                                }
                            }) {
                                Text("Vider la corbeille")
                            }
                        }
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            items(itemsList, key = { it.absolutePath }) { trashed ->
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
                                        Icon(
                                            if (trashed.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                                            contentDescription = null
                                        )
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
                                                        Toast.makeText(context, "Élément restauré", Toast.LENGTH_SHORT).show()
                                                    } else {
                                                        Toast.makeText(context, "Restauration impossible", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            }) {
                                                Icon(Icons.Filled.Restore, contentDescription = "Restaurer")
                                            }
                                            IconButton(onClick = {
                                                scope.launch {
                                                    withContext(Dispatchers.IO) {
                                                        deleteRecursively(trashed)
                                                        metaFile.delete()
                                                    }
                                                    refreshTrigger++
                                                }
                                            }) {
                                                Icon(Icons.Filled.DeleteForever, contentDescription = "Supprimer définitivement")
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
                else -> {
                    if (itemsList.isEmpty()) {
                        EmptyStateView(
                            if (selectedTab == "Fichiers" && currentDirReadOnly && activeFilterExtensions == null) {
                                "Dossier vide ou restreint en lecture seule sans root."
                            } else {
                                "Aucun élément à afficher."
                            }
                        )
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            items(itemsList, key = { it.absolutePath }) { file ->
                                val isFav = favorites.contains(file.absolutePath)
                                val aliasTarget = resolveAliasTarget(file)
                                val roBadge = if (isSystemReadOnlyPath(file)) " · RO" else ""
                                val subtitle = when {
                                    file.isDirectory -> "Dossier$roBadge${aliasTarget?.let { " -> $it" } ?: ""}"
                                    else -> "${formatSize(file.length())} · ${formatDate(file.lastModified())}$roBadge"
                                }

                                ListItem(
                                    headlineContent = {
                                        Text(
                                            text = file.name.ifEmpty { file.path },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            text = subtitle,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    leadingContent = {
                                        Icon(
                                            imageVector = if (file.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                                            contentDescription = null,
                                            tint = if (file.isDirectory) Color(0xFFF59E0B) else MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    trailingContent = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(onClick = { toggleFavorite(file) }) {
                                                Icon(
                                                    imageVector = if (isFav) Icons.Filled.Star else Icons.Filled.StarBorder,
                                                    contentDescription = "Favori",
                                                    tint = if (isFav) Color(0xFFEAB308) else MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            IconButton(onClick = { selectedFileForAction = file }) {
                                                Icon(Icons.Filled.MoreVert, contentDescription = "Options")
                                            }
                                        }
                                    },
                                    modifier = Modifier.clickable {
                                        if (file.isDirectory) {
                                            activeFilterExtensions = null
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
        val editable = !isSystemReadOnlyPath(file) && file.canWrite()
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
                            activeFilterExtensions = null
                            currentDir = file
                        }) {
                            Text("Ouvrir le dossier")
                        }
                    }

                    TextButton(onClick = {
                        clipboard = ClipboardState(file, ClipboardAction.COPY)
                        selectedFileForAction = null
                        Toast.makeText(context, "Prêt à copier", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("Copier")
                    }

                    if (editable && currentDirWritable) {
                        TextButton(onClick = {
                            clipboard = ClipboardState(file, ClipboardAction.CUT)
                            selectedFileForAction = null
                            Toast.makeText(context, "Prêt à déplacer", Toast.LENGTH_SHORT).show()
                        }) {
                            Text("Déplacer")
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
                            Text("Mettre à la corbeille", color = MaterialTheme.colorScheme.error)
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
                    val target = File(currentDir, if (!isFolder && !trimmed.contains('.')) "$trimmed.txt" else trimmed)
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
                        Toast.makeText(context, "Créé : ${target.name}", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Création impossible", Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Text("Créer")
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
                        val ok = targetFile.renameTo(dest)
                        renameTarget = null
                        if (ok) {
                            refreshTrigger++
                            Toast.makeText(context, "Renommé en ${dest.name}", Toast.LENGTH_SHORT).show()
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
        Text("Utilisé : ${formatSize(used)} / ${formatSize(total)}")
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

private fun queryRecentMediaFiles(context: Context): List<File> {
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
            while (cursor.moveToNext() && result.size < 80) {
                if (dataIdx >= 0) {
                    val path = cursor.getString(dataIdx)
                    if (!path.isNullOrBlank()) {
                        val f = File(path)
                        if (f.exists() && f.isFile) {
                            result.add(f)
                        }
                    }
                }
            }
        }
    } catch (_: Exception) { }
    return result
}

private fun searchFilesRecursive(root: File, query: String, maxDepth: Int, depth: Int = 0): List<File> {
    if (depth > maxDepth) return emptyList()
    val matches = mutableListOf<File>()
    val children = try { root.listFiles() } catch (_: Exception) { null } ?: return emptyList()
    for (child in children) {
        if (child.name.contains(query, ignoreCase = true)) {
            matches.add(child)
        }
        if (child.isDirectory && depth < maxDepth) {
            matches.addAll(searchFilesRecursive(child, query, maxDepth, depth + 1))
        }
    }
    return matches.take(150)
}

private fun uniqueDest(parent: File, name: String): File {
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
