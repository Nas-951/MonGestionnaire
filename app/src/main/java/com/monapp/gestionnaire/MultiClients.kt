package com.monapp.gestionnaire

/*
 * ============================================================
 *  SFTP + WEBDAV + ÉDITEUR DE TEXTE
 *  3 fichiers à copier dans app/src/main/java/com/monapp/gestionnaire/
 * ============================================================
 *
 * 1) build.gradle (module app), dans dependencies :
 *    implementation("com.jcraft:jsch:0.1.55")            // SFTP
 *    implementation("com.squareup.okhttp3:okhttp:4.12.0") // WebDAV
 *
 * 2) Copie ce fichier entier en le nommant MultiClients.kt
 *    (il contient les 3 écrans : SftpClientScreen, WebDavScreen, TextEditor).
 *
 * 3) Intégration dans MainActivity.kt :
 *
 *    a) Onglet FTP : remplace
 *         "FTP" -> FtpServerView()
 *       par
 *         "FTP" -> FtpHubScreen()
 *       (FtpHubScreen plus bas : onglets Serveur / FTP / FTPS / SFTP / WebDAV)
 *
 *    b) Éditeur de texte : dans le AlertDialog de selectedFileForAction,
 *       ajoute ce TextButton en premier dans la Column :
 *
 *         if (file.isFile && file.extension.lowercase() in
 *             listOf("txt", "md", "log", "json", "xml", "html", "css", "js", "kt", "csv")
 *         ) {
 *             TextButton(onClick = {
 *                 editorTarget = file
 *                 selectedFileForAction = null
 *             }) {
 *                 Text("✏️ Modifier")
 *             }
 *         }
 *
 *       et ajoute dans FileManagerApp :
 *
 *         var editorTarget by remember { mutableStateOf<File?>(null) }
 *         editorTarget?.let { file -> TextEditor(file) { editorTarget = null; refreshTrigger++ } }
 * ============================================================
 */

import android.net.Uri
import android.os.Environment
import android.util.Xml
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.SftpATTRS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.apache.commons.net.ftp.FTPClient
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

/* ============================================================
 *  PARTIE 1 — SFTP (JSch, port 22, chiffré)
 * ============================================================ */

data class SftpEntry(val name: String, val isDir: Boolean, val size: Long, val modified: Long)

private fun sftpList(channel: ChannelSftp, path: String): List<SftpEntry> {
    val out = mutableListOf<SftpEntry>()
    @Suppress("UNCHECKED_CAST")
    val entries = channel.ls(path) as? Vector<ChannelSftp.LsEntry> ?: return emptyList()
    for (e in entries) {
        if (e.filename == "." || e.filename == "..") continue
        val attrs: SftpATTRS = e.attrs
        out.add(SftpEntry(e.filename, attrs.isDir, attrs.size, attrs.mTime * 1000L))
    }
    return out.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
}

