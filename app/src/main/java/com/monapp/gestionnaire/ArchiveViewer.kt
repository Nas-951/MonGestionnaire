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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

private data class ExtractOutcome(
    val dest: File,
    val count: Int,
    val skipped: Int,
    val error: String?,
    val cancelled: Boolean
)

internal enum class BaseKind { HERE, DOWNLOADS, CUSTOM }

internal fun nearestExisting(f: File): File? {
    var c: File? = f
    while (c != null && !c.exists()) c = c.parentFile
    return c
}

internal fun canExtractTo(dir: File): Boolean {
    val e = nearestExisting(dir) ?: return false
    return e.isDirectory && e.canWrite()
}

private fun friendlyError(e: String): String =
    if (e.contains("assphrase", true) || e.contains("password", true) || e.contains("mot de passe", true))
        "Mot de passe requis ou incorrect. Saisissez-le dans le menu d'extraction."
    else e

private fun entryName(path: String) = path.replace('\\', '/').trimEnd('/').substringAfterLast('/')

@Composable
fun ArchiveViewerScreen(file: File, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var entries by remember { mutableStateOf<List<ArchiveEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var archivePassword by remember { mutableStateOf<String?>(null) }
    var askPassword by remember { mutableStateOf(false) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var checkingPassword by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showOptions by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0) }
    var runTotal by remember { mutableStateOf(0) }
    var currentName by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<ExtractOutcome?>(null) }
    val cancelFlag = remember { AtomicBoolean(false) }

    DisposableEffect(Unit) {
        onDispose {
            cancelFlag.set(true)
            ArchiveManager.release(file)
        }
    }

    LaunchedEffect(file.absolutePath, archivePassword) {
        val pw = archivePassword
        if (pw == null) {
            val encrypted = withContext(Dispatchers.IO) {
                runCatching { ArchiveManager.needsPassword(file) }.getOrDefault(false)
            }
            if (encrypted) {
                askPassword = true
                return@LaunchedEffect
            }
        }
        val res = withContext(Dispatchers.IO) { runCatching { ArchiveManager.list(file, pw) } }
        loadError = res.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
        val list = res.getOrDefault(emptyList())
        entries = list
        selected = list.map { it.path }.toSet()
        loading = false
    }

    val allFiles = remember(entries) { entries.filter { !it.isDir } }
    val selectedFiles = remember(entries, selected) { allFiles.filter { it.path in selected } }
    val totalSize = remember(selectedFiles) { selectedFiles.sumOf { it.size.coerceAtLeast(0L) } }

    fun toggle(e: ArchiveEntry) {
        val norm = e.path.replace('\\', '/').trimEnd('/')
        val turnOn = e.path !in selected
        val s = selected.toMutableSet()
        if (e.isDir) {
            val prefix = "$norm/"
            for (x in entries) {
                val xp = x.path.replace('\\', '/')
                if (xp.trimEnd('/') == norm || xp.startsWith(prefix)) {
                    if (turnOn) s.add(x.path) else s.remove(x.path)
                }
            }
        } else {
            if (turnOn) s.add(e.path) else s.remove(e.path)
        }
        if (!turnOn) {
            val parts = norm.split('/')
            var acc = ""
            for (i in 0 until parts.size - 1) {
                acc = if (acc.isEmpty()) parts[i] else "$acc/${parts[i]}"
                for (x in entries) {
                    if (x.isDir && x.path.replace('\\', '/').trimEnd('/') == acc) s.remove(x.path)
                }
            }
        }
        selected = s
    }

    fun start(dest: File, policy: ConflictPolicy, password: String?, everything: Boolean) {
        showOptions = false
        running = true
        progress = 0
        runTotal = if (everything) allFiles.size else selectedFiles.size
        currentName = ""
        cancelFlag.set(false)
        val only = if (everything || selectedFiles.size == allFiles.size) null else selectedFiles.map { it.path }.toSet()
        scope.launch {
            val ctx = ExtractContext(
                destDir = dest,
                policy = policy,
                only = only,
                onProgress = { n, name ->
                    progress = n
                    currentName = name
                },
                isCancelled = { cancelFlag.get() },
                password = password ?: archivePassword
            )
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    dest.mkdirs()
                    ArchiveManager.extract(file, ctx)
                }
            }
            val ex = r.exceptionOrNull()
            val cancelled = ex is java.util.concurrent.CancellationException
            result = ExtractOutcome(
                dest = dest,
                count = ctx.count,
                skipped = ctx.skipped,
                error = if (cancelled || ex == null) null else (ex.message ?: ex.javaClass.simpleName),
                cancelled = cancelled
            )
            running = false
        }
    }

    FullScreenDialog(onDismissRequest = { if (!running) onClose() }) {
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
                        Text(
                            file.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!loading) {
                            Text(
                                "${allFiles.size} fichier(s) · ${formatSize(allFiles.sumOf { it.size.coerceAtLeast(0L) })}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    TextButton(
                        onClick = { showOptions = true },
                        enabled = !loading && selectedFiles.isNotEmpty() && !running
                    ) { Text("Extraire") }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "Menu")
                        }
                        val quickParent = file.parentFile ?: Environment.getExternalStorageDirectory()
                        val quickOk = !loading && allFiles.isNotEmpty() && !running && canExtractTo(quickParent)
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Extraire la sélection…") },
                                enabled = !loading && selectedFiles.isNotEmpty() && !running,
                                onClick = {
                                    menuOpen = false
                                    showOptions = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Tout extraire ici") },
                                enabled = quickOk,
                                onClick = {
                                    menuOpen = false
                                    start(quickParent, ConflictPolicy.RENAME, null, true)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Tout extraire dans « ${ArchiveManager.displayBaseName(file)} »") },
                                enabled = quickOk,
                                onClick = {
                                    menuOpen = false
                                    start(File(quickParent, ArchiveManager.displayBaseName(file)), ConflictPolicy.RENAME, null, true)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Tout sélectionner") },
                                enabled = !loading && entries.isNotEmpty(),
                                onClick = {
                                    menuOpen = false
                                    selected = entries.map { it.path }.toSet()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Tout désélectionner") },
                                enabled = !loading && entries.isNotEmpty(),
                                onClick = {
                                    menuOpen = false
                                    selected = emptySet()
                                }
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )

                when {
                    loading -> Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) { CircularProgressIndicator() }

                    entries.isEmpty() -> Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (loadError != null) "Impossible d'ouvrir cette archive : $loadError"
                            else "Archive vide, protégée par un mot de passe ou format non reconnu.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (loadError != null) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }

                    else -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { selected = entries.map { it.path }.toSet() }) { Text("Tout") }
                            TextButton(onClick = { selected = emptySet() }) { Text("Aucun") }
                            Spacer(Modifier.weight(1f))
                            Text(
                                "${selectedFiles.size} sélectionné(s)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        LazyColumn(modifier = Modifier.weight(1f)) {
                            itemsIndexed(entries, key = { i, _ -> i }) { _, e ->
                                val depth = e.path.replace('\\', '/').trimEnd('/').count { it == '/' }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { toggle(e) }
                                        .padding(start = (4 + depth.coerceAtMost(6) * 14).dp, end = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(checked = e.path in selected, onCheckedChange = { toggle(e) })
                                    Icon(
                                        if (e.isDir) Icons.Filled.Folder else Icons.Filled.InsertDriveFile,
                                        contentDescription = null,
                                        tint = if (e.isDir) Color(0xFFF97316) else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        entryName(e.path),
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (!e.isDir) {
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            formatSize(e.size.coerceAtLeast(0L)),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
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
                    enabled = !loading && selectedFiles.isNotEmpty() && !running,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                ) {
                    Icon(Icons.Filled.Unarchive, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Extraire (${selectedFiles.size})…")
                }
            }
    }

    if (showOptions) {
        ExtractOptionsDialog(
            archive = file,
            fileCount = selectedFiles.size,
            totalSize = totalSize,
            onDismiss = { showOptions = false },
            onConfirm = { dest, policy, pw -> start(dest, policy, pw, false) }
        )
    }

    if (running) {
        val fraction = if (runTotal > 0) (progress.toFloat() / runTotal).coerceIn(0f, 1f) else 0f
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Extraction en cours…") },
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
                        "$progress / $runTotal fichier(s)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { cancelFlag.set(true) }) { Text("Annuler") }
            }
        )
    }

    if (askPassword) {
        var pw by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Archive protégée") },
            text = {
                Column {
                    Text(
                        "Entrez le mot de passe pour ouvrir « ${file.name} ».",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = pw,
                        onValueChange = {
                            pw = it
                            passwordError = null
                        },
                        singleLine = true,
                        label = { Text("Mot de passe") },
                        isError = passwordError != null,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (passwordError != null) {
                        Text(
                            passwordError ?: "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = pw.isNotEmpty() && !checkingPassword,
                    onClick = {
                        checkingPassword = true
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                runCatching { ArchiveManager.checkPassword(file, pw) }.getOrDefault(true)
                            }
                            checkingPassword = false
                            if (ok) {
                                askPassword = false
                                archivePassword = pw
                            } else {
                                passwordError = "Mot de passe incorrect."
                            }
                        }
                    }
                ) { Text(if (checkingPassword) "Vérification…" else "Ouvrir") }
            },
            dismissButton = { TextButton(onClick = onClose) { Text("Annuler") } }
        )
    }

    result?.let { r ->
        AlertDialog(
            onDismissRequest = {},
            title = {
                Text(
                    when {
                        r.cancelled -> "Extraction annulée"
                        r.error != null -> "Extraction interrompue"
                        r.count == 0 -> "Aucun fichier extrait"
                        else -> "Extraction terminée"
                    }
                )
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text("${r.count} fichier(s) extraits")
                    if (r.skipped > 0) Text("${r.skipped} ignoré(s) (déjà présents)")
                    if (r.error != null) {
                        Spacer(Modifier.height(8.dp))
                        Text("Erreur : ${friendlyError(r.error)}", color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        r.dest.absolutePath,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    result = null
                    onClose()
                }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("chemin", r.dest.absolutePath))
                    Toast.makeText(context, "Chemin copié", Toast.LENGTH_SHORT).show()
                }) { Text("Copier le chemin") }
            }
        )
    }
}

