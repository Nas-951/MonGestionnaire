package com.monapp.gestionnaire // Ligne 1

import android.content.Context // Ligne 3
import android.content.Intent // Ligne 4
import android.content.pm.PackageManager // Ligne 5
import android.net.Uri // Ligne 6
import android.os.Build // Ligne 7
import android.os.Bundle // Ligne 8
import android.os.Environment // Ligne 9
import android.os.StatFs // Ligne 10
import android.provider.OpenableColumns // Ligne 11
import android.provider.Settings // Ligne 12
import android.widget.Toast // Ligne 13
import androidx.activity.ComponentActivity // Ligne 14
import androidx.activity.compose.BackHandler // Ligne 15
import androidx.activity.compose.rememberLauncherForActivityResult // Ligne 16
import androidx.activity.compose.setContent // Ligne 17
import androidx.activity.result.contract.ActivityResultContracts // Ligne 18
import androidx.compose.foundation.clickable // Ligne 19
import androidx.compose.foundation.horizontalScroll // Ligne 20
import androidx.compose.foundation.layout.* // Ligne 21
import androidx.compose.foundation.lazy.LazyColumn // Ligne 22
import androidx.compose.foundation.lazy.grid.GridCells // Ligne 23
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid // Ligne 24
import androidx.compose.foundation.lazy.grid.items // Ligne 25
import androidx.compose.foundation.lazy.items // Ligne 26
import androidx.compose.foundation.rememberScrollState // Ligne 27
import androidx.compose.material.icons.Icons // Ligne 28
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile // Ligne 29
import androidx.compose.material.icons.automirrored.filled.NoteAdd // Ligne 30
import androidx.compose.material.icons.automirrored.filled.Sort // Ligne 31
import androidx.compose.material.icons.filled.* // Ligne 32
import androidx.compose.material3.* // Ligne 33
import androidx.compose.runtime.* // Ligne 34
import androidx.compose.ui.Alignment // Ligne 35
import androidx.compose.ui.Modifier // Ligne 36
import androidx.compose.ui.graphics.Color // Ligne 37
import androidx.compose.ui.graphics.vector.ImageVector // Ligne 38
import androidx.compose.ui.platform.LocalContext // Ligne 39
import androidx.compose.ui.platform.LocalLifecycleOwner // Ligne 40
import androidx.compose.ui.text.style.TextAlign // Ligne 41
import androidx.compose.ui.text.style.TextOverflow // Ligne 42
import androidx.compose.ui.unit.dp // Ligne 43
import androidx.compose.ui.unit.sp // Ligne 44
import androidx.lifecycle.Lifecycle // Ligne 45
import androidx.lifecycle.LifecycleEventObserver // Ligne 46
import kotlinx.coroutines.Dispatchers // Ligne 47
import kotlinx.coroutines.launch // Ligne 48
import kotlinx.coroutines.withContext // Ligne 49
import org.json.JSONObject // Ligne 50
import java.io.File // Ligne 51
import java.util.* // Ligne 52

class MainActivity : ComponentActivity() { // Ligne 54
    override fun onCreate(savedInstanceState: Bundle?) { // Ligne 55
        super.onCreate(savedInstanceState) // Ligne 56
        setContent { // Ligne 57
            var isDark by remember { mutableStateOf(false) } // Ligne 58
            val colorScheme = if (isDark) { // Ligne 59
                darkColorScheme( // Ligne 60
                    primary = Color(0xFF6366F1), // Ligne 61
                    secondary = Color(0xFF8B5CF6), // Ligne 62
                    background = Color(0xFF0F172A), // Ligne 63
                    surface = Color(0xFF1E293B), // Ligne 64
                    onBackground = Color(0xFFF1F5F9), // Ligne 65
                    onSurface = Color(0xFFF1F5F9) // Ligne 66
                ) // Ligne 67
            } else { // Ligne 68
                lightColorScheme( // Ligne 69
                    primary = Color(0xFF6366F1), // Ligne 70
                    secondary = Color(0xFF8B5CF6), // Ligne 71
                    background = Color(0xFFF1F5F9), // Ligne 72
                    surface = Color(0xFFFFFFFF), // Ligne 73
                    onBackground = Color(0xFF0F172A), // Ligne 74
                    onSurface = Color(0xFF0F172A) // Ligne 75
                ) // Ligne 76
            } // Ligne 77
            MaterialTheme(colorScheme = colorScheme) { // Ligne 78
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { // Ligne 79
                    FileManagerApp(isDark = isDark, onToggleTheme = { isDark = !isDark }) // Ligne 80
                } // Ligne 81
            } // Ligne 82
        } // Ligne 83
    } // Ligne 84
} // Ligne 85

data class CategoryItem(val name: String, val icon: ImageVector, val color: Color) // Ligne 87

/* ---------- Helpers permission ---------- */ // Ligne 89

private fun hasStoragePermission(context: Context): Boolean { // Ligne 91
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) { // Ligne 92
        Environment.isExternalStorageManager() // Ligne 93
    } else { // Ligne 94
        context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == // Ligne 95
            PackageManager.PERMISSION_GRANTED && // Ligne 96
        context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == // Ligne 97
            PackageManager.PERMISSION_GRANTED // Ligne 98
    } // Ligne 99
} // Ligne 100

/* ---------- Helpers racine système (/) en lecture seule ---------- */ // Ligne 102

private val androidSystemRoot = File("/") // Ligne 104

/** Vrai si le répertoire est hors du stockage interne partagé (/storage/emulated/0). */ // Ligne 106
private fun isSystemReadOnlyPath(dir: File, sharedRoot: File): Boolean { // Ligne 107
    val canonicalDir = try { dir.canonicalPath } catch (_: Exception) { dir.absolutePath } // Ligne 108
    val canonicalShared = try { sharedRoot.canonicalPath } catch (_: Exception) { sharedRoot.absolutePath } // Ligne 109
    val isInsideShared = canonicalDir == canonicalShared || canonicalDir.startsWith("$canonicalShared/") // Ligne 110
    return !isInsideShared // Ligne 111
} // Ligne 112

/** Vrai si on a le droit d'écrire/modifier/supprimer dans ce dossier. */ // Ligne 114
private fun canWriteDirectory(dir: File, sharedRoot: File): Boolean { // Ligne 115
    return !isSystemReadOnlyPath(dir, sharedRoot) && dir.canWrite() // Ligne 116
} // Ligne 117

/* ---------- Helpers corbeille ---------- */ // Ligne 119

private fun trashDir(rootDir: File): File = File(rootDir, ".CorbeilleApp") // Ligne 121

private fun uniqueDest(dir: File, name: String): File { // Ligne 123
    var candidate = File(dir, name) // Ligne 124
    if (!candidate.exists()) return candidate // Ligne 125
    val dot = name.lastIndexOf('.') // Ligne 126
    val base = if (dot > 0) name.substring(0, dot) else name // Ligne 127
    val ext = if (dot > 0) name.substring(dot) else "" // Ligne 128
    var i = 1 // Ligne 129
    while (candidate.exists()) { // Ligne 130
        candidate = File(dir, "$base ($i)$ext") // Ligne 131
        i++ // Ligne 132
    } // Ligne 133
    return candidate // Ligne 134
} // Ligne 135

