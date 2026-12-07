package com.monapp.gestionnaire

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.util.*

/*
 * AndroidManifest.xml : vérifie que tu as bien :
 *
 * <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE"
 *     android:maxSdkVersion="32" />
 * <uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE"
 *     android:maxSdkVersion="29" />
 * <uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE"
 *     tools:ignore="ScopedStorage" />
 *
 * et dans <application> pour Android 10 :
 * android:requestLegacyExternalStorage="true"
 *
 * Dépendance à ajouter dans build.gradle pour les icônes Visibility/VisibilityOff :
 * implementation("androidx.compose.material:material-icons-extended")
 */

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var isDark by remember { mutableStateOf(false) }
            val colorScheme = if (isDark) {
                darkColorScheme(
                    primary = Color(0xFF6366F1),
                    secondary = Color(0xFF8B5CF6),
                    background = Color(0xFF0F172A),
                    surface = Color(0xFF1E293B),
                    onBackground = Color(0xFFF1F5F9),
                    onSurface = Color(0xFFF1F5F9)
                )
            } else {
                lightColorScheme(
                    primary = Color(0xFF6366F1),
                    secondary = Color(0xFF8B5CF6),
                    background = Color(0xFFF1F5F9),
                    surface = Color(0xFFFFFFFF),
                    onBackground = Color(0xFF0F172A),
                    onSurface = Color(0xFF0F172A)
                )
            }
            MaterialTheme(colorScheme = colorScheme) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    FileManagerApp(isDark = isDark, onToggleTheme = { isDark = !isDark })
                }
            }
        }
    }
}

data class CategoryItem(val name: String, val icon: ImageVector, val color: Color)

/* ---------- Helpers permission ---------- */

private fun hasStoragePermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED &&
        context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }
}

/* ---------- Helpers racine système (/) en lecture seule ---------- */

private val androidSystemRoot = File("/")

/** Vrai si le répertoire est hors du stockage interne partagé (/storage/emulated/0). */
private fun isSystemReadOnlyPath(dir: File, sharedRoot: File): Boolean {
    val canonicalDir = try { dir.canonicalPath } catch (_: Exception) { dir.absolutePath }
    val canonicalShared = try { sharedRoot.canonicalPath } catch (_: Exception) { sharedRoot.absolutePath }
    val isInsideShared = canonicalDir == canonicalShared || canonicalDir.startsWith("$canonicalShared/")
    return !isInsideShared
}

/** Vrai si on peut créer, renommer, déplacer ou supprimer dans ce dossier. */
private fun canWriteDirectory(dir: File, sharedRoot: File): Boolean {
    return !isSystemReadOnlyPath(dir, sharedRoot) && dir.canWrite()
}

/** Renvoie la cible canonique si elle diffère du chemin absolu, sinon null. */
private fun resolveAliasTarget(file: File): String? {
    return try {
        val canon = file.canonicalPath
        if (canon != file.absolutePath) canon else null
    } catch (_: Exception) {
        null
    }
}

/** Lecture sûre ligne par ligne d'un fichier virtuel (/proc/...) ou sans extension. */
private fun readKernelFileSafe(file: File, maxLines: Int = 800): String {
    return try {
        val sb = StringBuilder()
        var count = 0
        BufferedReader(FileReader(file)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null && count < maxLines) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
                count++
            }
        }
        if (sb.isEmpty()) "Fichier vide ou non lisible sans root." else sb.toString()
    } catch (_: Exception) {
        "Lecture impossible sur cet appareil sans root."
    }
}

/* ---------- Helpers corbeille ---------- */

private fun trashDir(rootDir: File): File = File(rootDir, ".CorbeilleApp")

/** Copie un fichier vers une destination sans écraser : nom (1).ext, nom (2).ext... */
private fun uniqueDest(dir: File, name: String): File {
    var candidate = File(dir, name)
    if (!candidate.exists()) return candidate
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var i = 1
    while (candidate.exists()) {
        candidate = File(dir, "$base ($i)$ext")
        i++
    }
    return candidate
}

/** Déplace vers la corbeille en conservant le chemin d'origine dans un fichier .meta */
private fun moveToTrash(rootDir: File, file: File): Boolean {
    if (isSystemReadOnlyPath(file.parentFile ?: file, rootDir)) return false
    val tDir = trashDir(rootDir)
    if (!tDir.exists()) tDir.mkdirs()
    val dest = uniqueDest(tDir, file.name)
    val ok = if (file.isDirectory) {
        if (file.renameTo(dest)) true
        else {
            val copied = file.copyRecursively(dest, overwrite = true)
            if (copied) file.deleteRecursively()
            copied
        }
    } else {
        if (file.renameTo(dest)) true
        else {
            val copied = file.copyTo(dest, overwrite = true).exists()
            if (copied) file.delete()
            copied
        }
    }
    if (ok) {
        val meta = JSONObject().put("originalPath", file.absolutePath)
        File(tDir, dest.name + ".meta").writeText(meta.toString())
    }
    return ok
}

