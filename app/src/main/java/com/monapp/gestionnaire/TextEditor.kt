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

private const val MAX_TEXT_BYTES = 200_000

private data class TextLoad(val text: String, val complete: Boolean)

// "complete" est vrai seulement si tout le fichier a été lu sans perte.
private fun loadText(file: File): TextLoad = try {
    val buffer = ByteArray(MAX_TEXT_BYTES + 1)
    var total = 0
    file.inputStream().use { input ->
        while (total < buffer.size) {
            val n = input.read(buffer, total, buffer.size - total)
            if (n < 0) break
            total += n
        }
    }
    if (total > MAX_TEXT_BYTES) {
        val start = String(buffer, 0, MAX_TEXT_BYTES, Charsets.UTF_8)
        TextLoad("$start\n\n...(fichier trop grand : lecture seule)", false)
    } else {
        val text = String(buffer, 0, total, Charsets.UTF_8)
        // Un fichier qui n'est pas en UTF-8 serait abîmé à l'enregistrement.
        val lossless = text.toByteArray(Charsets.UTF_8).contentEquals(buffer.copyOf(total))
        TextLoad(text, lossless)
    }
} catch (_: Exception) {
    TextLoad("Impossible de lire ce fichier en mode texte.", false)
}

@Composable
fun TextEditor(file: File, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val writable = remember(file.absolutePath) { isEditableSharedTextFile(file) }
    var complete by remember(file.absolutePath) { mutableStateOf(false) }
    val canEdit = writable && complete

    var content by remember(file.absolutePath) { mutableStateOf("Chargement...") }
    var loading by remember(file.absolutePath) { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var dirty by remember { mutableStateOf(false) }

    LaunchedEffect(file.absolutePath) {
        loading = true
        val result = withContext(Dispatchers.IO) { loadText(file) }
        content = result.text
        complete = result.complete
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