private fun moveToTrash(rootDir: File, file: File): Boolean { // Ligne 137
    if (isSystemReadOnlyPath(file.parentFile ?: file, rootDir)) return false // Ligne 138
    val tDir = trashDir(rootDir) // Ligne 139
    if (!tDir.exists()) tDir.mkdirs() // Ligne 140
    val dest = uniqueDest(tDir, file.name) // Ligne 141
    val ok = if (file.isDirectory) { // Ligne 142
        if (file.renameTo(dest)) true // Ligne 143
        else { // Ligne 144
            val copied = file.copyRecursively(dest, overwrite = true) // Ligne 145
            if (copied) file.deleteRecursively() // Ligne 146
            copied // Ligne 147
        } // Ligne 148
    } else { // Ligne 149
        if (file.renameTo(dest)) true // Ligne 150
        else { // Ligne 151
            val copied = file.copyTo(dest, overwrite = true).exists() // Ligne 152
            if (copied) file.delete() // Ligne 153
            copied // Ligne 154
        } // Ligne 155
    } // Ligne 156
    if (ok) { // Ligne 157
        val meta = JSONObject().put("originalPath", file.absolutePath) // Ligne 158
        File(tDir, dest.name + ".meta").writeText(meta.toString()) // Ligne 159
    } // Ligne 160
    return ok // Ligne 161
} // Ligne 162

private fun restoreFromTrash(rootDir: File, entry: File): String { // Ligne 164
    val metaFile = File(trashDir(rootDir), entry.name + ".meta") // Ligne 165
    var originalParent: File? = null // Ligne 166
    if (metaFile.exists()) { // Ligne 167
        try { // Ligne 168
            originalParent = File(JSONObject(metaFile.readText()).optString("originalPath", "")).parentFile // Ligne 169
        } catch (_: Exception) { } // Ligne 170
    } // Ligne 171
    val targetDir = if (originalParent != null && originalParent.exists() && canWriteDirectory(originalParent, rootDir)) { // Ligne 172
        originalParent // Ligne 173
    } else { // Ligne 174
        rootDir // Ligne 175
    } // Ligne 176
    val dest = uniqueDest(targetDir, entry.name) // Ligne 177
    val ok = if (entry.renameTo(dest)) true // Ligne 178
    else { // Ligne 179
        val copied = entry.copyRecursively(dest, overwrite = true) // Ligne 180
        if (copied) entry.deleteRecursively() // Ligne 181
        copied // Ligne 182
    } // Ligne 183
    if (ok) metaFile.delete() // Ligne 184
    return if (ok) dest.parentFile?.name ?: "" else "" // Ligne 185
} // Ligne 186

