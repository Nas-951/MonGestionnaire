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
import java.io.File
import java.util.*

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

/** Vrai si on a le droit d'écrire/modifier/supprimer dans ce dossier. */
private fun canWriteDirectory(dir: File, sharedRoot: File): Boolean {
    return !isSystemReadOnlyPath(dir, sharedRoot) && dir.canWrite()
}

/* ---------- Helpers corbeille ---------- */

private fun trashDir(rootDir: File): File = File(rootDir, ".CorbeilleApp")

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

    var showCreateSheet by remember { mutableStateOf(false) }
    var createDialogType by remember { mutableStateOf<String?>(null) }
    var inputName by remember { mutableStateOf("") }
    var inputNoteContent by remember { mutableStateOf("") }
    var selectedFileForAction by remember { mutableStateOf<File?>(null) }
    var renameTarget by remember { mutableStateOf<File?>(null) }
    var trashActionTarget by remember { mutableStateOf<File?>(null) }
    var clipboardFile by remember { mutableStateOf<Pair<File, Boolean>?>(null) }

    var archiveTarget by remember { mutableStateOf<File?>(null) }
    var imageTarget by remember { mutableStateOf<File?>(null) }
    var mediaTarget by remember { mutableStateOf<File?>(null) }
    var editorTarget by remember { mutableStateOf<File?>(null) }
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
        val ext = file.extension.lowercase()
        when {
            ext in listOf("jpg", "jpeg", "png", "gif", "webp", "bmp") -> imageTarget = file
            ext in listOf("mp4", "mkv", "avi", "mov", "webm", "mp3", "wav", "ogg", "m4a", "flac") -> mediaTarget = file
            ArchiveManager.isArchive(file) -> archiveTarget = file
            ext in listOf("txt", "md", "log", "json", "xml", "html", "css", "js", "kt", "csv") -> editorTarget = file
            else -> selectedFileForAction = file
        }
    }

    val favorites = remember {
        mutableStateListOf<String>().apply {
            addAll(prefs.getStringSet("favorites", emptySet()) ?: emptySet())
        }
    }
    LaunchedEffect(favorites.joinToString("\u0000")) {
        prefs.edit().putStringSet("favorites", favorites.toSet()).apply()
    }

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

    /* ---------- Racine (/) en lecture seule, sans root ---------- */
    LaunchedEffect(currentDir, selectedCategory, selectedTab, refreshTrigger) {
        if (selectedTab == "Fichiers" && isSystemReadOnlyPath(currentDir, rootDir)) {
            rootLoading = true
            rootFiles = withContext(Dispatchers.IO) {
                try {
                    if (!currentDir.exists() || !currentDir.canRead()) {
                        emptyList()
                    } else {
                        val directList = currentDir.listFiles()?.toList()
                        if (directList != null) {
                            directList
                        } else if (currentDir.absolutePath == "/") {
                            RootHelper.smartList()
                        } else {
                            emptyList()
                        }
                    }
                } catch (_: Exception) {
                    emptyList()
                }
            }
            rootLoading = false
        }
    }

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

                val pathLabel = if (isSystemRootActive) {
                    "${currentDir.absolutePath} (Lecture seule)"
                } else {
                    currentDir.absolutePath
                }
                Text(
                    text = pathLabel,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall
                )
            }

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
                "FTP" -> FtpHubScreen()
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
                            Text("Aucun fichier à afficher")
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
                    
