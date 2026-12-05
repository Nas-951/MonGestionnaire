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
                        icon = { Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp)) },
                        label = { Text(label, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
        },
        floatingActionButton = {
            if (selectedTab == "Fichiers") {
                FloatingActionButton(
                    onClick = { showCreateSheet = true },
                    (ActionTile, FileListItem, FileGridItem, StorageStatsView, FtpServerView, PermissionScreen, getFileStyle, et formatSize).
