package com.monapp.gestionnaire

/*
 * ============================================================
 *  SERVEUR FTP (VUE) + SFTP + WEBDAV + HUB RÉSEAU
 *  Fichier : app/src/main/java/com/monapp/gestionnaire/MultiClients.kt
 *
 *  Dépendances nécessaires dans build.gradle (module app) :
 *    implementation("com.jcraft:jsch:0.1.55")
 *    implementation("com.squareup.okhttp3:okhttp:4.12.0")
 * ============================================================
 */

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
import androidx.compose.ui.text.font.FontWeight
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
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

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
                value = host,
                onValueChange = { host = it },
                label = { Text("Adresse (ex : 192.168.1.20 ou monnas.local)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = port,
                onValueChange = { port = it.filter { ch -> ch.isDigit() } },
                label = { Text("Port") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = user,
                onValueChange = { user = it },
                label = { Text("Utilisateur") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = pass,
                onValueChange = { pass = it },
                label = { Text("Mot de passe") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation()
            )
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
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
                                sess.setConfig("StrictHostKeyChecking", "no")
                                sess.connect(10000)
                                // Empreinte du serveur : mémorisée à la 1re connexion, puis vérifiée.
                                val fp = sess.hostKey.getFingerPrint(jsch)
                                val prefs = context.getSharedPreferences("known_hosts", android.content.Context.MODE_PRIVATE)
                                val hostId = "${h}:${port.toIntOrNull() ?: 22}"
                                val known = prefs.getString(hostId, null)
                                if (known != null && known != fp) {
                                    sess.disconnect()
                                    throw Exception("L'empreinte du serveur a changé : connexion bloquée (risque d'interception).")
                                }
                                if (known == null) prefs.edit().putString(hostId, fp).apply()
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
                Text(
                    cwd,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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
                    channel = null
                    session = null
                    entries = emptyList()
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
                modifier = Modifier.clickable {
                    refresh(ch, cwd.substringBeforeLast('/', "").ifEmpty { "/" })
                }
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
                                            uniqueDest(downloads, entry.name).outputStream().use { ch.get(remotePath, it) }
                                            true
                                        }
                                        Toast.makeText(
                                            context,
                                            if (ok) "Téléchargé : Download/${entry.name}" else "Échec",
                                            Toast.LENGTH_SHORT
                                        ).show()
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

data class DavEntry(val href: String, val name: String, val isDir: Boolean, val size: Long, val modified: Long)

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
                    "response" -> {
                        inResponse = true
                        href = ""
                        size = 0L
                        modified = ""
                        isCollection = false
                    }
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
                        } catch (_: Exception) {
                            0L
                        }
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
                    val currentTarget = baseUrl.trimEnd('/') + path.trimEnd('/')
                    val list = parseDavResponse(it.body?.string() ?: "")
                        .filter { e -> URLDecoder.decode(e.href, "UTF-8").removeSuffix("/") != currentTarget }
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
                value = url,
                onValueChange = { url = it },
                label = { Text("URL du dossier (ex : https://nas.fr/remote.php/dav/files/moi)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = user,
                onValueChange = { user = it },
                label = { Text("Utilisateur") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = pass,
                onValueChange = { pass = it },
                label = { Text("Mot de passe / mot d'application") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation()
            )
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Button(
                onClick = {
                    val u = url.trim()
                    if (!u.startsWith("http")) {
                        error = "L'URL doit commencer par http:// ou https://"
                        return@Button
                    }
                    val credentials = android.util.Base64.encodeToString(
                        "$user:$pass".toByteArray(),
                        android.util.Base64.NO_WRAP
                    )
                    baseUrl = u
                    authHeader = "Basic $credentials"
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
            IconButton(onClick = {
                connected = false
                entries = emptyList()
                cwd = ""
            }) {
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
                        var confirmDel by remember { mutableStateOf(false) }
                            if (confirmDel) {
                                androidx.compose.material3.AlertDialog(
                                    onDismissRequest = { confirmDel = false },
                                    title = { Text("Supprimer sur le serveur ?") },
                                    text = { Text("Cet élément sera supprimé définitivement.") },
                                    confirmButton = {
                                        androidx.compose.material3.TextButton(onClick = {
                                            confirmDel = false
                                            scope.launch {
                                busy = true
                                try {
                                    val fullUrl = baseUrl.trimEnd('/') + target
                                    val req = Request.Builder()
                                        .url(fullUrl)
                                        .header("Authorization", authHeader)
                                        .delete()
                                        .build()
                                    withContext(Dispatchers.IO) { http.newCall(req).execute().use { if (!it.isSuccessful) throw Exception("HTTP ${it.code}") } }
                                    Toast.makeText(context, "Supprimé", Toast.LENGTH_SHORT).show()
                                    list(cwd)
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Erreur : ${e.message}", Toast.LENGTH_SHORT).show()
                                }
                                busy = false
                            }
                                        }) { Text("Supprimer") }
                                    },
                                    dismissButton = {
                                        androidx.compose.material3.TextButton(onClick = { confirmDel = false }) { Text("Annuler") }
                                    }
                                )
                            }
                            IconButton(onClick = { confirmDel = true }) {
                                Icon(Icons.Filled.Delete, contentDescription = "Supprimer")
                        }
                    },
                    modifier = Modifier.clickable {
                        if (isDir) {
                            list(target)
                        } else {
                            scope.launch {
                                busy = true
                                try {
                                    val fullUrl = baseUrl.trimEnd('/') + target
                                    val req = Request.Builder()
                                        .url(fullUrl)
                                        .header("Authorization", authHeader)
                                        .build()
                                    val downloads = Environment.getExternalStoragePublicDirectory(
                                        Environment.DIRECTORY_DOWNLOADS
                                    )
                                    downloads.mkdirs()
                                    val dest = uniqueDest(downloads, entry.name)
                                    withContext(Dispatchers.IO) {
                                        http.newCall(req).execute().use { resp ->
                                            if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}")
                                            resp.body?.byteStream()?.use { input ->
                                                dest.outputStream().use { output -> input.copyTo(output) }
                                            }
                                        }
                                    }
                                    Toast.makeText(
                                        context,
                                        "Téléchargé : Download/${entry.name}",
                                        Toast.LENGTH_SHORT
                                    ).show()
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

private fun localIpv4Address(): String {
    return try {
        NetworkInterface.getNetworkInterfaces()?.toList()
            ?.flatMap { it.inetAddresses.toList() }
            ?.firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
            ?.hostAddress ?: "0.0.0.0"
    } catch (_: Exception) {
        "0.0.0.0"
    }
}

@Composable
fun FtpServerView() {
    val ip = remember { localIpv4Address() }
    var port by remember { mutableStateOf("2121") }
    var rootPath by remember {
        mutableStateOf(Environment.getExternalStorageDirectory().absolutePath)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Serveur FTP local", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("Adresse IP locale : $ip", style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = port,
            onValueChange = { port = it.filter { ch -> ch.isDigit() } },
            label = { Text("Port d'écoute") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = rootPath,
            onValueChange = { rootPath = it },
            label = { Text("Dossier racine partagé") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            text = "Utilise les onglets FTP, FTPS, SFTP ou WebDAV ci-dessus pour te connecter à un serveur distant.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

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
            1 -> FtpClientScreen(false)
            2 -> FtpClientScreen(true)
            3 -> SftpClientScreen()
            4 -> WebDavScreen()
        }
    }
}