@OptIn(ExperimentalMaterial3Api::class) // Ligne 188
@Composable // Ligne 189
fun FileManagerApp(isDark: Boolean, onToggleTheme: () -> Unit) { // Ligne 190
    val context = LocalContext.current // Ligne 191
    val lifecycleOwner = LocalLifecycleOwner.current // Ligne 192
    val scope = rememberCoroutineScope() // Ligne 193
    val prefs = remember { context.getSharedPreferences("fm_prefs", Context.MODE_PRIVATE) } // Ligne 194

    var hasPermission by remember { mutableStateOf(hasStoragePermission(context)) } // Ligne 196

    DisposableEffect(lifecycleOwner) { // Ligne 198
        val observer = LifecycleEventObserver { _, event -> // Ligne 199
            if (event == Lifecycle.Event.ON_RESUME) hasPermission = hasStoragePermission(context) // Ligne 200
        } // Ligne 201
        lifecycleOwner.lifecycle.addObserver(observer) // Ligne 202
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) } // Ligne 203
    } // Ligne 204

    val legacyPermissionLauncher = rememberLauncherForActivityResult( // Ligne 206
        ActivityResultContracts.RequestMultiplePermissions() // Ligne 207
    ) { } // Ligne 208

    if (!hasPermission) { // Ligne 210
        PermissionScreen( // Ligne 211
            onRequestLegacy = { // Ligne 212
                legacyPermissionLauncher.launch( // Ligne 213
                    arrayOf( // Ligne 214
                        android.Manifest.permission.READ_EXTERNAL_STORAGE, // Ligne 215
                        android.Manifest.permission.WRITE_EXTERNAL_STORAGE // Ligne 216
                    ) // Ligne 217
                ) // Ligne 218
            }, // Ligne 219
            hasLegacyFlow = Build.VERSION.SDK_INT < Build.VERSION_CODES.R // Ligne 220
        ) // Ligne 221
        return // Ligne 222
    } // Ligne 223

    val rootDir = Environment.getExternalStorageDirectory() // Ligne 225
    var currentDir by remember { mutableStateOf(rootDir) } // Ligne 226
    var searchQuery by remember { mutableStateOf("") } // Ligne 227
    var selectedCategory by remember { mutableStateOf("Tous") } // Ligne 228
    var selectedTab by remember { mutableStateOf("Fichiers") } // Ligne 229
    var isGridView by remember { mutableStateOf(false) } // Ligne 230
    var sortByName by remember { mutableStateOf(true) } // Ligne 231
    var showHidden by remember { mutableStateOf(false) } // Ligne 232
    var refreshTrigger by remember { mutableIntStateOf(0) } // Ligne 233

    var showCreateSheet by remember { mutableStateOf(false) } // Ligne 235
    var createDialogType by remember { mutableStateOf<String?>(null) } // Ligne 236
    var inputName by remember { mutableStateOf("") } // Ligne 237
    var inputNoteContent by remember { mutableStateOf("") } // Ligne 238
    var selectedFileForAction by remember { mutableStateOf<File?>(null) } // Ligne 239
    var renameTarget by remember { mutableStateOf<File?>(null) } // Ligne 240
    var trashActionTarget by remember { mutableStateOf<File?>(null) } // Ligne 241
    var clipboardFile by remember { mutableStateOf<Pair<File, Boolean>?>(null) } // Ligne 242

    var archiveTarget by remember { mutableStateOf<File?>(null) } // Ligne 244
    var imageTarget by remember { mutableStateOf<File?>(null) } // Ligne 245
    var mediaTarget by remember { mutableStateOf<File?>(null) } // Ligne 246
    var editorTarget by remember { mutableStateOf<File?>(null) } // Ligne 247
    var rootFiles by remember { mutableStateOf<List<File>>(emptyList()) } // Ligne 248
    var rootLoading by remember { mutableStateOf(false) } // Ligne 249

    val isSystemRootActive = selectedTab == "Fichiers" && isSystemReadOnlyPath(currentDir, rootDir) // Ligne 251

    fun checkWritableOrToast(targetDir: File): Boolean { // Ligne 253
        if (!canWriteDirectory(targetDir, rootDir)) { // Ligne 254
            Toast.makeText(context, "Racine Android en lecture seule", Toast.LENGTH_SHORT).show() // Ligne 255
            return false // Ligne 256
        } // Ligne 257
        return true // Ligne 258
    } // Ligne 259

    fun handleFileClick(file: File) { // Ligne 261
        if (file.isDirectory && selectedTab == "Fichiers") { // Ligne 262
            currentDir = file // Ligne 263
            return // Ligne 264
        } // Ligne 265
        if (selectedTab == "Corbeille") { // Ligne 266
            trashActionTarget = file // Ligne 267
            return // Ligne 268
        } // Ligne 269
        if (!file.isFile) { selectedFileForAction = file; return } // Ligne 270
        val ext = file.extension.lowercase() // Ligne 271
        when { // Ligne 272
            ext in listOf("jpg", "jpeg", "png", "gif", "webp", "bmp") -> imageTarget = file // Ligne 273
            ext in listOf("mp4", "mkv", "avi", "mov", "webm", "mp3", "wav", "ogg", "m4a", "flac") -> mediaTarget = file // Ligne 274
            ArchiveManager.isArchive(file) -> archiveTarget = file // Ligne 275
            ext in listOf("txt", "md", "log", "json", "xml", "html", "css", "js", "kt", "csv") -> editorTarget = file // Ligne 276
            else -> selectedFileForAction = file // Ligne 277
        } // Ligne 278
    } // Ligne 279

    val favorites = remember { // Ligne 281
        mutableStateListOf<String>().apply { // Ligne 282
            addAll(prefs.getStringSet("favorites", emptySet()) ?: emptySet()) // Ligne 283
        } // Ligne 284
    } // Ligne 285
    LaunchedEffect(favorites.joinToString("\u0000")) { // Ligne 286
        prefs.edit().putStringSet("favorites", favorites.toSet()).apply() // Ligne 287
    } // Ligne 288

    var categoryFiles by remember { mutableStateOf<List<File>>(emptyList()) } // Ligne 290
    var categoryLoading by remember { mutableStateOf(false) } // Ligne 291
    val isMediaCategory = selectedCategory in listOf("Images", "Vidéos", "Audio", "Documents", "PDF", "APK", "Archives") // Ligne 292
    LaunchedEffect(selectedCategory, refreshTrigger) { // Ligne 293
        if (selectedCategory == "Archives") { // Ligne 294
            categoryLoading = true // Ligne 295
            categoryFiles = withContext(Dispatchers.IO) { // Ligne 296
                val archiveExt = listOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso", "img", "cab", "deb", "rpm", "jar") // Ligne 297
                try { // Ligne 298
                    rootDir.walkTopDown() // Ligne 299
                        .maxDepth(8) // Ligne 300
                        .onEnter { !it.name.startsWith(".") } // Ligne 301
                        .filter { it.isFile && it.extension.lowercase() in archiveExt } // Ligne 302
                        .take(500) // Ligne 303
                        .toList() // Ligne 304
                } catch (_: Exception) { emptyList() } // Ligne 305
            } // Ligne 306
            categoryLoading = false // Ligne 307
        } else if (isMediaCategory) { // Ligne 308
            categoryLoading = true // Ligne 309
            categoryFiles = withContext(Dispatchers.IO) { // Ligne 310
                val collection = when (selectedCategory) { // Ligne 311
                    "Images" -> android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI // Ligne 312
                    "Vidéos" -> android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI // Ligne 313
                    "Audio" -> android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI // Ligne 314
                    else -> android.provider.MediaStore.Files.getContentUri("external") // Ligne 315
                } // Ligne 316
                val allowedExt = when (selectedCategory) { // Ligne 317
                    "Images" -> listOf("jpg", "jpeg", "png", "gif", "webp") // Ligne 318
                    "Vidéos" -> listOf("mp4", "mkv", "avi", "mov") // Ligne 319
                    "Audio" -> listOf("mp3", "wav", "ogg", "m4a", "flac") // Ligne 320
                    "Documents" -> listOf("doc", "docx", "txt", "xls", "xlsx", "ppt", "pptx", "csv") // Ligne 321
                    "PDF" -> listOf("pdf") // Ligne 322
                    "APK" -> listOf("apk") // Ligne 323
                    else -> emptyList() // Ligne 324
                } // Ligne 325
                val out = mutableListOf<File>() // Ligne 326
                try { // Ligne 327
                    context.contentResolver.query( // Ligne 328
                        collection, // Ligne 329
                        arrayOf(android.provider.MediaStore.MediaColumns.DATA), // Ligne 330
                        null, null, // Ligne 331
                        "${android.provider.MediaStore.MediaColumns.DATE_MODIFIED} DESC" // Ligne 332
                    )?.use { cursor -> // Ligne 333
                        val idx = cursor.getColumnIndexOrThrow(android.provider.MediaStore.MediaColumns.DATA) // Ligne 334
                        while (cursor.moveToNext() && out.size < 1000) { // Ligne 335
                            val p = cursor.getString(idx) ?: continue // Ligne 336
                            val f = File(p) // Ligne 337
                            if (f.exists() && f.extension.lowercase() in allowedExt) out.add(f) // Ligne 338
                        } // Ligne 339
                    } // Ligne 340
                } catch (_: Exception) { } // Ligne 341
                out // Ligne 342
            } // Ligne 343
            categoryLoading = false // Ligne 344
        } // Ligne 345
    } // Ligne 346

    /* ---------- Racine (/) en lecture seule, sans root ---------- */ // Ligne 348
    LaunchedEffect(currentDir, selectedCategory, selectedTab, refreshTrigger) { // Ligne 349
        if (selectedTab == "Fichiers" && isSystemReadOnlyPath(currentDir, rootDir)) { // Ligne 350
            rootLoading = true // Ligne 351
            rootFiles = withContext(Dispatchers.IO) { // Ligne 352
                try { // Ligne 353
                    if (!currentDir.exists() || !currentDir.canRead()) { // Ligne 354
                        emptyList() // Ligne 355
                    } else { // Ligne 356
                        val directList = currentDir.listFiles()?.toList() // Ligne 357
                        if (directList != null) { // Ligne 358
                            directList // Ligne 359
                        } else if (currentDir.absolutePath == "/") { // Ligne 360
                            RootHelper.smartList() // Ligne 361
                        } else { // Ligne 362
                            emptyList() // Ligne 363
                        } // Ligne 364
                    } // Ligne 365
                } catch (_: Exception) { // Ligne 366
                    emptyList() // Ligne 367
                } // Ligne 368
            } // Ligne 369
            rootLoading = false // Ligne 370
        } // Ligne 371
    } // Ligne 372

    var recentFiles by remember { mutableStateOf<List<File>>(emptyList()) } // Ligne 374
    var recentLoading by remember { mutableStateOf(false) } // Ligne 375
    LaunchedEffect(selectedTab, refreshTrigger) { // Ligne 376
        if (selectedTab == "Récents") { // Ligne 377
            recentLoading = true // Ligne 378
            recentFiles = withContext(Dispatchers.IO) { // Ligne 379
                rootDir.walkTopDown() // Ligne 380
                    .maxDepth(6) // Ligne 381
                    .filter { it.isFile && !it.name.startsWith(".") } // Ligne 382
                    .sortedByDescending { it.lastModified() } // Ligne 383
                    .take(30) // Ligne 384
                    .toList() // Ligne 385
            } // Ligne 386
            recentLoading = false // Ligne 387
        } // Ligne 388
    } // Ligne 389

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? -> // Ligne 391
        uri?.let { // Ligne 392
            if (!checkWritableOrToast(currentDir)) return@let // Ligne 393
            scope.launch { // Ligne 394
                try { // Ligne 395
                    var fileName = "Import_${System.currentTimeMillis()}" // Ligne 396
                    context.contentResolver.query( // Ligne 397
                        it, // Ligne 398
                        arrayOf(OpenableColumns.DISPLAY_NAME), // Ligne 399
                        null, null, null // Ligne 400
                    )?.use { cursor -> // Ligne 401
                        if (cursor.moveToFirst()) { // Ligne 402
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME) // Ligne 403
                            if (idx >= 0 && !cursor.isNull(idx)) { // Ligne 404
                                cursor.getString(idx)?.let { name -> fileName = name } // Ligne 405
                            } // Ligne 406
                        } // Ligne 407
                    } // Ligne 408
                    val destFile = uniqueDest(currentDir, fileName) // Ligne 409
                    withContext(Dispatchers.IO) { // Ligne 410
                        context.contentResolver.openInputStream(it)?.use { input -> // Ligne 411
                            destFile.outputStream().use { output -> input.copyTo(output) } // Ligne 412
                        } // Ligne 413
                    } // Ligne 414
                    refreshTrigger++ // Ligne 415
                    Toast.makeText(context, "Importé : ${destFile.name}", Toast.LENGTH_SHORT).show() // Ligne 416
                } catch (_: Exception) { // Ligne 417
                    Toast.makeText(context, "Erreur d'importation", Toast.LENGTH_SHORT).show() // Ligne 418
                } // Ligne 419
            } // Ligne 420
        } // Ligne 421
    } // Ligne 422

    BackHandler(enabled = selectedTab == "Fichiers" && currentDir != rootDir) { // Ligne 424
        if (currentDir.absolutePath == "/") { // Ligne 425
            currentDir = rootDir // Ligne 426
            selectedCategory = "Tous" // Ligne 427
        } else { // Ligne 428
            currentDir = currentDir.parentFile ?: rootDir // Ligne 429
        } // Ligne 430
    } // Ligne 431

    val categories = listOf( // Ligne 433
        CategoryItem("Tous", Icons.Filled.Apps, Color(0xFF6366F1)), // Ligne 434
        CategoryItem("Images", Icons.Filled.Image, Color(0xFFEC4899)), // Ligne 435
        CategoryItem("Vidéos", Icons.Filled.VideoLibrary, Color(0xFFF59E0B)), // Ligne 436
        CategoryItem("Audio", Icons.Filled.Audiotrack, Color(0xFF10B981)), // Ligne 437
        CategoryItem("Documents", Icons.Filled.Description, Color(0xFF3B82F6)), // Ligne 438
        CategoryItem("PDF", Icons.Filled.PictureAsPdf, Color(0xFFEF4444)), // Ligne 439
        CategoryItem("APK", Icons.Filled.Android, Color(0xFF84CC16)), // Ligne 440
        CategoryItem("Archives", Icons.Filled.FolderZip, Color(0xFFF97316)), // Ligne 441
        CategoryItem("Téléchargements", Icons.Filled.Download, Color(0xFF8B5CF6)), // Ligne 442
        CategoryItem("Racine", Icons.Filled.Storage, Color(0xFF64748B)) // Ligne 443
    ) // Ligne 444

    val displayedFiles = remember(currentDir, searchQuery, selectedCategory, selectedTab, sortByName, refreshTrigger, favorites.size, categoryFiles, rootFiles, isSystemRootActive) { // Ligne 446
        val baseList: List<File> = when (selectedTab) { // Ligne 447
            "Favoris" -> favorites.map { File(it) }.filter { it.exists() } // Ligne 448
            "Corbeille" -> { // Ligne 449
                trashDir(rootDir).listFiles() // Ligne 450
                    ?.filter { !it.name.endsWith(".meta") } // Ligne 451
                    ?.sortedByDescending { it.lastModified() } // Ligne 452
                    ?: emptyList() // Ligne 453
            } // Ligne 454
            "Récents" -> recentFiles // Ligne 455
            else -> { // Ligne 456
                if (isMediaCategory) { // Ligne 457
                    categoryFiles // Ligne 458
                } else if (isSystemRootActive) { // Ligne 459
                    rootFiles // Ligne 460
                } else { // Ligne 461
                    when (selectedCategory) { // Ligne 462
                        "Téléchargements" -> // Ligne 463
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) // Ligne 464
                                .listFiles()?.toList() ?: emptyList() // Ligne 465
                        else -> currentDir.listFiles()?.toList() ?: emptyList() // Ligne 466
                    } // Ligne 467
                } // Ligne 468
            } // Ligne 469
        } // Ligne 470

        baseList.filter { file -> // Ligne 472
            val notHidden = selectedTab == "Corbeille" || showHidden || !file.name.startsWith(".") // Ligne 473
            val matchesSearch = searchQuery.isBlank() || file.name.contains(searchQuery, ignoreCase = true) // Ligne 474
            val ext = file.extension.lowercase() // Ligne 475
            val matchesCat = when (selectedCategory) { // Ligne 476
                "Images" -> !file.isDirectory && ext in listOf("jpg", "jpeg", "png", "gif", "webp") // Ligne 477
                "Vidéos" -> !file.isDirectory && ext in listOf("mp4", "mkv", "avi", "mov") // Ligne 478
                "Audio" -> !file.isDirectory && ext in listOf("mp3", "wav", "ogg", "m4a", "flac") // Ligne 479
                "Documents" -> !file.isDirectory && ext in listOf("doc", "docx", "txt", "xls", "xlsx", "ppt", "pptx", "csv") // Ligne 480
                "PDF" -> !file.isDirectory && ext == "pdf" // Ligne 481
                "APK" -> !file.isDirectory && ext == "apk" // Ligne 482
                "Archives" -> !file.isDirectory && ext in listOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso", "img", "cab", "deb", "rpm", "jar") // Ligne 483
                else -> true // Ligne 484
            } // Ligne 485
            notHidden && matchesSearch && matchesCat // Ligne 486
        }.sortedWith( // Ligne 487
            if (sortByName) compareBy({ !it.isDirectory }, { it.name.lowercase() }) // Ligne 488
            else compareBy({ !it.isDirectory }, { -it.lastModified() }) // Ligne 489
        ) // Ligne 490
    } // Ligne 491

    Scaffold( // Ligne 493
        topBar = { // Ligne 494
            TopAppBar( // Ligne 495
                title = { Text("Gestionnaire de fichiers") }, // Ligne 496
                actions = { // Ligne 497
                    IconButton(onClick = { showHidden = !showHidden; refreshTrigger++ }) { // Ligne 498
                        Icon( // Ligne 499
                            imageVector = if (showHidden) Icons.Filled.Visibility else Icons.Filled.VisibilityOff, // Ligne 500
                            contentDescription = "Fichiers cachés" // Ligne 501
                        ) // Ligne 502
                    } // Ligne 503
                    IconButton(onClick = onToggleTheme) { // Ligne 504
                        Icon( // Ligne 505
                            imageVector = if (isDark) Icons.Filled.LightMode else Icons.Filled.DarkMode, // Ligne 506
                            contentDescription = "Changer de thème" // Ligne 507
                        ) // Ligne 508
                    } // Ligne 509
                    IconButton(onClick = { isGridView = !isGridView }) { // Ligne 510
                        Icon( // Ligne 511
                            imageVector = if (isGridView) Icons.Filled.ViewList else Icons.Filled.GridView, // Ligne 512
                            contentDescription = "Changer l'affichage" // Ligne 513
                        ) // Ligne 514
                    } // Ligne 515
                    IconButton(onClick = { sortByName = !sortByName; refreshTrigger++ }) { // Ligne 516
                        Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Trier") // Ligne 517
                    } // Ligne 518
                } // Ligne 519
            ) // Ligne 520
        }, // Ligne 521
        bottomBar = { // Ligne 522
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) { // Ligne 523
                val navItems = listOf( // Ligne 524
                    "Fichiers" to Icons.Filled.Folder, // Ligne 525
                    "Récents" to Icons.Filled.History, // Ligne 526
                    "Favoris" to Icons.Filled.Star, // Ligne 527
                    "Stockage" to Icons.Filled.PieChart, // Ligne 528
                    "FTP" to Icons.Filled.WifiTethering, // Ligne 529
                    "Corbeille" to Icons.Filled.Delete // Ligne 530
                ) // Ligne 531
                navItems.forEach { (label, icon) -> // Ligne 532
                    NavigationBarItem( // Ligne 533
                        selected = selectedTab == label, // Ligne 534
                        onClick = { selectedTab = label }, // Ligne 535
                        icon = { // Ligne 536
                            Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp)) // Ligne 537
                        }, // Ligne 538
                        label = { // Ligne 539
                            Text(label, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) // Ligne 540
                        } // Ligne 541
                    ) // Ligne 542
                } // Ligne 543
            } // Ligne 544
        }, // Ligne 545
        floatingActionButton = { // Ligne 546
            if (selectedTab == "Fichiers" && !isSystemRootActive) { // Ligne 547
                FloatingActionButton(onClick = { showCreateSheet = true }) { // Ligne 548
                    Icon(Icons.Filled.Add, contentDescription = "Créer") // Ligne 549
                } // Ligne 550
            } // Ligne 551
        } // Ligne 552
    ) { innerPadding -> // Ligne 553
        Column( // Ligne 554
            modifier = Modifier // Ligne 555
                .fillMaxSize() // Ligne 556
                .padding(innerPadding) // Ligne 557
        ) { // Ligne 558
            OutlinedTextField( // Ligne 559
                value = searchQuery, // Ligne 560
                onValueChange = { searchQuery = it }, // Ligne 561
                modifier = Modifier // Ligne 562
                    .fillMaxWidth() // Ligne 563
                    .padding(horizontal = 16.dp, vertical = 8.dp), // Ligne 564
                singleLine = true, // Ligne 565
                label = { Text("Rechercher") }, // Ligne 566
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) } // Ligne 567
            ) // Ligne 568

            if (selectedTab == "Fichiers") { // Ligne 570
                Row( // Ligne 571
                    modifier = Modifier // Ligne 572
                        .fillMaxWidth() // Ligne 573
                        .horizontalScroll(rememberScrollState()) // Ligne 574
                        .padding(horizontal = 8.dp), // Ligne 575
                    horizontalArrangement = Arrangement.spacedBy(8.dp) // Ligne 576
                ) { // Ligne 577
                    categories.forEach { category -> // Ligne 578
                        FilterChip( // Ligne 579
                            selected = (category.name == "Racine" && isSystemRootActive) || // Ligne 580
                                (!isSystemRootActive && selectedCategory == category.name), // Ligne 581
                            onClick = { // Ligne 582
                                if (category.name == "Racine") { // Ligne 583
                                    currentDir = androidSystemRoot // Ligne 584
                                    selectedCategory = "Racine" // Ligne 585
                                    refreshTrigger++ // Ligne 586
                                } else { // Ligne 587
                                    if (isSystemRootActive) { // Ligne 588
                                        currentDir = rootDir // Ligne 589
                                    } // Ligne 590
                                    selectedCategory = category.name // Ligne 591
                                } // Ligne 592
                            }, // Ligne 593
                            label = { Text(category.name) }, // Ligne 594
                            leadingIcon = { // Ligne 595
                                Icon( // Ligne 596
                                    category.icon, // Ligne 597
                                    contentDescription = null, // Ligne 598
                                    tint = category.color // Ligne 599
                                ) // Ligne 600
                            } // Ligne 601
                        ) // Ligne 602
                    } // Ligne 603
                } // Ligne 604

                val pathLabel = if (isSystemRootActive) { // Ligne 606
                    "${currentDir.absolutePath} (Lecture seule)" // Ligne 607
                } else { // Ligne 608
                    currentDir.absolutePath // Ligne 609
                } // Ligne 610
                Text( // Ligne 611
                    text = pathLabel, // Ligne 612
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), // Ligne 613
                    maxLines = 1, // Ligne 614
                    overflow = TextOverflow.Ellipsis, // Ligne 615
                    style = MaterialTheme.typography.bodySmall // Ligne 616
                ) // Ligne 617
            } // Ligne 618

            if (selectedTab == "Corbeille" && trashActionTarget == null && // Ligne 620
                trashDir(rootDir).listFiles()?.any { !it.name.endsWith(".meta") } == true // Ligne 621
            ) { // Ligne 622
                TextButton( // Ligne 623
                    onClick = { // Ligne 624
                        scope.launch { // Ligne 625
                            val ok = withContext(Dispatchers.IO) { // Ligne 626
                                var all = true // Ligne 627
                                trashDir(rootDir).listFiles()?.forEach { // Ligne 628
                                    if (!it.deleteRecursively()) all = false // Ligne 629
                                } // Ligne 630
                                all // Ligne 631
                            } // Ligne 632
                            Toast.makeText( // Ligne 633
                                context, // Ligne 634
                                if (ok) "Corbeille vidée" else "Certains éléments n'ont pas pu être supprimés", // Ligne 635
                                Toast.LENGTH_SHORT // Ligne 636
                            ).show() // Ligne 637
                            refreshTrigger++ // Ligne 638
                        } // Ligne 639
                    }, // Ligne 640
                    modifier = Modifier.padding(horizontal = 16.dp) // Ligne 641
                ) { // Ligne 642
                    Text("Vider la corbeille", color = MaterialTheme.colorScheme.error) // Ligne 643
                } // Ligne 644
            } // Ligne 645

            when (selectedTab) { // Ligne 647
                "Stockage" -> StorageStatsView(rootDir) // Ligne 648
                "FTP" -> FtpHubScreen() // Ligne 649
                else -> { // Ligne 650
                    if ((recentLoading && selectedTab == "Récents") || // Ligne 651
                        (categoryLoading && isMediaCategory && categoryFiles.isEmpty()) || // Ligne 652
                        (rootLoading && isSystemRootActive) // Ligne 653
                    ) { // Ligne 654
                        Box( // Ligne 655
                            modifier = Modifier.fillMaxSize(), // Ligne 656
                            contentAlignment = Alignment.Center // Ligne 657
                        ) { // Ligne 658
                            CircularProgressIndicator() // Ligne 659
                        } // Ligne 660
                    } else if (displayedFiles.isEmpty()) { // Ligne 661
                        Box( // Ligne 662
                            modifier = Modifier.fillMaxSize(), // Ligne 663
                            contentAlignment = Alignment.Center // Ligne 664
                        ) { // Ligne 665
                            Text("Aucun fichier à afficher") // Ligne 666
                        } // Ligne 667
                    } else if (isGridView) { // Ligne 668
                        LazyVerticalGrid( // Ligne 669
                            columns = GridCells.Adaptive(minSize = 140.dp), // Ligne 670
                            modifier = Modifier.fillMaxSize(), // Ligne 671
                            contentPadding = PaddingValues(8.dp) // Ligne 672
                        ) { // Ligne 673
                            items(displayedFiles, key = { it.absolutePath }) { file -> // Ligne 674
                                FileGridItem( // Ligne 675
                                    file = file, // Ligne 676
                                    onClick = { handleFileClick(file) } // Ligne 677
                                ) // Ligne 678
                            } // Ligne 679
                        } // Ligne 680
                    } else { // Ligne 681
                        LazyColumn( // Ligne 682
                            modifier = Modifier.fillMaxSize(), // Ligne 683
                            contentPadding = PaddingValues(bottom = 80.dp) // Ligne 684
                        ) { // Ligne 685
                            items(displayedFiles, key = { it.absolutePath }) { file -> // Ligne 686
                                FileListItem( // Ligne 687
                                    file = file, // Ligne 688
                                    onClick = { handleFileClick(file) }, // Ligne 689
                                    onMoreClick = { // Ligne 690
                                        if (selectedTab == "Corbeille") trashActionTarget = file // Ligne 691
                                        else selectedFileForAction = file // Ligne 692
                                    } // Ligne 693
                                ) // Ligne 694
                            } // Ligne 695
                        } // Ligne 696
                    } // Ligne 697
                } // Ligne 698
            } // Ligne 699
        } // Ligne 700
    } // Ligne 701

    if (showCreateSheet) { // Ligne 703
        ModalBottomSheet(onDismissRequest = { showCreateSheet = false }) { // Ligne 704
            Column( // Ligne 705
                modifier = Modifier // Ligne 706
                    .fillMaxWidth() // Ligne 707
                    .padding(16.dp), // Ligne 708
                verticalArrangement = Arrangement.spacedBy(8.dp) // Ligne 709
            ) { // Ligne 710
                Text("Créer ou importer", style = MaterialTheme.typography.titleLarge) // Ligne 711

                TextButton(onClick = { // Ligne 713
                    showCreateSheet = false // Ligne 714
                    if (checkWritableOrToast(currentDir)) { // Ligne 715
                        createDialogType = "Dossier" // Ligne 716
                        inputName = "" // Ligne 717
                    } // Ligne 718
                }) { // Ligne 719
                    Icon(Icons.Filled.CreateNewFolder, contentDescription = null) // Ligne 720
                    Spacer(Modifier.width(8.dp)) // Ligne 721
                    Text("Nouveau dossier") // Ligne 722
                } // Ligne 723

                TextButton(onClick = { // Ligne 725
                    showCreateSheet = false // Ligne 726
                    if (checkWritableOrToast(currentDir)) { // Ligne 727
                        createDialogType = "Fichier" // Ligne 728
                        inputName = "" // Ligne 729
                    } // Ligne 730
                }) { // Ligne 731
                    Icon(Icons.AutoMirrored.Filled.InsertDriveFile, contentDescription = null) // Ligne 732
                    Spacer(Modifier.width(8.dp)) // Ligne 733
                    Text("Nouveau fichier") // Ligne 734
                } // Ligne 735

                TextButton(onClick = { // Ligne 737
                    showCreateSheet = false // Ligne 738
                    if (checkWritableOrToast(currentDir)) { // Ligne 739
                        createDialogType = "Note" // Ligne 740
                        inputName = "" // Ligne 741
                        inputNoteContent = "" // Ligne 742
                    } // Ligne 743
                }) { // Ligne 744
                    Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = null) // Ligne 745
                    Spacer(Modifier.width(8.dp)) // Ligne 746
                    Text("Nouvelle note") // Ligne 747
                } // Ligne 748

                TextButton(onClick = { // Ligne 750
                    showCreateSheet = false // Ligne 751
                    if (checkWritableOrToast(currentDir)) { // Ligne 752
                        importLauncher.launch("*/*") // Ligne 753
                    } // Ligne 754
                }) { // Ligne 755
                    Icon(Icons.Filled.FileUpload, contentDescription = null) // Ligne 756
                    Spacer(Modifier.width(8.dp)) // Ligne 757
                    Text("Importer un fichier") // Ligne 758
                } // Ligne 759

                Spacer(Modifier.height(24.dp)) // Ligne 761
            } // Ligne 762
        } // Ligne 763
    } // Ligne 764

    createDialogType?.let { type -> // Ligne 766
        AlertDialog( // Ligne 767
            onDismissRequest = { createDialogType = null }, // Ligne 768
            title = { Text("Créer : $type") }, // Ligne 769
            text = { // Ligne 770
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { // Ligne 771
                    OutlinedTextField( // Ligne 772
                        value = inputName, // Ligne 773
                        onValueChange = { inputName = it }, // Ligne 774
                        label = { Text("Nom") }, // Ligne 775
                        singleLine = true // Ligne 776
                    ) // Ligne 777
                    if (type == "Note") { // Ligne 778
                        OutlinedTextField( // Ligne 779
                            value = inputNoteContent, // Ligne 780
                            onValueChange = { inputNoteContent = it }, // Ligne 781
                            label = { Text("Contenu de la note") }, // Ligne 782
                            minLines = 3 // Ligne 783
                        ) // Ligne 784
                    } // Ligne 785
                } // Ligne 786
            }, // Ligne 787
            confirmButton = { // Ligne 788
                TextButton(onClick = { // Ligne 789
                    if (!checkWritableOrToast(currentDir)) { // Ligne 790
                        createDialogType = null // Ligne 791
                        return@TextButton // Ligne 792
                    } // Ligne 793
                    val name = inputName.trim() // Ligne 794
                    if (name.isNotEmpty()) { // Ligne 795
                        val newFile = uniqueDest(currentDir, name) // Ligne 796
                        val success = when (type) { // Ligne 797
                            "Dossier" -> newFile.mkdir() // Ligne 798
                            "Fichier" -> newFile.createNewFile() // Ligne 799
                            "Note" -> { // Ligne 800
                                val noteFile = if (name.endsWith(".txt", ignoreCase = true)) { // Ligne 801
                                    newFile // Ligne 802
                                } else { // Ligne 803
                                    uniqueDest(currentDir, "$name.txt") // Ligne 804
                                } // Ligne 805
                                noteFile.writeText(inputNoteContent) // Ligne 806
                                true // Ligne 807
                            } // Ligne 808
                            else -> false // Ligne 809
                        } // Ligne 810
                        if (success) { // Ligne 811
                            Toast.makeText(context, "Créé", Toast.LENGTH_SHORT).show() // Ligne 812
                            refreshTrigger++ // Ligne 813
                        } else { // Ligne 814
                            Toast.makeText(context, "Impossible de créer cet élément", Toast.LENGTH_SHORT).show() // Ligne 815
                        } // Ligne 816
                    } // Ligne 817
                    createDialogType = null // Ligne 818
                }) { // Ligne 819
                    Text("Créer") // Ligne 820
                } // Ligne 821
            }, // Ligne 822
            dismissButton = { // Ligne 823
                TextButton(onClick = { createDialogType = null }) { // Ligne 824
                    Text("Annuler") // Ligne 825
                } // Ligne 826
            } // Ligne 827
        ) // Ligne 828
    } // Ligne 829

    renameTarget?.let { file -> // Ligne 831
        AlertDialog( // Ligne 832
            onDismissRequest = { renameTarget = null }, // Ligne 833
            title = { Text("Renommer") }, // Ligne 834
            text = { // Ligne 835
                OutlinedTextField( // Ligne 836
                    value = inputName, // Ligne 837
                    onValueChange = { inputName = it }, // Ligne 838
                    label = { Text("Nouveau nom") }, // Ligne 839
                    singleLine = true // Ligne 840
                ) // Ligne 841
            }, // Ligne 842
            confirmButton = { // Ligne 843
                TextButton(onClick = { // Ligne 844
                    val parent = file.parentFile ?: currentDir // Ligne 845
                    if (!checkWritableOrToast(parent)) { // Ligne 846
                        renameTarget = null // Ligne 847
                        return@TextButton // Ligne 848
                    } // Ligne 849
                    val newName = inputName.trim() // Ligne 850
                    if (newName.isNotEmpty() && newName != file.name) { // Ligne 851
                        val destination = uniqueDest(parent, newName) // Ligne 852
                        if (file.renameTo(destination)) { // Ligne 853
                            val idx = favorites.indexOf(file.absolutePath) // Ligne 854
                            if (idx >= 0) favorites[idx] = destination.absolutePath // Ligne 855
                            refreshTrigger++ // Ligne 856
                        } else { // Ligne 857
                            Toast.makeText(context, "Impossible de renommer", Toast.LENGTH_SHORT).show() // Ligne 858
                        } // Ligne 859
                    } // Ligne 860
                    renameTarget = null // Ligne 861
                }) { // Ligne 862
                    Text("Renommer") // Ligne 863
                } // Ligne 864
            }, // Ligne 865
            dismissButton = { // Ligne 866
                TextButton(onClick = { renameTarget = null }) { // Ligne 867
                    Text("Annuler") // Ligne 868
                } // Ligne 869
            } // Ligne 870
        ) // Ligne 871
    } // Ligne 872

    selectedFileForAction?.let { file -> // Ligne 874
        val fileWritable = canWriteDirectory(file.parentFile ?: currentDir, rootDir) // Ligne 875
        val currentWritable = canWriteDirectory(currentDir, rootDir) // Ligne 876
        AlertDialog( // Ligne 877
            onDismissRequest = { selectedFileForAction = null }, // Ligne 878
            title = { Text(file.name) }, // Ligne 879
            text = { // Ligne 880
                Column { // Ligne 881
                    TextButton(onClick = { // Ligne 882
                        if (favorites.contains(file.absolutePath)) { // Ligne 883
                            favorites.remove(file.absolutePath) // Ligne 884
                        } else { // Ligne 885
                            favorites.add(file.absolutePath) // Ligne 886
                        } // Ligne 887
                        selectedFileForAction = null // Ligne 888
                        refreshTrigger++ // Ligne 889
                    }) { // Ligne 890
                        Text(if (favorites.contains(file.absolutePath)) "Retirer des favoris" else "Ajouter aux favoris") // Ligne 891
                    } // Ligne 892

                    if (fileWritable) { // Ligne 894
                        TextButton(onClick = { // Ligne 895
                            inputName = file.name // Ligne 896
                            renameTarget = file // Ligne 897
                            selectedFileForAction = null // Ligne 898
                        }) { // Ligne 899
                            Text("Renommer") // Ligne 900
                        } // Ligne 901

                        TextButton(onClick = { // Ligne 903
                            scope.launch { // Ligne 904
                                val ok = withContext(Dispatchers.IO) { moveToTrash(rootDir, file) } // Ligne 905
                                Toast.makeText( // Ligne 906
                                    context, // Ligne 907
                                    if (ok) "Déplacé vers la corbeille" else "Impossible de déplacer l'élément", // Ligne 908
                                    Toast.LENGTH_SHORT // Ligne 909
                                ).show() // Ligne 910
                                selectedFileForAction = null // Ligne 911
                                refreshTrigger++ // Ligne 912
                            } // Ligne 913
                        }) { // Ligne 914
                            Text("Déplacer vers la corbeille") // Ligne 915
                        } // Ligne 916
                    } // Ligne 917

                    TextButton(onClick = { // Ligne 919
                        clipboardFile = file to false // Ligne 920
                        selectedFileForAction = null // Ligne 921
                        Toast.makeText(context, "Copie sélectionnée", Toast.LENGTH_SHORT).show() // Ligne 922
                    }) { // Ligne 923
                        Text("Copier") // Ligne 924
                    } // Ligne 925

                    if (fileWritable) { // Ligne 927
                        TextButton(onClick = { // Ligne 928
                            clipboardFile = file to true // Ligne 929
                            selectedFileForAction = null // Ligne 930
                            Toast.makeText(context, "Déplacement sélectionné", Toast.LENGTH_SHORT).show() // Ligne 931
                        }) { // Ligne 932
                            Text("Couper") // Ligne 933
                        } // Ligne 934
                    } // Ligne 935

                    if (clipboardFile != null && currentWritable) { // Ligne 937
                        TextButton(onClick = { // Ligne 938
                            scope.launch { // Ligne 939
                                val (source, isCut) = clipboardFile!! // Ligne 940
                                val destination = uniqueDest(currentDir, source.name) // Ligne 941
                                val success = withContext(Dispatchers.IO) { // Ligne 942
                                    if (isCut) { // Ligne 943
                                        if (source.renameTo(destination)) true // Ligne 944
                                        else { // Ligne 945
                                            val copied = if (source.isDirectory) { // Ligne 946
                                                source.copyRecursively(destination, overwrite = true) // Ligne 947
                                            } else { // Ligne 948
                                                source.copyTo(destination, overwrite = true).exists() // Ligne 949
                                            } // Ligne 950
                                            if (copied) { // Ligne 951
                                                if (source.isDirectory) source.deleteRecursively() else source.delete() // Ligne 952
                                            } // Ligne 953
                                            copied // Ligne 954
                                        } // Ligne 955
                                    } else { // Ligne 956
                                        if (source.isDirectory) source.copyRecursively(destination, overwrite = true) // Ligne 957
                                        else source.copyTo(destination, overwrite = true).exists() // Ligne 958
                                    } // Ligne 959
                                } // Ligne 960
                                Toast.makeText( // Ligne 961
                                    context, // Ligne 962
                                    if (success) "Terminé" else "Échec de l'opération", // Ligne 963
                                    Toast.LENGTH_SHORT // Ligne 964
                                ).show() // Ligne 965
                                if (isCut && success) clipboardFile = null // Ligne 966
                                selectedFileForAction = null // Ligne 967
                                refreshTrigger++ // Ligne 968
                            } // Ligne 969
                        }) { // Ligne 970
                            Text("Coller ici") // Ligne 971
                        } // Ligne 972
                    } // Ligne 973
                } // Ligne 974
            }, // Ligne 975
            confirmButton = { // Ligne 976
                TextButton(onClick = { selectedFileForAction = null }) { // Ligne 977
                    Text("Fermer") // Ligne 978
                } // Ligne 979
            } // Ligne 980
        ) // Ligne 981
    } // Ligne 982

    trashActionTarget?.let { entry -> // Ligne 984
        AlertDialog( // Ligne 985
            onDismissRequest = { trashActionTarget = null }, // Ligne 986
            title = { Text(entry.name) }, // Ligne 987
            text = { // Ligne 988
                Column { // Ligne 989
                    TextButton(onClick = { // Ligne 990
                        scope.launch { // Ligne 991
                            val restoredIn = withContext(Dispatchers.IO) { restoreFromTrash(rootDir, entry) } // Ligne 992
                            Toast.makeText( // Ligne 993
                                context, // Ligne 994
                                if (restoredIn.isNotEmpty()) "Restauré dans $restoredIn" else "Restauration impossible", // Ligne 995
                                Toast.LENGTH_SHORT // Ligne 996
                            ).show() // Ligne 997
                            trashActionTarget = null // Ligne 998
                            refreshTrigger++ // Ligne 999
                        } // Ligne 1000
                    }) { // Ligne 1001
                        Text("Restaurer") // Ligne 1002
                    } // Ligne 1003

                    TextButton(onClick = { // Ligne 1005
                        scope.launch { // Ligne 1006
                            val ok = withContext(Dispatchers.IO) { // Ligne 1007
                                val deleted = entry.deleteRecursively() // Ligne 1008
                                File(trashDir(rootDir), entry.name + ".meta").delete() // Ligne 1009
                                deleted // Ligne 1010
                            } // Ligne 1011
                            Toast.makeText( // Ligne 1012
                                context, // Ligne 1013
                                if (ok) "Supprimé définitivement" else "Suppression impossible", // Ligne 1014
                                Toast.LENGTH_SHORT // Ligne 1015
                            ).show() // Ligne 1016
                            trashActionTarget = null // Ligne 1017
                            refreshTrigger++ // Ligne 1018
                        } // Ligne 1019
                    }) { // Ligne 1020
                        Text("Supprimer définitivement", color = MaterialTheme.colorScheme.error) // Ligne 1021
                    } // Ligne 1022
                } // Ligne 1023
            }, // Ligne 1024
            confirmButton = { // Ligne 1025
                TextButton(onClick = { trashActionTarget = null }) { // Ligne 1026
                    Text("Fermer") // Ligne 1027
                } // Ligne 1028
            } // Ligne 1029
        ) // Ligne 1030
    } // Ligne 1031

    archiveTarget?.let { f -> // Ligne 1033
        ArchiveViewerScreen(f) { archiveTarget = null; refreshTrigger++ } // Ligne 1034
    } // Ligne 1035
    imageTarget?.let { f -> // Ligne 1036
        ImageViewerScreen(f) { imageTarget = null } // Ligne 1037
    } // Ligne 1038
    mediaTarget?.let { f -> // Ligne 1039
        MediaPlayerScreen(f) { mediaTarget = null } // Ligne 1040
    } // Ligne 1041
    editorTarget?.let { f -> // Ligne 1042
        TextEditor(f) { editorTarget = null; refreshTrigger++ } // Ligne 1043
    } // Ligne 1044
} // Ligne 1045