@Composable
internal fun OptionRow(
    selected: Boolean,
    title: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ExtractOptionsDialog(
    archive: File,
    fileCount: Int,
    totalSize: Long,
    onDismiss: () -> Unit,
    onConfirm: (File, ConflictPolicy, String?) -> Unit
) {
    val parent = archive.parentFile ?: Environment.getExternalStorageDirectory()
    val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    val name = ArchiveManager.displayBaseName(archive)

    var base by remember { mutableStateOf(if (canExtractTo(parent)) BaseKind.HERE else BaseKind.DOWNLOADS) }
    var custom by remember { mutableStateOf<File?>(null) }
    var subfolder by remember { mutableStateOf(true) }
    var policy by remember { mutableStateOf(ConflictPolicy.RENAME) }
    var showPicker by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }

    val baseDir: File? = when (base) {
        BaseKind.HERE -> parent
        BaseKind.DOWNLOADS -> downloads
        BaseKind.CUSTOM -> custom
    }
    val dest: File? = baseDir?.let { if (subfolder) File(it, name) else it }
    val writable = dest != null && canExtractTo(dest)
    val free = dest?.let { nearestExisting(it)?.usableSpace }
    val enoughSpace = free == null || totalSize <= 0L || free >= totalSize

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Extraire") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "$fileCount fichier(s) · ${formatSize(totalSize)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Text("Extraire dans", style = MaterialTheme.typography.labelLarge)
                OptionRow(
                    selected = base == BaseKind.HERE,
                    title = "Dossier de l'archive",
                    subtitle = if (canExtractTo(parent)) parent.absolutePath else "Lecture seule",
                    enabled = canExtractTo(parent),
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
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Créer un dossier « $name »",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Switch(checked = subfolder, onCheckedChange = { subfolder = it })
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Destination : ${dest?.absolutePath ?: "—"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (writable) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.error
                )
                if (dest == null) {
                    Text(
                        "Choisissez un dossier de destination.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (dest != null && !writable) {
                    Text(
                        "Ce dossier n'est pas modifiable.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (!enoughSpace) {
                    Text(
                        "Espace insuffisant (${formatSize(free ?: 0L)} libres).",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text("Si un fichier existe déjà", style = MaterialTheme.typography.labelLarge)
                OptionRow(
                    selected = policy == ConflictPolicy.RENAME,
                    title = "Garder les deux",
                    subtitle = "Le nouveau fichier devient « nom (1) »",
                    onClick = { policy = ConflictPolicy.RENAME }
                )
                OptionRow(
                    selected = policy == ConflictPolicy.SKIP,
                    title = "Ignorer",
                    subtitle = "Le fichier existant n'est pas touché",
                    onClick = { policy = ConflictPolicy.SKIP }
                )
                OptionRow(
                    selected = policy == ConflictPolicy.OVERWRITE,
                    title = "Remplacer",
                    subtitle = "Le fichier existant est écrasé",
                    onClick = { policy = ConflictPolicy.OVERWRITE }
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    label = { Text("Mot de passe (si l'archive en a un)") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = writable && enoughSpace,
                onClick = { dest?.let { onConfirm(it, policy, password.ifEmpty { null }) } }
            ) { Text("Extraire") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } }
    )

    if (showPicker) {
        FolderPickerDialog(
            start = custom,
            onDismiss = {
                showPicker = false
                if (custom == null) base = if (canExtractTo(parent)) BaseKind.HERE else BaseKind.DOWNLOADS
            },
            onPick = {
                custom = it
                base = BaseKind.CUSTOM
                showPicker = false
            }
        )
    }
}

@Composable
internal fun FolderPickerDialog(start: File?, onDismiss: () -> Unit, onPick: (File) -> Unit) {
    val context = LocalContext.current
    val storageRoot = remember { Environment.getExternalStorageDirectory() }
    var current by remember { mutableStateOf(start?.takeIf { it.isDirectory } ?: storageRoot) }
    var refresh by remember { mutableStateOf(0) }
    var showNew by remember { mutableStateOf(false) }
    val folders = remember(current, refresh) {
        (current.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") } ?: emptyList())
            .sortedBy { it.name.lowercase() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choisir un dossier") },
        text = {
            Column {
                Text(
                    current.absolutePath,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (current.absolutePath != storageRoot.absolutePath) {
                        TextButton(onClick = { current = current.parentFile ?: storageRoot }) {
                            Icon(Icons.Filled.ArrowUpward, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Parent")
                        }
                    }
                    TextButton(onClick = { showNew = true }) {
                        Icon(Icons.Filled.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Nouveau")
                    }
                }
                LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {
                    if (folders.isEmpty()) {
                        item {
                            Text(
                                "Aucun sous-dossier",
                                modifier = Modifier.padding(vertical = 8.dp),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    items(folders, key = { it.absolutePath }) { f ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { current = f }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Filled.Folder,
                                contentDescription = null,
                                tint = Color(0xFFF97316),
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                f.name,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = current.canWrite(), onClick = { onPick(current) }) {
                Text("Choisir ce dossier")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } }
    )

    if (showNew) {
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNew = false },
            title = { Text("Nouveau dossier") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    label = { Text("Nom du dossier") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val t = newName.trim()
                    val d = File(current, t)
                    when {
                        !isValidFileName(t) ->
                            Toast.makeText(context, "Nom invalide", Toast.LENGTH_SHORT).show()
                        d.exists() ->
                            Toast.makeText(context, "Un élément porte déjà ce nom", Toast.LENGTH_SHORT).show()
                        d.mkdirs() -> {
                            current = d
                            refresh++
                            showNew = false
                        }
                        else ->
                            Toast.makeText(context, "Création impossible", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Créer") }
            },
            dismissButton = { TextButton(onClick = { showNew = false }) { Text("Annuler") } }
        )
    }
}
