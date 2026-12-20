package com.sandiloka.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sandiloka.security.UmumKeystoreManager
import uniffi.sandiloka_core.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class ScreenMode {
    LIST,
    READ_NATIVE,
    EDIT_NATIVE
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Anti-Tapjacking API 31+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.setHideOverlayWindows(true)
        }

        val lowRamProfile = UmumKeystoreManager.isLowRamDevice(this)
        var initError: String? = null
        try {
            UmumKeystoreManager.unlockOrInitUmumVault(this)
        } catch (t: Throwable) {
            initError = "${t.javaClass.simpleName}: ${t.message}"
        }

        setContent {
            SandiLokaTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    if (initError != null) {
                        Box(
                            modifier = Modifier.fillMaxSize().padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "Gagal membuka Ruang Umum:\n$initError",
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    } else {
                        SandiLokaApp(lowRamProfile = lowRamProfile)
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            closeUmumVault()
        }
        super.onDestroy()
    }
}

@Composable
private fun SandiLokaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) {
        darkColorScheme(
            background = Color(0xFF0E1116),
            surface = Color(0xFF161B22),
            primary = Color(0xFF60A5FA),
            secondary = Color(0xFF34D399)
        )
    } else {
        lightColorScheme(
            background = Color(0xFFFAF8F5), // Warm Paper
            surface = Color(0xFFFFFFFF),
            primary = Color(0xFF1D4ED8),
            secondary = Color(0xFF059669)
        )
    }
    MaterialTheme(colorScheme = colors, content = content)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SandiLokaApp(lowRamProfile: Boolean) {
    val context = LocalContext.current
    var screenMode by remember { mutableStateOf(ScreenMode.LIST) }

    var notes by remember { mutableStateOf<List<NoteSummaryDto>>(emptyList()) }
    var categories by remember { mutableStateOf<List<CategoryInfo>>(emptyList()) }
    var selectedCategoryId by remember { mutableStateOf<String?>(null) }
    var searchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    var activeNote by remember { mutableStateOf<NoteDetailDto?>(null) }
    var editorTitle by remember { mutableStateOf("") }
    var editorBody by remember { mutableStateOf("") }
    var editorCategoryIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    var showNewCategoryDialog by remember { mutableStateOf(false) }
    var showVaultInfoDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    fun refreshList() {
        notes = listNotes(selectedCategoryId, searchQuery.ifBlank { null })
        categories = listCategories()
    }

    LaunchedEffect(selectedCategoryId, searchQuery) {
        refreshList()
    }

    BackHandler(enabled = screenMode != ScreenMode.LIST) {
        when (screenMode) {
            ScreenMode.EDIT_NATIVE -> {
                screenMode = if (activeNote != null) ScreenMode.READ_NATIVE else ScreenMode.LIST
            }
            ScreenMode.READ_NATIVE -> {
                activeNote = null
                screenMode = ScreenMode.LIST
                refreshList()
            }
            ScreenMode.LIST -> {}
        }
    }

    Scaffold(
        topBar = {
            when (screenMode) {
                ScreenMode.LIST -> TopAppBar(
                    title = {
                        if (searchActive) {
                            TextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("Cari catatan (FTS5)...") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent
                                )
                            )
                        } else {
                            Column {
                                Text("SandiLoka", fontWeight = FontWeight.Bold)
                                Text(
                                    "Ruang Umum • Terenkripsi SQLCipher",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            if (searchActive) {
                                searchActive = false
                                searchQuery = ""
                            } else {
                                searchActive = true
                            }
                        }) {
                            Icon(
                                if (searchActive) Icons.Default.Close else Icons.Default.Search,
                                contentDescription = "Cari"
                            )
                        }
                        IconButton(onClick = { showVaultInfoDialog = true }) {
                            Icon(Icons.Default.Info, contentDescription = "Info Vault")
                        }
                    }
                )

                ScreenMode.READ_NATIVE -> TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = {
                            activeNote = null
                            screenMode = ScreenMode.LIST
                            refreshList()
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali")
                        }
                    },
                    title = {
                        Text(
                            activeNote?.title ?: "",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    actions = {
                        IconButton(onClick = {
                            activeNote?.let { n ->
                                editorTitle = n.title
                                editorBody = n.bodyMd
                                editorCategoryIds = n.categories.map { it.catId }.toSet()
                                screenMode = ScreenMode.EDIT_NATIVE
                            }
                        }) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit")
                        }
                        IconButton(onClick = { showDeleteConfirm = true }) {
                            Icon(Icons.Default.Delete, contentDescription = "Hapus")
                        }
                    }
                )

                ScreenMode.EDIT_NATIVE -> TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = {
                            screenMode = if (activeNote != null) ScreenMode.READ_NATIVE else ScreenMode.LIST
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "Batal")
                        }
                    },
                    title = {
                        Text(if (activeNote == null) "Catatan Baru" else "Edit Catatan")
                    },
                    actions = {
                        TextButton(onClick = {
                            val pasted = readClipboardText(context)
                            if (!pasted.isNullOrBlank()) {
                                editorBody = if (editorBody.isBlank()) pasted else "$editorBody\n\n$pasted"
                                statusMessage = "Teks ditempel ke editor"
                            } else {
                                statusMessage = "Clipboard kosong"
                            }
                        }) {
                            Text("Tempel AI")
                        }
                        IconButton(onClick = {
                            val saved = saveNote(
                                id = activeNote?.id,
                                title = editorTitle.ifBlank { "Tanpa Judul" },
                                bodyMd = editorBody,
                                categoryIds = editorCategoryIds.toList()
                            )
                            activeNote = saved
                            refreshList()
                            screenMode = ScreenMode.READ_NATIVE
                        }) {
                            Icon(Icons.Default.Check, contentDescription = "Simpan")
                        }
                    }
                )
            }
        },
        floatingActionButton = {
            if (screenMode == ScreenMode.LIST) {
                FloatingActionButton(onClick = {
                    activeNote = null
                    editorTitle = ""
                    editorBody = ""
                    editorCategoryIds = selectedCategoryId?.let { setOf(it) } ?: emptySet()
                    screenMode = ScreenMode.EDIT_NATIVE
                }) {
                    Icon(Icons.Default.Add, contentDescription = "Buat Catatan")
                }
            }
        },
        snackbarHost = {
            statusMessage?.let { msg ->
                LaunchedEffect(msg) {
                    kotlinx.coroutines.delay(2000)
                    statusMessage = null
                }
                Snackbar(modifier = Modifier.padding(12.dp)) { Text(msg) }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when (screenMode) {
                ScreenMode.LIST -> NotesListView(
                    notes = notes,
                    categories = categories,
                    selectedCategoryId = selectedCategoryId,
                    lowRamProfile = lowRamProfile,
                    onSelectCategory = { selectedCategoryId = it },
                    onAddCategory = { showNewCategoryDialog = true },
                    onOpenNote = { summary ->
                        activeNote = getNote(summary.id)
                        screenMode = ScreenMode.READ_NATIVE
                    }
                )

                ScreenMode.READ_NATIVE -> activeNote?.let { note ->
                    NativeReaderView(
                        note = note,
                        lowRamProfile = lowRamProfile,
                        onToggleChecklist = { taskIndex ->
                            try {
                                val updated = toggleChecklistItem(
                                    noteId = note.id,
                                    itemIndex = taskIndex.toUInt(),
                                    expectedHash = note.contentHash
                                )
                                activeNote = updated
                            } catch (e: Throwable) {
                                statusMessage = e.message ?: "Gagal mengubah checklist"
                            }
                        },
                        onCopyCode = { code ->
                            copyToClipboard(context, code)
                            statusMessage = "Kode disalin ke clipboard"
                        },
                        onScrollChanged = { idx ->
                            try {
                                updateNoteScroll(note.id, idx.toLong())
                            } catch (_: Throwable) {
                            }
                        }
                    )
                }

                ScreenMode.EDIT_NATIVE -> NativeEditorView(
                    title = editorTitle,
                    onTitleChange = { editorTitle = it },
                    body = editorBody,
                    onBodyChange = { editorBody = it },
                    categories = categories,
                    selectedCategoryIds = editorCategoryIds,
                    onToggleCategory = { catId ->
                        editorCategoryIds = if (catId in editorCategoryIds) {
                            editorCategoryIds - catId
                        } else {
                            editorCategoryIds + catId
                        }
                    },
                    onAddCategory = { showNewCategoryDialog = true }
                )
            }
        }
    }

    if (showNewCategoryDialog) {
        var catName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewCategoryDialog = false },
            title = { Text("Kategori Baru") },
            text = {
                OutlinedTextField(
                    value = catName,
                    onValueChange = { catName = it },
                    label = { Text("Nama kategori") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val clean = catName.trim()
                    if (clean.isNotEmpty()) {
                        val created = createCategory(clean, null)
                        categories = listCategories()
                        if (screenMode == ScreenMode.EDIT_NATIVE) {
                            editorCategoryIds = editorCategoryIds + created.catId
                        }
                    }
                    showNewCategoryDialog = false
                }) { Text("Simpan") }
            },
            dismissButton = {
                TextButton(onClick = { showNewCategoryDialog = false }) { Text("Batal") }
            }
        )
    }

    if (showDeleteConfirm && activeNote != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Hapus Catatan?") },
            text = { Text("Catatan \"${activeNote?.title}\" akan dihapus permanen dari Ruang Umum.") },
            confirmButton = {
                TextButton(onClick = {
                    activeNote?.let { deleteNote(it.id) }
                    activeNote = null
                    showDeleteConfirm = false
                    screenMode = ScreenMode.LIST
                    refreshList()
                    statusMessage = "Catatan dihapus"
                }) { Text("Hapus", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Batal") }
            }
        )
    }

    if (showVaultInfoDialog) {
        val stats = remember { vaultStats() }
        AlertDialog(
            onDismissRequest = { showVaultInfoDialog = false },
            title = { Text("Status Ruang Umum") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Versi Core: ${coreVersion()}", style = MaterialTheme.typography.bodySmall)
                    Text("Total Catatan: ${stats.noteCount}", style = MaterialTheme.typography.bodySmall)
                    Text("Skema DB: v${stats.schemaVersion}", style = MaterialTheme.typography.bodySmall)
                    Text("temp_store: ${if (stats.tempStoreMode == 2) "MEMORY (2)" else stats.tempStoreMode}", style = MaterialTheme.typography.bodySmall)
                    Text("Profil RAM: ${if (lowRamProfile) "Hemat RAM (≤ 3.5 GiB)" else "Standar"}", style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text(
                        "Tahap 1A-1 aktif. Ruang Privasi (PIN/Biometrik/Seed) & Backup .lokavault menyusul di 1A-2 & 1A-3.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showVaultInfoDialog = false }) { Text("Tutup") }
            }
        )
    }
}

@Composable
private fun NotesListView(
    notes: List<NoteSummaryDto>,
    categories: List<CategoryInfo>,
    selectedCategoryId: String?,
    lowRamProfile: Boolean,
    onSelectCategory: (String?) -> Unit,
    onAddCategory: () -> Unit,
    onOpenNote: (NoteSummaryDto) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                FilterChip(
                    selected = selectedCategoryId == null,
                    onClick = { onSelectCategory(null) },
                    label = { Text("Semua") }
                )
            }
            items(categories, key = { it.catId }) { cat ->
                FilterChip(
                    selected = selectedCategoryId == cat.catId,
                    onClick = {
                        onSelectCategory(if (selectedCategoryId == cat.catId) null else cat.catId)
                    },
                    label = { Text(cat.name) }
                )
            }
            item {
                AssistChip(
                    onClick = onAddCategory,
                    label = { Text("+ Kategori") }
                )
            }
        }

        if (notes.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Belum ada catatan di Ruang Umum.\nTekan tombol + untuk mulai menulis atau menempel hasil AI.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(notes, key = { it.id }) { note ->
                    val border = if (lowRamProfile) {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    } else null
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenNote(note) },
                        border = border,
                        elevation = CardDefaults.cardElevation(
                            defaultElevation = if (lowRamProfile) 0.dp else 1.dp
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                note.title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (note.preview.isNotBlank()) {
                                Text(
                                    note.preview,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    formatUnixTime(note.updatedAt),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (note.categories.isNotEmpty()) {
                                    Text(
                                        note.categories.joinToString(" • ") { it.name },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NativeReaderView(
    note: NoteDetailDto,
    lowRamProfile: Boolean,
    onToggleChecklist: (Int) -> Unit,
    onCopyCode: (String) -> Unit,
    onScrollChanged: (Int) -> Unit
) {
    val blocks = remember(note.contentHash) { parseMarkdownBlocks(note.bodyMd) }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = note.scrollPos.toInt().coerceAtLeast(0)
    )

    LaunchedEffect(listState.firstVisibleItemIndex) {
        onScrollChanged(listState.firstVisibleItemIndex)
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (note.categories.isNotEmpty()) {
            item(key = "cats_header") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    note.categories.forEach { cat ->
                        SuggestionChip(onClick = {}, label = { Text(cat.name) })
                    }
                }
            }
        }

        items(blocks.size, key = { idx -> "${note.contentHash}_$idx" }) { idx ->
            val block = blocks[idx]
            when (block.kind) {
                BlockKind.HEADING -> {
                    val size = when (block.level.toInt()) {
                        1 -> 22.sp
                        2 -> 19.sp
                        3 -> 17.sp
                        else -> 15.sp
                    }
                    Text(
                        text = block.text,
                        fontSize = size,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }

                BlockKind.PARAGRAPH -> {
                    Text(
                        text = block.text,
                        style = MaterialTheme.typography.bodyLarge,
                        lineHeight = 24.sp
                    )
                }

                BlockKind.CODE_BLOCK -> {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        border = if (lowRamProfile) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = block.extra.ifBlank { "kode" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(
                                    onClick = { onCopyCode(block.text) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text("Salin", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            Text(
                                text = block.text,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                lineHeight = 19.sp
                            )
                        }
                    }
                }

                BlockKind.QUOTE -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                            .padding(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(20.dp)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = block.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                BlockKind.BULLET_ITEM -> {
                    Row(modifier = Modifier.fillMaxWidth().padding(start = 4.dp)) {
                        Text("•  ", fontWeight = FontWeight.Bold)
                        Text(block.text, style = MaterialTheme.typography.bodyLarge)
                    }
                }

                BlockKind.TASK_ITEM -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleChecklist(block.taskIndex) }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = block.checked,
                            onCheckedChange = { onToggleChecklist(block.taskIndex) }
                        )
                        Text(
                            text = block.text,
                            style = MaterialTheme.typography.bodyLarge,
                            textDecoration = if (block.checked) TextDecoration.LineThrough else null,
                            color = if (block.checked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                BlockKind.DIVIDER -> {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                }
            }
        }
    }
}

@Composable
private fun NativeEditorView(
    title: String,
    onTitleChange: (String) -> Unit,
    body: String,
    onBodyChange: (String) -> Unit,
    categories: List<CategoryInfo>,
    selectedCategoryIds: Set<String>,
    onToggleCategory: (String) -> Unit,
    onAddCategory: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        OutlinedTextField(
            value = title,
            onValueChange = onTitleChange,
            label = { Text("Judul Catatan") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items(categories, key = { it.catId }) { cat ->
                FilterChip(
                    selected = cat.catId in selectedCategoryIds,
                    onClick = { onToggleCategory(cat.catId) },
                    label = { Text(cat.name) }
                )
            }
            item {
                AssistChip(
                    onClick = onAddCategory,
                    label = { Text("+ Kategori") }
                )
            }
        }

        OutlinedTextField(
            value = body,
            onValueChange = onBodyChange,
            label = { Text("Isi Markdown (mendukung checklist - [ ] dan blok kode)") },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
        )
    }
}

private fun readClipboardText(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("sandiloka", text))
}

private fun formatUnixTime(sec: Long): String {
    val sdf = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())
    return sdf.format(Date(sec * 1000L))
}
