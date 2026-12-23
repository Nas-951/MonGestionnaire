package com.monapp.gestionnaire

/*
 * ============================================================
 *  CLIENT FTP / FTPS
 *  Fichier : app/src/main/java/com/monapp/gestionnaire/ftpserverservice.kt
 *
 *  Dépendance nécessaire dans build.gradle (module app) :
 *    implementation("commons-net:commons-net:3.10.0")
 * ============================================================
 */

import android.os.Environment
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPSClient
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

data class FtpConfig(
    val host: String,
    val port: Int,
    val user: String,
    val password: String,
    val secure: Boolean
)

data class RemoteEntry(
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long
)

private suspend fun ftpConnect(cfg: FtpConfig): FTPClient = withContext(Dispatchers.IO) {
    val client: FTPClient = if (cfg.secure) FTPSClient(cfg.port == 990) else FTPClient()
    client.connectTimeout = 10000
    client.defaultTimeout = 15000
    client.connect(cfg.host, cfg.port)
    if (!client.login(cfg.user, cfg.password)) {
        client.disconnect()
        throw Exception("Identifiants refusés par le serveur")
    }
    if (client is FTPSClient) {
        client.execPBSZ(0)
        client.execPROT("P")
    }
    client.enterLocalPassiveMode()
    client.setFileType(FTP.BINARY_FILE_TYPE)
    client
}

private fun ftpList(client: FTPClient, path: String): List<RemoteEntry> {
    val files: Array<FTPFile> = client.listFiles(path) ?: return emptyList()
    return files
        .filter { it.name != "." && it.name != ".." }
        .map { f ->
            RemoteEntry(
                name = f.name,
                isDir = f.isDirectory,
                size = f.size,
                modified = f.timestamp?.time?.time ?: 0L
            )
        }
        .sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
}

private fun ftpDownload(client: FTPClient, remotePath: String, destFile: File): Boolean =
    destFile.outputStream().use { client.retrieveFile(remotePath, it) }

private fun ftpUpload(client: FTPClient, localFile: File, remotePath: String): Boolean =
    client.storeFile(remotePath, localFile.inputStream())

private fun ftpMkdir(client: FTPClient, remotePath: String): Boolean =
    client.makeDirectory(remotePath)

private fun ftpDelete(client: FTPClient, remotePath: String, isDir: Boolean): Boolean =
    if (isDir) client.removeDirectory(remotePath) else client.deleteFile(remotePath)

private fun formatRemoteDate(ts: Long): String =
    if (ts <= 0L) "" else SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(ts))

private fun formatRemoteSize(bytes: Long): String = formatSize(bytes)

@Composable
fun FtpClientScreen(initialSecure: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("21") }
    var user by remember { mutableStateOf("anonymous") }
    var pass by remember { mutableStateOf("") }
    var secure by remember { mutableStateOf(initialSecure) }

    var client by remember { mutableStateOf<FTPClient?>(null) }
    var connecting by remember { mutableStateOf(false) }
    var cwd by remember { mutableStateOf("/") }
    var entries by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun pathOf(name: String): String =
        if (cwd.endsWith("/")) cwd + name else "$cwd/$name"

    fun refresh(c: FTPClient, path: String) {
        scope.launch {
            busy = true
            try {
                entries = withContext(Dispatchers.IO) { ftpList(c, path) }
                cwd = path
                error = null
            } catch (e: Exception) {
                error = "Liste impossible : ${e.message}"
            }
            busy = false
        }
    }

    if (client == null) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Client FTP", style = MaterialTheme.typography.titleLarge)

            OutlinedTextField(
                value = host,
                onValueChange = { host = it },
                label = { Text("Adresse du serveur (ex : 192.168.1.10)") },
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = secure, onCheckedChange = { secure = it })
                Text("FTPS (TLS chiffré, port 21 ou 990)")
            }

            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            Button(
                onClick = {
                    val h = host.trim()
                    if (h.isEmpty()) {
                        error = "Adresse du serveur requise"
                        return@Button
                    }
                    connecting = true
                    error = null
                    scope.launch {
                        try {
                            val cfg = FtpConfig(h, port.toIntOrNull() ?: 21, user.trim(), pass, secure)
                            val c = ftpConnect(cfg)
                            client = c
                            refresh(c, "/")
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

    val c = client!!
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "${if (secure) "FTPS" else "FTP"} : ${c.remoteAddress.hostAddress}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    cwd,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = { refresh(c, cwd) }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Rafraîchir")
            }
            IconButton(onClick = {
                scope.launch {
                    busy = true
                    withContext(Dispatchers.IO) { runCatching { c.logout(); c.disconnect() } }
                    client = null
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
                    refresh(c, cwd.substringBeforeLast('/', "").ifEmpty { "/" })
                }
            )
        }

        if (busy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        LazyColumn(modifier = Modifier.fillMaxWidth()) {
            items(entries, key = { it.name }) { entry ->
                val remotePath = pathOf(entry.name)
                ListItem(
                    headlineContent = { Text(entry.name, maxLines = 1) },
                    supportingContent = {
                        Text(
                            if (entry.isDir) "Dossier distant"
                            else "${formatRemoteSize(entry.size)} · ${formatRemoteDate(entry.modified)}"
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
                        Row {
                            if (!entry.isDir) {
                                IconButton(onClick = {
                                    scope.launch {
                                        busy = true
                                        try {
                                            val downloads = Environment.getExternalStoragePublicDirectory(
                                                Environment.DIRECTORY_DOWNLOADS
                                            )
                                            downloads.mkdirs()
                                            val dest = uniqueDest(downloads, entry.name)
                                            val ok = withContext(Dispatchers.IO) {
                                                ftpDownload(c, remotePath, dest)
                                            }
                                            Toast.makeText(
                                                context,
                                                if (ok) "Téléchargé : Download/${entry.name}" else "Échec du téléchargement",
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
                            } else {
                                IconButton(onClick = {
                                    scope.launch {
                                        busy = true
                                        val ok = withContext(Dispatchers.IO) { ftpMkdir(c, remotePath) }
                                        Toast.makeText(
                                            context,
                                            if (ok) "Dossier créé" else "Création impossible",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        busy = false
                                        refresh(c, cwd)
                                    }
                                }) {
                                    Icon(Icons.Filled.CreateNewFolder, contentDescription = "Créer ici (même nom)")
                                }
                            }
                            var confirmDel by remember { mutableStateOf(false) }
                            if (confirmDel) {
                                androidx.compose.material3.AlertDialog(
                                    onDismissRequest = { confirmDel = false },
                                    title = { Text("Supprimer sur le serveur ?") },
                                    text = { Text("Cet Ã©lÃ©ment sera supprimÃ© dÃ©finitivement.") },
                                    confirmButton = {
                                        androidx.compose.material3.TextButton(onClick = {
                                            confirmDel = false
                                            scope.launch {
                                    busy = true
                                    val ok = withContext(Dispatchers.IO) { ftpDelete(c, remotePath, entry.isDir) }
                                    Toast.makeText(
                                        context,
                                        if (ok) "Supprimé sur le serveur" else "Suppression impossible",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    busy = false
                                    refresh(c, cwd)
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
                        }
                    },
                    modifier = Modifier.clickable {
                        if (entry.isDir) refresh(c, remotePath)
                    }
                )
            }
        }
    }
}