@Composable // Ligne 1047
fun FileListItem(file: File, onClick: () -> Unit, onMoreClick: () -> Unit) { // Ligne 1048
    Row( // Ligne 1049
        modifier = Modifier // Ligne 1050
            .fillMaxWidth() // Ligne 1051
            .clickable(onClick = onClick) // Ligne 1052
            .padding(horizontal = 16.dp, vertical = 10.dp), // Ligne 1053
        verticalAlignment = Alignment.CenterVertically // Ligne 1054
    ) { // Ligne 1055
        Icon( // Ligne 1056
            imageVector = if (file.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, // Ligne 1057
            contentDescription = null, // Ligne 1058
            tint = if (file.isDirectory) Color(0xFF6366F1) else MaterialTheme.colorScheme.primary, // Ligne 1059
            modifier = Modifier.size(32.dp) // Ligne 1060
        ) // Ligne 1061
        Column( // Ligne 1062
            modifier = Modifier // Ligne 1063
                .weight(1f) // Ligne 1064
                .padding(horizontal = 12.dp) // Ligne 1065
        ) { // Ligne 1066
            Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) // Ligne 1067
            Text( // Ligne 1068
                if (file.isDirectory) "Dossier" else formatSize(file.length()), // Ligne 1069
                style = MaterialTheme.typography.bodySmall, // Ligne 1070
                color = MaterialTheme.colorScheme.onSurfaceVariant // Ligne 1071
            ) // Ligne 1072
        } // Ligne 1073
        IconButton(onClick = onMoreClick) { // Ligne 1074
            Icon(Icons.Filled.MoreVert, contentDescription = "Options") // Ligne 1075
        } // Ligne 1076
    } // Ligne 1077
} // Ligne 1078