@Composable
fun SftpClientScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("22") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }

    var channel by remember { mutableStateOf<ChannelSftp?>(null) }
    var session by remember { mutableStateOf<com.jcraft.jsch.Session?>(null) }
    var connecting by remember { mutableStateOf(false) }
    var cwd by remember { mutableStateOf("/") }
    var entries by remember { mutableStateOf<List<SftpEntry>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun refresh(ch: ChannelSftp, path: String) {
        scope.launch {
            busy = true
            try {
                entries = withContext(Dispatchers.IO) { sftpList(ch, path) }
                cwd = path
                error = null
            } catch (e: Exception) {
                error = "Liste impossible : ${e.message}"
            }
            busy = false
        }
    }

    if (channel == null) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Client SFTP (SSH)", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = host, onValueChange = { host = it },
                label = { Text("Adresse (ex : 192.168.1.20 ou monnas.local)") },
                modifier = Modifier.fillMaxWidth(), singleLine = true
            )
            OutlinedTextField(
                value = port, onValueChange = { port = it.filter { ch -> ch.isDigit() } },
                label = { Text("Port") }, modifier = Modifier.fillMaxWidth(), singleLine = true
            )
            OutlinedTextField(
                value = user, onValueChange = { user = it },
                label = { Text("Utilisateur") }, modifier = Modifier.fillMaxWidth(), singleLine = true
            )
            OutlinedTextField(
                value = pass, onValueChange = { pass = it },
                label = { Text("Mot de passe") }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                visualTransformation = PasswordVisualTransformation()
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Button(
                onClick = {
                    val h = host.trim()
                    if (h.isEmpty() || user.trim().isEmpty()) {
                        error = "Adresse et utilisateur requis"
                        return@Button
                    }
                    connecting = true
                    error = null
                    scope.launch {
                        try {
                            val s = withContext(Dispatchers.IO) {
                                val jsch = JSch()
                                val sess = jsch.getSession(user.trim(), h, port.toIntOrNull() ?: 22)
                                sess.setPassword(pass)
                                // Serveurs personnels : on accepte la clé inconnue au 1er contact
                                sess.setConfig("StrictHostKeyChecking", "no")
                                sess.connect(10000)
                                val ch = sess.openChannel("sftp") as ChannelSftp
                                ch.connect(10000)
                                sess to ch
                            }
                            session = s.first
                            channel = s.second
                            refresh(s.second, "/")
                        } catch (e: Exception) {
                            error = "Connexion échouée : ${e.message}"
                        }
                        connecting = false
                    }
                },
                enabled = !connecting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (connecting) "Connexion..." else "Se connecter")
            }
        }
        return
    }

    val ch = channel!!
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("SFTP : $host", style = MaterialTheme.typography.bodySmall)
                Text(cwd, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { refresh(ch, cwd) }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Rafraîchir")
            }
            IconButton(onClick = {
                scope.launch {
                    busy = true
                    withContext(Dispatchers.IO) {
                        runCatching { ch.disconnect(); session?.disconnect() }
                    }
                    channel = null; session = null; entries = emptyList()
                    busy = false
                }
            }) {
                Icon(Icons.Filled.Close, contentDescription = "Déconnexion")
            }
        }

        if (cwd != "/") {
            ListItem(
                headlineContent = { Text("..") },
                supportingContent = { Text("Dossier parent") },
                leadingContent = { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) },
                modifier = Modifier.clickable { refresh(ch, cwd.substringBeforeLast('/', "").ifEmpty { "/" }) }
            )
        }

        if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

        LazyColumn(modifier = Modifier.fillMaxWidth()) {
            items(entries, key = { it.name }) { entry ->
                val remotePath = if (cwd.endsWith("/")) cwd + entry.name else "$cwd/${entry.name}"
                ListItem(
                    headlineContent = { Text(entry.name, maxLines = 1) },
                    supportingContent = {
                        Text(
                            if (entry.isDir) "Dossier distant"
                            else "${formatSize(entry.size)} · " +
                                SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(entry.modified))
                        )
                    },
                    leadingContent = {
                        Icon(
                            if (entry.isDir) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                            contentDescription = null,
                            tint = if (entry.isDir) Color(0xFF6366F1) else MaterialTheme.colorScheme.primary
                        )
                    },
                    trailingContent = {
                        if (!entry.isDir) {
                            IconButton(onClick = {
                                scope.launch {
                                    busy = true
                                    try {
                                        val downloads = Environment.getExternalStoragePublicDirectory(
                                            Environment.DIRECTORY_DOWNLOADS
                                        )
                                        downloads.mkdirs()
                                        val ok = withContext(Dispatchers.IO) {
                                            ch.get(remotePath, File(downloads, entry.name).outputStream())
                                            true
                                        }
                                        Toast.makeText(context,
                                            if (ok) "Téléchargé : Download/${entry.name}" else "Échec",
                                            Toast.LENGTH_SHORT).show()
                                    } catch (e: Exception) {
                                        Toast.makeText(context, "Erreur : ${e.message}", Toast.LENGTH_SHORT).show()
                                    }
                                    busy = false
                                }
                            }) {
                                Icon(Icons.Filled.Download, contentDescription = "Télécharger")
                            }
                        }
                    },
                    modifier = Modifier.clickable { if (entry.isDir) refresh(ch, remotePath) }
                )
            }
        }
    }
}

/* ============================================================
 *  PARTIE 2 — WEBDAV (Nextcloud, Synology, Box, https://)
 * ============================================================ */

data class DavEntry(val href: String, val name: String, val isDir: Boolean, val size: Long, val modified: Long)

/** Parse minimal d'une réponse PROPFIND (Depth: 1). */
private fun parseDavResponse(xml: String): List<DavEntry> {
    val out = mutableListOf<DavEntry>()
    val parser = Xml.newPullParser()
    parser.setInput(xml.reader())
    var event = parser.eventType
    var inResponse = false
    var href = ""
    var size = 0L
    var modified = ""
    var isCollection = false
    var tag = ""
    while (event != XmlPullParser.END_DOCUMENT) {
        when (event) {
            XmlPullParser.START_TAG -> {
                tag = parser.name.lowercase()
                when (tag) {
                    "response" -> { inResponse = true; href = ""; size = 0L; modified = ""; isCollection = false }
                    "collection" -> isCollection = true
                    "getcontentlength" -> size = parser.nextText().toLongOrNull() ?: 0L
                    "getlastmodified" -> modified = parser.nextText() ?: ""
                    "href" -> href = parser.nextText() ?: ""
                }
            }
            XmlPullParser.END_TAG -> {
                if (parser.name.lowercase() == "response" && inResponse) {
                    val decoded = URLDecoder.decode(href.trim(), "UTF-8")
                    val clean = decoded.removeSuffix("/")
                    val name = clean.substringAfterLast('/').ifEmpty { clean }
                    if (name.isNotEmpty() && href.isNotEmpty()) {
                        val mtime = try {
                            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(modified)?.time ?: 0L
                        } catch (_: Exception) { 0L }
                        out.add(DavEntry(href, name, isCollection, size, mtime))
                    }
                    inResponse = false
                }
            }
        }
        event = parser.next()
    }
    return out.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
}

