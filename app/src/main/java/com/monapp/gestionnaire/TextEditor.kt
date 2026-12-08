package com.monapp.gestionnaire

import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun isEditableSharedTextFile(file: File): Boolean {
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
    val insideShared = targetPath == sharedRoot || targetPath.startsWith("$sharedRoot/")
    return insideShared && file.canWrite()
}

private fun readEditableTextSafe(file: File, maxLines: Int = 2000, maxChars: Int = 200_000): String {
    return try {
        val sb = StringBuilder()
        var lines = 0
        file.bufferedReader().use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null && lines < maxLines && sb.length < maxChars) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
                lines++
            }
        }
        if (sb.length >= maxChars) {
            sb.take(maxChars).toString() + "\n\n...(fichier tronqué)"
        } else {
            sb.toString()
        }
    } catch (_: Exception) {
        "Impossible de lire ce fichier en mode texte."
    }
}

@Composable
fun TextEditor(file: File, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val canEdit = remember(file.absolutePath) { isEditableSharedTextFile(file) }

    var content by remember(file.absolutePath) { mutableStateOf("Chargement...") }
    var loading by remember(file.absolutePath) { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var dirty by remember { mutableStateOf(false) }

    LaunchedEffect(file.absolutePath) {
        loading = true
        content = withContext(Dispatchers.IO) { readEditableTextSafe(file) }
        loading = false
        dirty = false
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Text(
                text = "✏️ ${file.name}${if (canEdit && dirty) " •" else if (!canEdit) " (Lecture seule)" else ""}",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            if (loading) {
                CircularProgressIndicator()
            } else if (canEdit) {
                OutlinedTextField(
                    value = content,
                    onValueChange = {
                        content = it
                        dirty = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 240.dp, max = 400.dp),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
            } else {
                val vScroll = rememberScrollState()
                val hScroll = rememberScrollState()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 200.dp, max = 400.dp)
                        .verticalScroll(vScroll)
                        .horizontalScroll(hScroll)
                ) {
                    Text(
                        text = content,
                        softWrap = false,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                }
            }
        },
        confirmButton = {
            if (canEdit && !loading) {
                TextButton(
                    enabled = !saving,
                    onClick = {
                        saving = true
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                runCatching { file.writeText(content) }.isSuccess
                            }
                            saving = false
                            Toast.makeText(
                                context,
                                if (ok) "Enregistré : ${file.name}" else "Échec de l'enregistrement",
                                Toast.LENGTH_SHORT
                            ).show()
                            if (ok) onClose()
                        }
                    }
                ) {
                    Text("💾 Enregistrer")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onClose) { Text("Fermer") }
        }
    )
}