@Composable // Ligne 1080
fun FileGridItem(file: File, onClick: () -> Unit) { // Ligne 1081
    Card( // Ligne 1082
        modifier = Modifier // Ligne 1083
            .padding(6.dp) // Ligne 1084
            .fillMaxWidth() // Ligne 1085
            .clickable(onClick = onClick) // Ligne 1086
    ) { // Ligne 1087
        Column( // Ligne 1088
            modifier = Modifier.padding(16.dp), // Ligne 1089
            horizontalAlignment = Alignment.CenterHorizontally // Ligne 1090
        ) { // Ligne 1091
            Icon( // Ligne 1092
                imageVector = if (file.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, // Ligne 1093
                contentDescription = null, // Ligne 1094
                tint = if (file.isDirectory) Color(0xFF6366F1) else MaterialTheme.colorScheme.primary, // Ligne 1095
                modifier = Modifier.size(42.dp) // Ligne 1096
            ) // Ligne 1097
            Spacer(Modifier.height(8.dp)) // Ligne 1098
            Text( // Ligne 1099
                file.name, // Ligne 1100
                maxLines = 2, // Ligne 1101
                overflow = TextOverflow.Ellipsis, // Ligne 1102
                textAlign = TextAlign.Center // Ligne 1103
            ) // Ligne 1104
            if (file.isFile) { // Ligne 1105
                Text(formatSize(file.length()), style = MaterialTheme.typography.bodySmall) // Ligne 1106
            } // Ligne 1107
        } // Ligne 1108
    } // Ligne 1109
} // Ligne 1110

@Composable // Ligne 1112
fun StorageStatsView(rootDir: File) { // Ligne 1113
    val stat = remember(rootDir) { StatFs(rootDir.absolutePath) } // Ligne 1114
    val total = stat.totalBytes // Ligne 1115
    val available = stat.availableBytes // Ligne 1116
    val used = (total - available).coerceAtLeast(0L) // Ligne 1117
    val progress = if (total > 0L) used.toFloat() / total.toFloat() else 0f // Ligne 1118

    Column( // Ligne 1120
        modifier = Modifier // Ligne 1121
            .fillMaxWidth() // Ligne 1122
            .padding(24.dp), // Ligne 1123
        verticalArrangement = Arrangement.spacedBy(12.dp) // Ligne 1124
    ) { // Ligne 1125
        Text("Stockage interne", style = MaterialTheme.typography.titleLarge) // Ligne 1126
        LinearProgressIndicator( // Ligne 1127
            progress = { progress.coerceIn(0f, 1f) }, // Ligne 1128
            modifier = Modifier.fillMaxWidth() // Ligne 1129
        ) // Ligne 1130
        Text("Utilisé : ${formatSize(used)}") // Ligne 1131
        Text("Disponible : ${formatSize(available)}") // Ligne 1132
        Text("Total : ${formatSize(total)}") // Ligne 1133
    } // Ligne 1134
} // Ligne 1135

@Composable // Ligne 1137
fun PermissionScreen(onRequestLegacy: () -> Unit, hasLegacyFlow: Boolean) { // Ligne 1138
    val context = LocalContext.current // Ligne 1139
    val permissionLauncher = rememberLauncherForActivityResult( // Ligne 1140
        ActivityResultContracts.StartActivityForResult() // Ligne 1141
    ) { } // Ligne 1142

    Column( // Ligne 1144
        modifier = Modifier // Ligne 1145
            .fillMaxSize() // Ligne 1146
            .padding(24.dp), // Ligne 1147
        verticalArrangement = Arrangement.Center, // Ligne 1148
        horizontalAlignment = Alignment.CenterHorizontally // Ligne 1149
    ) { // Ligne 1150
        Text( // Ligne 1151
            "L'accès au stockage est nécessaire pour afficher les fichiers.", // Ligne 1152
            textAlign = TextAlign.Center // Ligne 1153
        ) // Ligne 1154
        Spacer(Modifier.height(16.dp)) // Ligne 1155
        Button(onClick = { // Ligne 1156
            if (hasLegacyFlow) { // Ligne 1157
                onRequestLegacy() // Ligne 1158
            } else { // Ligne 1159
                val intent = Intent( // Ligne 1160
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, // Ligne 1161
                    Uri.parse("package:${context.packageName}") // Ligne 1162
                ) // Ligne 1163
                permissionLauncher.launch(intent) // Ligne 1164
            } // Ligne 1165
        }) { // Ligne 1166
            Text("Accorder l'accès") // Ligne 1167
        } // Ligne 1168
    } // Ligne 1169
} // Ligne 1170

fun formatSize(bytes: Long): String { // Ligne 1172
    if (bytes < 1024L) return "$bytes B" // Ligne 1173
    val units = listOf("KB", "MB", "GB", "TB") // Ligne 1174
    var size = bytes.toDouble() // Ligne 1175
    var unitIndex = -1 // Ligne 1176
    do { // Ligne 1177
        size /= 1024.0 // Ligne 1178
        unitIndex++ // Ligne 1179
    } while (size >= 1024.0 && unitIndex < units.lastIndex) // Ligne 1180
    return String.format(Locale.getDefault(), "%.1f %s", size, units[unitIndex]) // Ligne 1181
} // Ligne 1182