@Composable
fun WebDavScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }

    var connected by remember { mutableStateOf(false) }
    var baseUrl by remember { mutableStateOf("") }
    var authHeader by remember { mutableStateOf("") }
    var cwd by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<DavEntry>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val http = remember {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    // Base d'une URL : https://serveur/nextcloud/remote.php/dav/files/USER
    fun davPath(name: String): String = cwd.trimEnd('/') + "/" + name

    fun list(path: String) {
        scope.launch {
            busy = true
            try {
                val target = baseUrl.trimEnd('/') + path
                val body = """<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop>
                    <d:resourcetype/><d:getcontentlength/><d:getlastmodified/>
                    </d:prop></d:propfind>""".toRequestBody("application/xml".toMediaType())
                val req = Request.Builder()
                    .url(target)
                    .header("Authorization", authHeader)
                    .header("Depth", "1")
                    .method("PROPFIND", body)
                    .build()
                val resp = withContext(Dispatchers.IO) { http.newCall(req).execute() }
                resp.use {
                    if (!it.isSuccessful) throw Exception("HTTP ${it.code}")
                    val list = parseDavResponse(it.body?.string() ?: "")
                        .filter { e -> URLDecoder.decode(e.href, "UTF-8").removeSuffix("/") != baseUrl.removeSuffix("/") + path.trimEnd('/') }
                    entries = list
                    cwd = path
                    error = null
                }
            } catch (e: Exception) {
                error = "Liste impossible : ${e.message}"
            }
            busy = false
        }
    }

    if (!connected) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("WebDAV / Nextcloud", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = url, onValueChange = { url = it },
                label = { Text("URL du dossier (ex : https://nas.fr/remote.php/dav/files/moi)") },
                modifier = Modifier.fillMaxWidth(), singleLine = true
            )
            OutlinedTextField(
                value = user, onValueChange = { user = it },
                label = { Text("Utilisateur") }, modifier = Modifier.fillMaxWidth(), singleLine = true
            )
            OutlinedTextField(
                value = pass, onValueChange = { pass = it },
                label = { Text("Mot de passe / mot d'application") },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                visualTransformation = PasswordVisualTransformation()
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Button(
                onClick = {
                    val u = url.trim()
                    if (!u.startsWith("http")) {
                        error = "L'URL doit commencer par http:// ou https://"
                        return@Button
                    }
                    val credentials = android.util.Base64.encodeToString(
                        "$user:$pass".toByteArray(), android.util.Base64.NO_WRAP
                    )
                    baseUrl = u; authHeader = "Basic $credentials"
                    connected = true
                    list("")
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Se connecter")
            }
        }
        return
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "WebDAV : $cwd",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { list(cwd) }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Rafraîchir")
            }
            IconButton(onClick = { connected = false; entries = emptyList(); cwd = "" }) {
                Icon(Icons.Filled.Close, contentDescription = "Déconnexion")
            }
        }

        if (cwd.isNotEmpty()) {
            ListItem(
                headlineContent = { Text("..") },
                supportingContent = { Text("Dossier parent") },
                leadingContent = { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) },
                modifier = Modifier.clickable { list(cwd.substringBeforeLast('/', "")) }
            )
        }

        if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

        LazyColumn(modifier = Modifier.fillMaxWidth()) {
            items(entries, key = { it.href }) { entry ->
                val isDir = entry.isDir
                val target = davPath(entry.name)
                ListItem(
                    headlineContent = { Text(entry.name, maxLines = 1) },
                    supportingContent = {
                        Text(
                            if (isDir) "Dossier distant"
                            else "${formatSize(entry.size)} · " +
                                SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(entry.modified))
                        )
                    },
                    leadingContent = {
                        Icon(
                            if (isDir) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                            contentDescription = null,
                            tint = if (isDir) Color(0xFF6366F1) else MaterialTheme.colorScheme.primary
                        )
                    },
                    trailingContent = {
                        IconButton(onClick = {
                            scope.launch {
                                busy = true
                                try {
                                    val fullUrl = baseUrl.trimEnd('/') + target
                                    if (isDir) {
                                        val req = Request.Builder().url(fullUrl)
                                            .header("Authorization", authHeader)
                                            .delete().build()
                                        withContext(Dispatchers.IO) { http.newCall(req).execute().close() }
                                    } else {
                                        val req = Request.Builder().url(fullUrl)
                                            .header("Authorization", authHeader)
                                            .delete().build()
                                        withContext(Dispatchers.IO) { http.newCall(req).execute().close() }
                                    }
                                    Toast.makeText(context, "Supprimé", Toast.LENGTH_SHORT).show()
                                    list(cwd)
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Erreur : ${e.message}", Toast.LENGTH_SHORT).show()
                                }
                                busy = false
                            }
                        }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Supprimer")
                        }
                    },
                    modifier = Modifier.clickable {
                        if (isDir) list(target)
                        else {
                            // Téléchargement WebDAV
                            scope.launch {
                                busy = true
                                try {
                                    val fullUrl = baseUrl.trimEnd('/') + target
                                    val req = Request.Builder().url(fullUrl)
                                        .header("Authorization", authHeader).build()
                                    val downloads = Environment.getExternalStoragePublicDirectory(
                                        Environment.DIRECTORY_DOWNLOADS
                                    )
                                    downloads.mkdirs()
                                    val dest = File(downloads, entry.name)
                                    withContext(Dispatchers.IO) {
                                        http.newCall(req).execute().use { resp ->
                                            if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}")
                                            resp.body?.byteStream()?.use { input ->
                                                dest.outputStream().use { output -> input.copyTo(output) }
                                            }
                                        }
                                    }
                                    Toast.makeText(context,
                                        "Téléchargé : Download/${entry.name}", Toast.LENGTH_SHORT).show()
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Erreur : ${e.message}", Toast.LENGTH_SHORT).show()
                                }
                                busy = false
                            }
                        }
                    }
                )
            }
        }
    }
}

