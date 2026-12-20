package com.sandiloka.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

@Composable
fun MarkdownToolbar(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    onPasteAi: () -> Unit
) {
    Surface(
        tonalElevation = 3.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ToolbarChip("H1") { onValueChange(insertLinePrefix(value, "# ")) }
            ToolbarChip("H2") { onValueChange(insertLinePrefix(value, "## ")) }
            ToolbarChip("B") { onValueChange(wrapSelection(value, "**", "**")) }
            ToolbarChip("I") { onValueChange(wrapSelection(value, "*", "*")) }
            ToolbarChip("Checklist") { onValueChange(insertLinePrefix(value, "- [ ] ")) }
            ToolbarChip("Daftar") { onValueChange(insertLinePrefix(value, "- ")) }
            ToolbarChip("Kutipan") { onValueChange(insertLinePrefix(value, "> ")) }
            ToolbarChip("Kode") { onValueChange(wrapSelection(value, "\n```\n", "\n```\n")) }
            ToolbarChip("Sensor") { onValueChange(wrapSelection(value, "||", "||")) }
            FilledTonalButton(
                onClick = onPasteAi,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier.height(34.dp)
            ) {
                Text("Tempel AI", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun ToolbarChip(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        modifier = Modifier.height(34.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

private fun wrapSelection(tf: TextFieldValue, prefix: String, suffix: String): TextFieldValue {
    val text = tf.text
    val start = tf.selection.min.coerceIn(0, text.length)
    val end = tf.selection.max.coerceIn(0, text.length)
    val selected = text.substring(start, end)
    val replacement = "$prefix$selected$suffix"
    val newText = text.replaceRange(start, end, replacement)
    val cursor = if (selected.isEmpty()) start + prefix.length else start + replacement.length
    return TextFieldValue(text = newText, selection = TextRange(cursor))
}

private fun insertLinePrefix(tf: TextFieldValue, prefix: String): TextFieldValue {
    val text = tf.text
    val cursor = tf.selection.start.coerceIn(0, text.length)
    val lineStart = text.lastIndexOf('\n', startIndex = (cursor - 1).coerceAtLeast(0))
        .let { if (it < 0) 0 else it + 1 }
    val newText = text.substring(0, lineStart) + prefix + text.substring(lineStart)
    return TextFieldValue(text = newText, selection = TextRange(cursor + prefix.length))
}

@Composable
fun EmptyNoteConfirmDialog(
    onConfirmSaveEmpty: () -> Unit,
    onConfirmDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    var pendingSecondConfirm by remember { mutableStateOf<String?>(null) }

    when (pendingSecondConfirm) {
        "SAVE" -> {
            AlertDialog(
                onDismissRequest = { pendingSecondConfirm = null },
                title = { Text("Yakin Simpan Kosong?") },
                text = { Text("Catatan ini akan disimpan dalam keadaan tanpa judul dan tanpa isi.") },
                confirmButton = {
                    Button(onClick = {
                        pendingSecondConfirm = null
                        onConfirmSaveEmpty()
                    }) { Text("Ya, Simpan") }
                },
                dismissButton = {
                    TextButton(onClick = { pendingSecondConfirm = null }) { Text("Kembali") }
                }
            )
        }
        "DELETE" -> {
            AlertDialog(
                onDismissRequest = { pendingSecondConfirm = null },
                title = { Text("Yakin Hapus Catatan?") },
                text = { Text("Catatan ini akan dihapus dari database ruang aktif.") },
                confirmButton = {
                    Button(
                        onClick = {
                            pendingSecondConfirm = null
                            onConfirmDelete()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    ) { Text("Ya, Hapus") }
                },
                dismissButton = {
                    TextButton(onClick = { pendingSecondConfirm = null }) { Text("Kembali") }
                }
            )
        }
        null -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Catatan Kosong") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Judul dan isi catatan ini kosong. Pilih tindakan:")
                        Button(
                            onClick = { pendingSecondConfirm = "SAVE" },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("SIMPAN (Sebagai Kosong)")
                        }
                        Button(
                            onClick = { pendingSecondConfirm = "DELETE" },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("HAPUS CATATAN")
                        }
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Batal (Kembali Edit)")
                        }
                    }
                },
                confirmButton = {}
            )
        }
    }
}
