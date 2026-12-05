package com.monapp.gestionnaire

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.text.SimpleDateFormat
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileManagerApp(isDark: Boolean, onToggleTheme: () -> Unit) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true
        )
    }

    if (!hasPermission) {
        PermissionScreen {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                hasPermission = Environment.isExternalStorageManager()
            }
        }
        return
    }

    val rootDir = Environment.getExternalStorageDirectory()
    var currentDir by remember { mutableStateOf(rootDir) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("Tous") }
    var selectedTab by remember { mutableStateOf("Fichiers") }
    var isGridView by remember { mutableStateOf(false) }
    var sortByName by remember { mutableStateOf(true) }
    var refreshTrigger by remember { mutableIntStateOf(0) }

    // États des menus et dialogues
    var showCreateSheet by remember { mutableStateOf(false) }
    var createDialogType by remember { mutableStateOf<String?>(null) } // "Dossier", "Fichier", "Note"
    var inputName by remember { mutableStateOf("") }
    var inputNoteContent by remember { mutableStateOf("") }

    var selectedFileForAction by remember { mutableStateOf<File?>(null) }
    var renameTarget by remember { mutableStateOf<File?>(null) }
    var clipboardFile by remember { mutableStateOf<Pair<File, Boolean>?>(null) } // Pair(File, isCut)
    val favorites = remember { mutableStateListOf<String>() }

    // Sélecteur pour importer un fichier
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            try {
                val fileName = "Import_${System.currentTimeMillis()}"
                val destFile = File(currentDir, fileName)
                context.contentResolver.openInputStream(it)?.use { input ->
                    destFile.outputStream().use { output -> input.copyTo(output) }
                }
                refreshTrigger++
                Toast.makeText(context, "Fichier importé", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, "Erreur d'importation", Toast.LENGTH_SHORT).show()
            }
        }
    }

    BackHandler(enabled = currentDir != rootDir && selectedTab == "Fichiers") {
        currentDir.parentFile?.let { currentDir = it }
    }

    val categories = listOf(
        CategoryItem("Tous", Icons.Filled.Apps, Color(0xFF6366F1)),
        CategoryItem("Images", Icons.Filled.Image, Color(0xFFEC4899)),
        CategoryItem("Vidéos", Icons.Filled.VideoLibrary, Color(0xFFF59E0B)),
        CategoryItem("Audio", Icons.Filled.Audiotrack, Color(0xFF10B981)),
        CategoryItem("Documents", Icons.Filled.Description, Color(0xFF3B82F6)),
        CategoryItem("PDF", Icons.Filled.PictureAsPdf, Color(0xFFEF4444)),
        CategoryItem("APK", Icons.Filled.Android, Color(0xFF84CC16)),
        CategoryItem("Téléchargements", Icons.Filled.Download, Color(0xFF8B5CF6)),
        CategoryItem("Racine", Icons.Filled.Storage, Color(0xFF64748B))
    )

    // Chargement et filtrage des fichiers
    val displayedFiles = remember(currentDir, searchQuery, selectedCategory, selectedTab, sortByName, refreshTrigger) {
        val baseList: List<File> = when (selectedTab) {
            "Favoris" -> favorites.map { File(it) }.filter { it.exists() }
            "Corbeille" -> {
                val trashDir = File(rootDir, ".CorbeilleApp")
                trashDir.listFiles()?.toList() ?: emptyList()
            }
            "Récents" -> {
                rootDir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }?.take(30) ?: emptyList()
            }
            else -> {
                val targetDir = when (selectedCategory) {
                    "Téléchargements" -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    "Racine" -> File("/")
                    else -> currentDir
                }
                targetDir.listFiles()?.toList() ?: emptyList()
            }
        }

        baseList.filter { file ->
            val matchesSearch = searchQuery.isBlank() || file.name.contains(searchQuery, ignoreCase = true)
            val ext = file.extension.lowercase()
            val matchesCat = when (selectedCategory) {
                "Images" -> ext in listOf("jpg", "jpeg", "png", "gif", "webp")
                "Vidéos" -> ext in listOf("mp4", "mkv", "avi", "mov")
                "Audio" -> ext in listOf("mp3", "wav", "ogg", "m4a", "flac")
                "Documents" -> ext in listOf("doc", "docx", "txt", "xls", "xlsx", "ppt", "pptx", "csv")
                "PDF" -> ext == "pdf"
                "APK" -> ext == "apk"
                else -> true
            }
            matchesSearch && matchesCat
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
                    IconButton(onClick = onToggleTheme) {
                        Icon(
                            imageVector = if (isDark) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                            contentDescription = "Changer de thème"
                        )
                    }
                    IconButton(onClick = { isGridView = !isGridView }) {
                        Icon(
                            imageVector = if (isGridView) Icons.Filled.ViewList else Icons.Filled.GridView,
                            contentDescription = "Changer l’affichage"
                        )
                    }
                    IconButton(onClick = { sortByName = !sortByName }) {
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
            if (selectedTab == "Fichiers") {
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
                            selected = selectedCategory == category.name,
                            onClick = { selectedCategory = category.name },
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

                Text(
                    text = currentDir.absolutePath,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            when (selectedTab) {
                "Stockage" -> StorageStatsView(rootDir)
                "FTP" -> FtpServerView()
                else -> {
                    if (displayedFiles.isEmpty()) {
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
                                    onClick = {
                                        if (file.isDirectory && selectedTab == "Fichiers") {
                                            currentDir = file
                                        } else {
                                            selectedFileForAction = file
                                        }
                                    }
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
                                    onClick = {
                                        if (file.isDirectory && selectedTab == "Fichiers") {
                                            currentDir = file
                                        } else {
                                            selectedFileForAction = file
                                        }
                                    },
                                    onMoreClick = { selectedFileForAction = file }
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
                    createDialogType = "Dossier"
                    inputName = ""
                }) {
                    Icon(Icons.Filled.CreateNewFolder, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Nouveau dossier")
                }

                TextButton(onClick = {
                    showCreateSheet = false
                    createDialogType = "Fichier"
                    inputName = ""
                }) {
                    Icon(Icons.AutoMirrored.Filled.InsertDriveFile, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Nouveau fichier")
                }

                TextButton(onClick = {
                    showCreateSheet = false
                    createDialogType = "Note"
                    inputName = ""
                    inputNoteContent = ""
                }) {
                    Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Nouvelle note")
                }

                TextButton(onClick = {
                    showCreateSheet = false
                    importLauncher.launch("*/*")
                }) {
                    Icon(Icons.Filled.FileUpload, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Importer un fichier")
                }

                Spacer(Modifier.height(24.dp))
            }
        }
    }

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
                    val name = inputName.trim()
                    if (name.isNotEmpty()) {
                        val newFile = File(currentDir, name)
                        val success = when (type) {
                            "Dossier" -> newFile.mkdir()
                            "Fichier" -> newFile.createNewFile()
                            "Note" -> {
                                val noteFile = if (name.endsWith(".txt", ignoreCase = true)) {
                                    newFile
                                } else {
                                    File(currentDir, "$name.txt")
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
                    val newName = inputName.trim()
                    if (newName.isNotEmpty()) {
                        val destination = File(file.parentFile, newName)
                        if (file.renameTo(destination)) {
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

    selectedFileForAction?.let { file ->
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

                    TextButton(onClick = {
                        inputName = file.name
                        renameTarget = file
                        selectedFileForAction = null
                    }) {
                        Text("Renommer")
                    }

                    TextButton(onClick = {
                        val trashDir = File(rootDir, ".CorbeilleApp")
                        trashDir.mkdirs()
                        val destination = File(trashDir, "${System.currentTimeMillis()}_${file.name}")
                        if (file.renameTo(destination)) {
                            Toast.makeText(context, "Déplacé vers la corbeille", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "Impossible de déplacer le fichier", Toast.LENGTH_SHORT).show()
                        }
                        selectedFileForAction = null
                        refreshTrigger++
                    }) {
                        Text("Déplacer vers la corbeille")
                    }

                    TextButton(onClick = {
                        clipboardFile = file to false
                        selectedFileForAction = null
                        Toast.makeText(context, "Copie sélectionnée", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("Copier")
                    }

                    TextButton(onClick = {
                        clipboardFile = file to true
                        selectedFileForAction = null
                        Toast.makeText(context, "Déplacement sélectionné", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("Couper")
                    }

                    if (clipboardFile != null) {
                        TextButton(onClick = {
                            val (source, isCut) = clipboardFile!!
                            val destination = File(currentDir, source.name)
                            val success = if (isCut) {
                                source.renameTo(destination)
                            } else {
                                source.copyRecursively(destination, overwrite = false)
                            }
                            Toast.makeText(
                                context,
                                if (success) "Terminé" else "Échec de l’opération",
                                Toast.LENGTH_SHORT
                            ).show()
                            clipboardFile = null
                            selectedFileForAction = null
                            refreshTrigger++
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
}

@Composable
fun FileListItem(file: File, onClick: () -> Unit, onMoreClick: () -> Unit) {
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
                if (file.isDirectory) "Dossier" else formatSize(file.length()),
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
fun FileGridItem(file: File, onClick: () -> Unit) {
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
            if (file.isFile) {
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
        Text("FTP", style = MaterialTheme.typography.titleLarge)
        Text("L’écran FTP n’est pas encore connecté à un serveur.")
    }
}

@Composable
fun PermissionScreen(onPermissionGranted: () -> Unit) {
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        onPermissionGranted()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "L’accès au stockage est nécessaire pour afficher les fichiers.",
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
                permissionLauncher.launch(intent)
            }
        }) {
            Text("Accorder l’accès")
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