/* ============================================================
 *  PARTIE 3 — ÉDITEUR DE TEXTE
 * ============================================================ */

@Composable
fun TextEditor(file: File, onClose: () -> Unit) {
    val context = LocalContext.current
    var content by remember { mutableStateOf(runCatching { file.readText() }.getOrElse { "" }) }
    var dirty by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("✏️ ${file.name}${if (dirty) " •" else ""}") },
        text = {
            Column {
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it; dirty = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 240.dp, max = 400.dp),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                runCatching { file.writeText(content) }
                    .onSuccess {
                        Toast.makeText(context, "Enregistré : ${file.name}", Toast.LENGTH_SHORT).show()
                        onClose()
                    }
                    .onFailure {
                        Toast.makeText(context, "Échec de l'enregistrement", Toast.LENGTH_SHORT).show()
                    }
            }) {
                Text("💾 Enregistrer")
            }
        },
        dismissButton = {
            TextButton(onClick = onClose) { Text("Fermer") }
        }
    )
}

/* ============================================================
 *  PARTIE 4 — HUB : Serveur / FTP / FTPS / SFTP / WebDAV
 *  Remplace "FTP" -> FtpServerView() par "FTP" -> FtpHubScreen()
 * ============================================================ */

@Composable
fun FtpHubScreen() {
    var selected by remember { mutableStateOf(0) }
    val tabs = listOf("Serveur", "FTP", "FTPS", "SFTP", "WebDAV")

    Column {
        TabRow(selectedTabIndex = selected) {
            tabs.forEachIndexed { i, label ->
                Tab(
                    selected = selected == i,
                    onClick = { selected = i },
                    text = { Text(label, fontSize = 11.sp) }
                )
            }
        }
        when (selected) {
            0 -> FtpServerView()
            1, 2 -> {
                // FTP / FTPS : réutilise le client existant.
                // Si tu as déjà FtpClientScreen() (canvas "client-ftp-android"),
                // tu peux appeler ici une variante avec secure précoché :
                FtpClientScreenCompat(secureDefault = selected == 2)
            }
            3 -> SftpClientScreen()
            4 -> WebDavScreen()
        }
    }
}

/**
 * Pont vers FtpClientScreen existant. Si tu n'as pas encore copié le
 * canvas "client-ftp-android", remplace temporairement ce composable par :
 *     Text("Copie d'abord le canvas client-ftp-android", ...)
 */
@Composable
fun FtpClientScreenCompat(secureDefault: Boolean) {
    // Astuce : ajoute un paramètre secureInitial: Boolean = false à
    // FtpClientScreen dans MultiClients.kt et initialise :
    //     var secure by remember { mutableStateOf(secureInitial) }
    FtpClientScreen()
}