/** Restaure un élément de la corbeille à son emplacement d'origine (ou à la racine). */
private fun restoreFromTrash(rootDir: File, entry: File): String {
    val metaFile = File(trashDir(rootDir), entry.name + ".meta")
    var originalParent: File? = null
    if (metaFile.exists()) {
        try {
            originalParent = File(JSONObject(metaFile.readText()).optString("originalPath", "")).parentFile
        } catch (_: Exception) { }
    }
    val targetDir = if (originalParent != null && originalParent.exists() && canWriteDirectory(originalParent, rootDir)) {
        originalParent
    } else {
        rootDir
    }
    val dest = uniqueDest(targetDir, entry.name)
    val ok = if (entry.renameTo(dest)) true
    else {
        val copied = entry.copyRecursively(dest, overwrite = true)
        if (copied) entry.deleteRecursively()
        copied
    }
    if (ok) metaFile.delete()
    return if (ok) dest.parentFile?.name ?: "" else ""
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileManagerApp(isDark: Boolean, onToggleTheme: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("fm_prefs", Context.MODE_PRIVATE) }

    /* ---------- Permissions (gère Android ≤ 10 ET 11+) ---------- */
    var hasPermission by remember { mutableStateOf(hasStoragePermission(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) hasPermission = hasStoragePermission(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val legacyPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    if (!hasPermission) {
        PermissionScreen(
            onRequestLegacy = {
                legacyPermissionLauncher.launch(
                    arrayOf(
                        android.Manifest.permission.READ_EXTERNAL_STORAGE,
                        android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                    )
                )
            },
            hasLegacyFlow = Build.VERSION.SDK_INT < Build.VERSION_CODES.R
        )
        return
    }

    val rootDir = Environment.getExternalStorageDirectory()
    var currentDir by remember { mutableStateOf(rootDir) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("Tous") }
    var selectedTab by remember { mutableStateOf("Fichiers") }
    var isGridView by remember { mutableStateOf(false) }
    var sortByName by remember { mutableStateOf(true) }
    var showHidden by remember { mutableStateOf(false) }
    var refreshTrigger by remember { mutableIntStateOf(0) }

    // États des menus et dialogues
    var showCreateSheet by remember { mutableStateOf(false) }
    var createDialogType by remember { mutableStateOf<String?>(null) }
    var inputName by remember { mutableStateOf("") }
    var inputNoteContent by remember { mutableStateOf("") }
    var selectedFileForAction by remember { mutableStateOf<File?>(null) }
    var renameTarget by remember { mutableStateOf<File?>(null) }
    var trashActionTarget by remember { mutableStateOf<File?>(null) }
    var clipboardFile by remember { mutableStateOf<Pair<File, Boolean>?>(null) }

    // Visionneuses / archives / éditeur / racine
    var archiveTarget by remember { mutableStateOf<File?>(null) }
    var imageTarget by remember { mutableStateOf<File?>(null) }
    var mediaTarget by remember { mutableStateOf<File?>(null) }
    var editorTarget by remember { mutableStateOf<File?>(null) }
    var kernelPreviewTitle by remember { mutableStateOf<String?>(null) }
    var kernelPreviewContent by remember { mutableStateOf<String?>(null) }
    var rootFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var rootLoading by remember { mutableStateOf(false) }

    val isSystemRootActive = selectedTab == "Fichiers" && isSystemReadOnlyPath(currentDir, rootDir)

    fun checkWritableOrToast(targetDir: File): Boolean {
        if (!canWriteDirectory(targetDir, rootDir)) {
            Toast.makeText(context, "Racine Android en lecture seule", Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    /** Ouvre un élément : dossier, fichier système (/proc), archive, image, vidéo/audio, texte. */
    fun handleFileClick(file: File) {
        if (file.isDirectory && selectedTab == "Fichiers") {
            currentDir = file
            return
        }
        if (selectedTab == "Corbeille") {
            trashActionTarget = file
            return
        }
        if (!file.isFile) { selectedFileForAction = file; return }
        if (file.absolutePath.startsWith("/proc/") && file.extension.isEmpty()) {
            scope.launch {
                val content = withContext(Dispatchers.IO) { readKernelFileSafe(file) }
                kernelPreviewTitle = file.absolutePath
                kernelPreviewContent = content
            }
            return
        }
        val ext = file.extension.lowercase()
        when {
            ext in listOf("jpg", "jpeg", "png", "gif", "webp", "bmp") -> imageTarget = file
            ext in listOf("mp4", "mkv", "avi", "mov", "webm", "mp3", "wav", "ogg", "m4a", "flac") -> mediaTarget = file
            ArchiveManager.isArchive(file) -> archiveTarget = file
            ext in listOf("txt", "md", "log", "json", "xml", "html", "css", "js", "kt", "csv") || ext.isEmpty() -> editorTarget = file
            else -> selectedFileForAction = file
        }
    }

    /* ---------- Favoris persistés (SharedPreferences) ---------- */
    val favorites = remember {
        mutableStateListOf<String>().apply {
            addAll(prefs.getStringSet("favorites", emptySet()) ?: emptySet())
        }
    }
    LaunchedEffect(favorites.joinToString("\u0000")) {
        prefs.edit().putStringSet("favorites", favorites.toSet()).apply()
    }

    /* ---------- Catégories multimédias : scan via MediaStore ---------- */
    var categoryFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var categoryLoading by remember { mutableStateOf(false) }
    val isMediaCategory = selectedCategory in listOf("Images", "Vidéos", "Audio", "Documents", "PDF", "APK", "Archives")
    LaunchedEffect(selectedCategory, refreshTrigger) {
        if (selectedCategory == "Archives") {
            categoryLoading = true
            categoryFiles = withContext(Dispatchers.IO) {
                val archiveExt = listOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso", "img", "cab", "deb", "rpm", "jar")
                try {
                    rootDir.walkTopDown()
                        .maxDepth(8)
                        .onEnter { !it.name.startsWith(".") }
                        .filter { it.isFile && it.extension.lowercase() in archiveExt }
                        .take(500)
                        .toList()
                } catch (_: Exception) { emptyList() }
            }
            categoryLoading = false
        } else if (isMediaCategory) {
            categoryLoading = true
            categoryFiles = withContext(Dispatchers.IO) {
                val collection = when (selectedCategory) {
                    "Images" -> android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    "Vidéos" -> android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    "Audio" -> android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    else -> android.provider.MediaStore.Files.getContentUri("external")
                }
                val allowedExt = when (selectedCategory) {
                    "Images" -> listOf("jpg", "jpeg", "png", "gif", "webp")
                    "Vidéos" -> listOf("mp4", "mkv", "avi", "mov")
                    "Audio" -> listOf("mp3", "wav", "ogg", "m4a", "flac")
                    "Documents" -> listOf("doc", "docx", "txt", "xls", "xlsx", "ppt", "pptx", "csv")
                    "PDF" -> listOf("pdf")
                    "APK" -> listOf("apk")
                    else -> emptyList()
                }
                val out = mutableListOf<File>()
                try {
                    context.contentResolver.query(
                        collection,
                        arrayOf(android.provider.MediaStore.MediaColumns.DATA),
                        null, null,
                        "${android.provider.MediaStore.MediaColumns.DATE_MODIFIED} DESC"
                    )?.use { cursor ->
                        val idx = cursor.getColumnIndexOrThrow(android.provider.MediaStore.MediaColumns.DATA)
                        while (cursor.moveToNext() && out.size < 1000) {
                            val p = cursor.getString(idx) ?: continue
                            val f = File(p)
                            if (f.exists() && f.extension.lowercase() in allowedExt) out.add(f)
                        }
                    }
                } catch (_: Exception) { }
                out
            }
            categoryLoading = false
        }
    }

    /* ---------- Racine (/) en lecture seule, sans root : maximum possible ---------- */
    LaunchedEffect(currentDir, selectedCategory, selectedTab, refreshTrigger) {
        if (selectedTab == "Fichiers" && isSystemReadOnlyPath(currentDir, rootDir)) {
            rootLoading = true
            rootFiles = withContext(Dispatchers.IO) {
                try {
                    if (currentDir.absolutePath == "/") {
                        val directMap = linkedMapOf<String, File>()
                        currentDir.listFiles()?.forEach { f ->
                            directMap.putIfAbsent(f.name, f)
                        }

                        val discoveredNames = linkedSetOf<String>()
                        val mountsFile = File("/proc/mounts")
                        if (mountsFile.exists() && mountsFile.canRead()) {
                            readKernelFileSafe(mountsFile, maxLines = 1000).lineSequence().forEach { line ->
                                val mountPoint = line.split(" ").getOrNull(1) ?: return@forEach
                                if (mountPoint.startsWith("/") && mountPoint != "/") {
                                    val firstSegment = mountPoint.removePrefix("/").substringBefore("/")
                                    if (firstSegment.isNotEmpty()) {
                                        discoveredNames.add(firstSegment)
                                    }
                                }
                            }
                        }

                        discoveredNames.addAll(
                            listOf(
                                "acct", "apex", "bin", "bootloader", "bootstrap-apex",
                                "bt_firmware", "cache", "config", "cust", "d", "data",
                                "data_mirror", "debug_ramdisk", "dev", "dsp", "dtbo",
                                "efs", "etc", "firmware", "init", "linkerconfig",
                                "metadata", "mi_ext", "mnt", "odm", "odm_dlkm", "oem",
                                "opcust", "opt", "persist", "postinstall", "proc",
                                "product", "public", "radio", "res", "sbin", "sdcard",
                                "second_stage_resources", "storage", "sys", "system",
                                "system_dlkm", "system_ext", "tmp", "vendor",
                                "vendor_dlkm", "verity_key", "default.prop"
                            )
                        )

                        discoveredNames.forEach { name ->
                            if (!directMap.containsKey(name)) {
                                val candidate = File("/", name)
                                if (candidate.exists()) {
                                    directMap[name] = candidate
                                }
                            }
                        }

                        directMap.values.toList()
                    } else {
                        currentDir.listFiles()?.toList() ?: emptyList()
                    }
                } catch (_: Exception) {
                    emptyList()
                }
            }
            rootLoading = false
        }
    }

    /* ---------- Récents : parcours récursif en arrière-plan ---------- */
    var recentFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var recentLoading by remember { mutableStateOf(false) }
    LaunchedEffect(selectedTab, refreshTrigger) {
        if (selectedTab == "Récents") {
            recentLoading = true
            recentFiles = withContext(Dispatchers.IO) {
                rootDir.walkTopDown()
                    .maxDepth(6)
                    .filter { it.isFile && !it.name.startsWith(".") }
                    .sortedByDescending { it.lastModified() }
                    .take(30)
                    .toList()
            }
            recentLoading = false
        }
    }

    // Sélecteur pour importer un fichier (conserve le VRAI nom du fichier)
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            if (!checkWritableOrToast(currentDir)) return@let
            scope.launch {
                try {
                    var fileName = "Import_${System.currentTimeMillis()}"
                    context.contentResolver.query(
                        it,
                        arrayOf(OpenableColumns.DISPLAY_NAME),
                        null, null, null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0 && !cursor.isNull(idx)) {
                                cursor.getString(idx)?.let { name -> fileName = name }
                            }
                        }
                    }
                    val destFile = uniqueDest(currentDir, fileName)
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(it)?.use { input ->
                            destFile.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                    refreshTrigger++
                    Toast.makeText(context, "Importé : ${destFile.name}", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(context, "Erreur d'importation", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    BackHandler(enabled = selectedTab == "Fichiers" && currentDir != rootDir) {
        if (currentDir.absolutePath == "/") {
            currentDir = rootDir
            selectedCategory = "Tous"
        } else {
            currentDir = currentDir.parentFile ?: rootDir
        }
    }

    val categories = listOf(
        CategoryItem("Tous", Icons.Filled.Apps, Color(0xFF6366F1)),
        CategoryItem("Images", Icons.Filled.Image, Color(0xFFEC4899)),
        CategoryItem("Vidéos", Icons.Filled.VideoLibrary, Color(0xFFF59E0B)),
        CategoryItem("Audio", Icons.Filled.Audiotrack, Color(0xFF10B981)),
        CategoryItem("Documents", Icons.Filled.Description, Color(0xFF3B82F6)),
        CategoryItem("PDF", Icons.Filled.PictureAsPdf, Color(0xFFEF4444)),
        CategoryItem("APK", Icons.Filled.Android, Color(0xFF84CC16)),
        CategoryItem("Archives", Icons.Filled.FolderZip, Color(0xFFF97316)),
        CategoryItem("Téléchargements", Icons.Filled.Download, Color(0xFF8B5CF6)),
        CategoryItem("Racine", Icons.Filled.Storage, Color(0xFF64748B))
    )

    /* ---------- Chargement et filtrage des fichiers ---------- */
    val displayedFiles = remember(currentDir, searchQuery, selectedCategory, selectedTab, sortByName, refreshTrigger, favorites.size, categoryFiles, rootFiles, isSystemRootActive) {
        val baseList: List<File> = when (selectedTab) {
            "Favoris" -> favorites.map { File(it) }.filter { it.exists() }
            "Corbeille" -> {
                trashDir(rootDir).listFiles()
                    ?.filter { !it.name.endsWith(".meta") }
                    ?.sortedByDescending { it.lastModified() }
                    ?: emptyList()
            }
            "Récents" -> recentFiles
            else -> {
                if (isMediaCategory) {
                    categoryFiles
                } else if (isSystemRootActive) {
                    rootFiles
                } else {
                    when (selectedCategory) {
                        "Téléchargements" ->
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                                .listFiles()?.toList() ?: emptyList()
                        else -> currentDir.listFiles()?.toList() ?: emptyList()
                    }
                }
            }
        }

        baseList.filter { file ->
            val notHidden = selectedTab == "Corbeille" || showHidden || !file.name.startsWith(".")
            val matchesSearch = searchQuery.isBlank() || file.name.contains(searchQuery, ignoreCase = true)
            val ext = file.extension.lowercase()
            val matchesCat = when (selectedCategory) {
                "Images" -> !file.isDirectory && ext in listOf("jpg", "jpeg", "png", "gif", "webp")
                "Vidéos" -> !file.isDirectory && ext in listOf("mp4", "mkv", "avi", "mov")
                "Audio" -> !file.isDirectory && ext in listOf("mp3", "wav", "ogg", "m4a", "flac")
                "Documents" -> !file.isDirectory && ext in listOf("doc", "docx", "txt", "xls", "xlsx", "ppt", "pptx", "csv")
                "PDF" -> !file.isDirectory && ext == "pdf"
                "APK" -> !file.isDirectory && ext == "apk"
                "Archives" -> !file.isDirectory && ext in listOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso", "img", "cab", "deb", "rpm", "jar")
                else -> true
            }
            notHidden && matchesSearch && matchesCat
        }.sortedWith(
            if (sortByName) compareBy({ !it.isDirectory }, { it.name.lowercase() })
            else compareBy({ !it.isDirectory }, { -it.lastModified() })
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Gestionnaire de fichiers") },
                actions = {
                    IconButton(onClick = { showHidden = !showHidden; refreshTrigger++ }) {
                        Icon(
                            imageVector = if (showHidden) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                            contentDescription = "Fichiers cachés"
                        )
                    }
                    IconButton(onClick = onToggleTheme) {
                        Icon(
                            imageVector = if (isDark) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                            contentDescription = "Changer de thème"
                        )
                    }
                    IconButton(onClick = { isGridView = !isGridView }) {
                        Icon(
                            imageVector = if (isGridView) Icons.Filled.ViewList else Icons.Filled.GridView,
                            contentDescription = "Changer l'affichage"
                        )
                    }
                    IconButton(onClick = { sortByName = !sortByName; refreshTrigger++ }) {
                        Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Trier")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                val navItems = listOf(
                    "Fichiers" to Icons.Filled.Folder,
                    "Récents" to Icons.Filled.History,
                    "Favoris" to Icons.Filled.Star,
                    "Stockage" to Icons.Filled.PieChart,
                    "FTP" to Icons.Filled.WifiTethering,
                    "Corbeille" to Icons.Filled.Delete
                )
                navItems.forEach { (label, icon) ->
                    NavigationBarItem(
                        selected = selectedTab == label,
                        onClick = { selectedTab = label },
                        icon = {
                            Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp))
                        },
                        label = {
                            Text(label, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    )
                }
            }
        },
        floatingActionButton = {
            if (selectedTab == "Fichiers" && !isSystemRootActive) {
                FloatingActionButton(onClick = { showCreateSheet = true }) {
                    Icon(Icons.Filled.Add, contentDescription = "Créer")
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                singleLine = true,
                label = { Text("Rechercher") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) }
            )

            if (selectedTab == "Fichiers") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    categories.forEach { category ->
                        FilterChip(
                            selected = (category.name == "Racine" && isSystemRootActive) ||
                                (!isSystemRootActive && selectedCategory == category.name),
                            onClick = {
                                if (category.name == "Racine") {
                                    currentDir = androidSystemRoot
                                    selectedCategory = "Racine"
                                    refreshTrigger++
                                } else {
                                    if (isSystemRootActive) {
                                        currentDir = rootDir
                                    }
                                    selectedCategory = category.name
                                }
                            },
                            label = { Text(category.name) },
                            leadingIcon = {
                                Icon(
                                    category.icon,
                                    contentDescription = null,
                                    tint = category.color
                                )
                            }
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val pathText = if (isSystemRootActive) {
                        "${currentDir.absolutePath} (Lecture seule)"
                    } else {
                        currentDir.absolutePath
                    }
                    Text(
                        text = pathText,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (isSystemRootActive && currentDir.absolutePath != "/") {
                        TextButton(
                            onClick = {
                                currentDir = androidSystemRoot
                                refreshTrigger++
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text("Retour /", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            /* ---------- Bouton "Vider la corbeille" ---------- */
            if (selectedTab == "Corbeille" && trashActionTarget == null &&
                trashDir(rootDir).listFiles()?.any { !it.name.endsWith(".meta") } == true
            ) {
                TextButton(
                    onClick = {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                var all = true
                                trashDir(rootDir).listFiles()?.forEach {
                                    if (!it.deleteRecursively()) all = false
                                }
                                all
                            }
                            Toast.makeText(
                                context,
                                if (ok) "Corbeille vidée" else "Certains éléments n'ont pas pu être supprimés",
                                Toast.LENGTH_SHORT
                            ).show()
                            refreshTrigger++
                        }
                    },
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    Text("Vider la corbeille", color = MaterialTheme.colorScheme.error)
                }
            }

            when (selectedTab) {
                "Stockage" -> StorageStatsView(rootDir)
                "FTP" -> FtpServerView()
                else -> {
                    if ((recentLoading && selectedTab == "Récents") ||
                        (categoryLoading && isMediaCategory && categoryFiles.isEmpty()) ||
                        (rootLoading && isSystemRootActive)
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    } else if (displayedFiles.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (isSystemRootActive) {
                                    "Dossier vide ou restreint par Android (lecture seule sans root)"
                                } else {
                                    "Aucun fichier à afficher"
                                },
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(24.dp)
                            )
                        }
                    } else if (isGridView) {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 140.dp),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(8.dp)
                        ) {
                            items(displayedFiles, key = { it.absolutePath }) { file ->
                                FileGridItem(
                                    file = file,
                                    showTarget = isSystemRootActive,
                                    onClick = { handleFileClick(file) }
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 80.dp)
                        ) {
                            items(displayedFiles, key = { it.absolutePath }) { file ->
                                FileListItem(
                                    file = file,
                                    showTarget = isSystemRootActive,
                                    onClick = { handleFileClick(file) },
                                    onMoreClick = {
                                        if (selectedTab == "Corbeille") trashActionTarget = file
                                        else selectedFileForAction = file
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /* ---------- Aperçu lecture seule d'un fichier /proc ---------- */
    if (kernelPreviewTitle != null && kernelPreviewContent != null) {
        val vScroll = rememberScrollState()
        val hScroll = rememberScrollState()
        AlertDialog(
            onDismissRequest = {
                kernelPreviewTitle = null
                kernelPreviewContent = null
            },
            title = {
                Text(
                    text = kernelPreviewTitle ?: "Fichier système",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 420.dp)
                        .verticalScroll(vScroll)
                        .horizontalScroll(hScroll)
                ) {
                    Text(
                        text = kernelPreviewContent ?: "",
                        softWrap = false,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    kernelPreviewTitle = null
                    kernelPreviewContent = null
                }) {
                    Text("Fermer")
                }
            }
        )
    }

    /* ---------- Feuille de création ---------- */
    if (showCreateSheet) {
        ModalBottomSheet(onDismissRequest = { showCreateSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Créer ou importer", style = MaterialTheme.typography.titleLarge)

                TextButton(onClick = {
                    showCreateSheet = false
                    if (checkWritableOrToast(currentDir)) {
                        createDialogType = "Dossier"
                        inputName = ""
                    }
                }) {
                    Icon(Icons.Filled.CreateNewFolder, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Nouveau dossier")
                }

                TextButton(onClick = {
                    showCreateSheet = false
                    if (checkWritableOrToast(currentDir)) {
                        createDialogType = "Fichier"
                        inputName = ""
                    }
                }) {
                    Icon(Icons.AutoMirrored.Filled.InsertDriveFile, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Nouveau fichier")
                }

                TextButton(onClick = {
                    showCreateSheet = false
                    if (checkWritableOrToast(currentDir)) {
                        createDialogType = "Note"
                        inputName = ""
                        inputNoteContent = ""
                    }
                }) {
                    Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Nouvelle note")
                }

                TextButton(onClick = {
                    showCreateSheet = false
                    if (checkWritableOrToast(currentDir)) {
                        importLauncher.launch("*/*")
                    }
                }) {
                    Icon(Icons.Filled.FileUpload, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Importer un fichier")
                }

                Spacer(Modifier.height(24.dp))
            }
        }
    }

    /* ---------- Dialogues de création ---------- */
    createDialogType?.let { type ->
        AlertDialog(
            onDismissRequest = { createDialogType = null },
            title = { Text("Créer : $type") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = inputName,
                        onValueChange = { inputName = it },
                        label = { Text("Nom") },
                        singleLine = true
                    )
                    if (type == "Note") {
                        OutlinedTextField(
                            value = inputNoteContent,
                            onValueChange = { inputNoteContent = it },
                            label = { Text("Contenu de la note") },
                            minLines = 3
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (!checkWritableOrToast(currentDir)) {
                        createDialogType = null
                        return@TextButton
                    }
                    val name = inputName.trim()
                    if (name.isNotEmpty()) {
                        val newFile = uniqueDest(currentDir, name)
                        val success = when (type) {
                            "Dossier" -> newFile.mkdir()
                            "Fichier" -> newFile.createNewFile()
                            "Note" -> {
                                val noteFile = if (name.endsWith(".txt", ignoreCase = true)) {
                                    newFile
                                } else {
                                    uniqueDest(currentDir, "$name.txt")
                                }
                                noteFile.writeText(inputNoteContent)
                                true
                            }
                            else -> false
                        }
                        if (success) {
                            Toast.makeText(context, "Créé", Toast.LENGTH_SHORT).show()
                            refreshTrigger++
                        } else {
                            Toast.makeText(context, "Impossible de créer cet élément", Toast.LENGTH_SHORT).show()
                        }
                    }
                    createDialogType = null
                }) {
                    Text("Créer")
                }
            },
            dismissButton = {
                TextButton(onClick = { createDialogType = null }) {
                    Text("Annuler")
                }
            }
        )
    }

    /* ---------- Renommage ---------- */
    renameTarget?.let { file ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Renommer") },
            text = {
                OutlinedTextField(
                    value = inputName,
                    onValueChange = { inputName = it },
                    label = { Text("Nouveau nom") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val parent = file.parentFile ?: currentDir
                    if (!checkWritableOrToast(parent)) {
                        renameTarget = null
                        return@TextButton
                    }
                    val newName = inputName.trim()
                    if (newName.isNotEmpty() && newName != file.name) {
                        val destination = uniqueDest(parent, newName)
                        if (file.renameTo(destination)) {
                            val idx = favorites.indexOf(file.absolutePath)
                            if (idx >= 0) favorites[idx] = destination.absolutePath
                            refreshTrigger++
                        } else {
                            Toast.makeText(context, "Impossible de renommer", Toast.LENGTH_SHORT).show()
                        }
                    }
                    renameTarget = null
                }) {
                    Text("Renommer")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("Annuler")
                }
            }
        )
    }

    /* ---------- Menu d'actions fichier / dossier ---------- */
    selectedFileForAction?.let { file ->
        val fileWritable = canWriteDirectory(file.parentFile ?: currentDir, rootDir)
        val currentWritable = canWriteDirectory(currentDir, rootDir)
        AlertDialog(
            onDismissRequest = { selectedFileForAction = null },
            title = { Text(file.name) },
            text = {
                Column {
                    TextButton(onClick = {
                        if (favorites.contains(file.absolutePath)) {
                            favorites.remove(file.absolutePath)
                        } else {
                            favorites.add(file.absolutePath)
                        }
                        selectedFileForAction = null
                        refreshTrigger++
                    }) {
                        Text(if (favorites.contains(file.absolutePath)) "Retirer des favoris" else "Ajouter aux favoris")
                    }

                    if (fileWritable) {
                        TextButton(onClick = {
                            inputName = file.name
                            renameTarget = file
                            selectedFileForAction = null
                        }) {
                            Text("Renommer")
                        }

                        TextButton(onClick = {
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) { moveToTrash(rootDir, file) }
                                Toast.makeText(
                                    context,
                                    if (ok) "Déplacé vers la corbeille" else "Impossible de déplacer l'élément",
                                    Toast.LENGTH_SHORT
                                ).show()
                                selectedFileForAction = null
                                refreshTrigger++
                            }
                        }) {
                            Text("Déplacer vers la corbeille")
                        }
                    }

                    TextButton(onClick = {
                        clipboardFile = file to false
                        selectedFileForAction = null
                        Toast.makeText(context, "Copie sélectionnée", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("Copier")
                    }

                    if (fileWritable) {
                        TextButton(onClick = {
                            clipboardFile = file to true
                            selectedFileForAction = null
                            Toast.makeText(context, "Déplacement sélectionné", Toast.LENGTH_SHORT).show()
                        }) {
                            Text("Couper")
                        }
                    }

                    if (clipboardFile != null && currentWritable) {
                        TextButton(onClick = {
                            scope.launch {
                                val (source, isCut) = clipboardFile!!
                                val destination = uniqueDest(currentDir, source.name)
                                val success = withContext(Dispatchers.IO) {
                                    if (isCut) {
                                        if (source.renameTo(destination)) true
                                        else {
                                            val copied = if (source.isDirectory) {
                                                source.copyRecursively(destination, overwrite = true)
                                            } else {
                                                source.copyTo(destination, overwrite = true).exists()
                                            }
                                            if (copied) {
                                                if (source.isDirectory) source.deleteRecursively() else source.delete()
                                            }
                                            copied
                                        }
                                    } else {
                                        if (source.isDirectory) source.copyRecursively(destination, overwrite = true)
                                        else source.copyTo(destination, overwrite = true).exists()
                                    }
                                }
                                Toast.makeText(
                                    context,
                                    if (success) "Terminé" else "Échec de l'opération",
                                    Toast.LENGTH_SHORT
                                ).show()
                                if (isCut && success) clipboardFile = null
                                selectedFileForAction = null
                                refreshTrigger++
                            }
                        }) {
                            Text("Coller ici")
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

    /* ---------- Menu corbeille : restaurer / supprimer définitivement ---------- */
    trashActionTarget?.let { entry ->
        AlertDialog(
            onDismissRequest = { trashActionTarget = null },
            title = { Text(entry.name) },
            text = {
                Column {
                    TextButton(onClick = {
                        scope.launch {
                            val restoredIn = withContext(Dispatchers.IO) { restoreFromTrash(rootDir, entry) }
                            Toast.makeText(
                                context,
                                if (restoredIn.isNotEmpty()) "Restauré dans $restoredIn" else "Restauration impossible",
                                Toast.LENGTH_SHORT
                            ).show()
                            trashActionTarget = null
                            refreshTrigger++
                        }
                    }) {
                        Text("Restaurer")
                    }

                    TextButton(onClick = {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                val deleted = entry.deleteRecursively()
                                File(trashDir(rootDir), entry.name + ".meta").delete()
                                deleted
                            }
                            Toast.makeText(
                                context,
                                if (ok) "Supprimé définitivement" else "Suppression impossible",
                                Toast.LENGTH_SHORT
                            ).show()
                            trashActionTarget = null
                            refreshTrigger++
                        }
                    }) {
                        Text("Supprimer définitivement", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { trashActionTarget = null }) {
                    Text("Fermer")
                }
            }
        )
    }

    /* ---------- Visionneuses, archives et éditeur ---------- */
    archiveTarget?.let { f ->
        ArchiveViewerScreen(f) { archiveTarget = null; refreshTrigger++ }
    }
    imageTarget?.let { f ->
        ImageViewerScreen(f) { imageTarget = null }
    }
    mediaTarget?.let { f ->
        MediaPlayerScreen(f) { mediaTarget = null }
    }
    editorTarget?.let { f ->
        TextEditor(f) { editorTarget = null; refreshTrigger++ }
    }
}

@Composable
fun FileListItem(file: File, showTarget: Boolean = false, onClick: () -> Unit, onMoreClick: () -> Unit) {
    val aliasTarget = if (showTarget) resolveAliasTarget(file) else null
    val subtitle = when {
        aliasTarget != null -> "Lien -> $aliasTarget"
        file.isDirectory -> "Dossier"
        else -> formatSize(file.length())
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (file.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
            contentDescription = null,
            tint = if (file.isDirectory) Color(0xFF6366F1) else MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(32.dp)
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
        ) {
            Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(onClick = onMoreClick) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Options")
        }
    }
}

@Composable
fun FileGridItem(file: File, showTarget: Boolean = false, onClick: () -> Unit) {
    val aliasTarget = if (showTarget) resolveAliasTarget(file) else null
    Card(
        modifier = Modifier
            .padding(6.dp)
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = if (file.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                contentDescription = null,
                tint = if (file.isDirectory) Color(0xFF6366F1) else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(42.dp)
            )
            Spacer(Modifier.height(8.dp))
            Text(
                file.name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            if (aliasTarget != null) {
                Text(
                    "-> $aliasTarget",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (file.isFile) {
                Text(formatSize(file.length()), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
fun StorageStatsView(rootDir: File) {
    val stat = remember(rootDir) { StatFs(rootDir.absolutePath) }
    val total = stat.totalBytes
    val available = stat.availableBytes
    val used = (total - available).coerceAtLeast(0L)
    val progress = if (total > 0L) used.toFloat() / total.toFloat() else 0f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Stockage interne", style = MaterialTheme.typography.titleLarge)
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth()
        )
        Text("Utilisé : ${formatSize(used)}")
        Text("Disponible : ${formatSize(available)}")
        Text("Total : ${formatSize(total)}")
    }
}

@Composable
fun FtpServerView() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Serveur FTP", style = MaterialTheme.typography.titleLarge)
        Text("L'écran FTP n'est pas encore connecté à un serveur.")
        Text(
            "Pour l'activer : ajoute la dépendance org.apache.ftpserver:ftpserver-core, " +
            "démarre un FtpServer dans un Service foreground, et expose start/stop ici.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun PermissionScreen(onRequestLegacy: () -> Unit, hasLegacyFlow: Boolean) {
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "L'accès au stockage est nécessaire pour afficher les fichiers.",
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = {
            if (hasLegacyFlow) {
                onRequestLegacy()
            } else {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
                permissionLauncher.launch(intent)
            }
        }) {
            Text("Accorder l'accès")
        }
    }
}

fun formatSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var size = bytes.toDouble()
    var unitIndex = -1
    do {
        size /= 1024.0
        unitIndex++
    } while (size >= 1024.0 && unitIndex < units.lastIndex)
    return String.format(Locale.getDefault(), "%.1f %s", size, units[unitIndex])
}
