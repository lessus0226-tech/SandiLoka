package com.sandiloka.ui

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.sandiloka.security.PrivateVaultManager
import com.sandiloka.security.PinUnlockResult
import com.sandiloka.security.UmumKeystoreManager
import uniffi.sandiloka_core.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.setHideOverlayWindows(true)
        }

        val lowRam = UmumKeystoreManager.isLowRamDevice(this)
        var initError: String? = null
        try {
            UmumKeystoreManager.unlockOrInitUmumVault(this)
        } catch (t: Throwable) {
            initError = "${t.javaClass.simpleName}: ${t.message}"
        }

        setContent {
            SandiLokaRoot(
                activity = this,
                lowRam = lowRam,
                initError = initError,
                onFlagSecureChange = { enabled ->
                    if (enabled) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }
            )
        }
    }
}

private enum class ScreenMode {
    LIST, READ, EDIT
}

private enum class EditorTab {
    CODE, PREVIEW
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SandiLokaRoot(
    activity: FragmentActivity,
    lowRam: Boolean,
    initError: String?,
    onFlagSecureChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboardManager.current

    var activeSpace by remember { mutableStateOf(SpaceKind.UMUM) }
    var privasiConfigured by remember { mutableStateOf(PrivateVaultManager.isPrivasiConfigured(context)) }
    var privasiUnlocked by remember { mutableStateOf(isVaultOpen(SpaceKind.PRIVASI)) }
    var showPrivasiOnboarding by remember { mutableStateOf(false) }
    var onboardingSeedBlocks by remember { mutableStateOf<List<String>>(emptyList()) }
    var authError by remember { mutableStateOf<String?>(null) }

    var screenMode by remember { mutableStateOf(ScreenMode.LIST) }
    var editorTab by remember { mutableStateOf(EditorTab.CODE) }

    var notes by remember { mutableStateOf<List<NoteSummaryDto>>(emptyList()) }
    var categories by remember { mutableStateOf<List<CategoryInfo>>(emptyList()) }
    var selectedCategoryId by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var activeNote by remember { mutableStateOf<NoteDetailDto?>(null) }

    // Editor state
    var editingNoteId by remember { mutableStateOf<String?>(null) }
    var editorTitle by remember { mutableStateOf("") }
    var editorBodyTf by remember { mutableStateOf(TextFieldValue("")) }
    var editorCategoryIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var editorDirty by remember { mutableStateOf(false) }

    var showEmptyConfirmDialog by remember { mutableStateOf(false) }
    var showCategoryDialog by remember { mutableStateOf(false) }
    var showEnrollBioDialog by remember { mutableStateOf(false) }
    var showCopyToUmumDialog by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(initError) }

    val secureNeeded = activeSpace == SpaceKind.PRIVASI || showPrivasiOnboarding
    LaunchedEffect(secureNeeded) {
        onFlagSecureChange(secureNeeded)
    }

    val colorScheme = remember(activeSpace) {
        if (activeSpace == SpaceKind.PRIVASI) {
            darkColorScheme(
                primary = Color(0xFF34D399),
                secondary = Color(0xFF10B981),
                background = Color(0xFF0A0F0D),
                surface = Color(0xFF111916),
                surfaceVariant = Color(0xFF1B2823)
            )
        } else {
            lightColorScheme(
                primary = Color(0xFF2E5A88),
                secondary = Color(0xFF4B7BEC),
                background = Color(0xFFFAF7F0),
                surface = Color(0xFFFAF7F0),
                surfaceVariant = Color(0xFFF0ECE1)
            )
        }
    }

    fun refreshList() {
        if (activeSpace == SpaceKind.PRIVASI && !privasiUnlocked) return
        try {
            categories = listCategories(activeSpace)
            notes = listNotes(
                space = activeSpace,
                categoryId = selectedCategoryId,
                query = searchQuery.takeIf { it.isNotBlank() }
            )
        } catch (t: Throwable) {
            statusMessage = "Gagal memuat: ${t.message}"
        }
    }

    fun performAutoSaveIfNeeded() {
        if (screenMode != ScreenMode.EDIT || !editorDirty) return
        if (activeSpace == SpaceKind.PRIVASI && !privasiUnlocked) return
        val hasContent = editorTitle.isNotBlank() || editorBodyTf.text.isNotBlank()
        if (!hasContent) return
        try {
            val saved = saveNote(
                space = activeSpace,
                id = editingNoteId,
                title = editorTitle.ifBlank { "Tanpa Judul" },
                bodyMd = editorBodyTf.text,
                categoryIds = editorCategoryIds.toList()
            )
            editingNoteId = saved.id
            activeNote = saved
            editorDirty = false
        } catch (_: Throwable) {
        }
    }

    fun lockPrivasiNow(instantLockdown: Boolean) {
        if (activeSpace == SpaceKind.PRIVASI) {
            performAutoSaveIfNeeded()
        }
        PrivateVaultManager.lockPrivasi(instantLockdown)
        privasiUnlocked = false
        if (activeSpace == SpaceKind.PRIVASI) {
            activeNote = null
            notes = emptyList()
            screenMode = ScreenMode.LIST
        }
    }

    // Auto-save onStop + Auto-lock Ruang Privasi saat ke latar belakang / layar mati
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                performAutoSaveIfNeeded()
                if (privasiUnlocked) {
                    lockPrivasiNow(instantLockdown = false)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        val screenOffReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                    performAutoSaveIfNeeded()
                    if (privasiUnlocked) {
                        lockPrivasiNow(instantLockdown = false)
                    }
                }
            }
        }
        context.registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            try {
                context.unregisterReceiver(screenOffReceiver)
            } catch (_: Throwable) {
            }
        }
    }

    LaunchedEffect(activeSpace, privasiUnlocked, selectedCategoryId, searchQuery) {
        if (initError == null && (activeSpace == SpaceKind.UMUM || privasiUnlocked)) {
            refreshList()
        }
    }

    fun handleEditorExit() {
        val isEmpty = editorTitle.isBlank() && editorBodyTf.text.isBlank()
        if (isEmpty) {
            if (editingNoteId != null) {
                showEmptyConfirmDialog = true
            } else {
                editorDirty = false
                screenMode = ScreenMode.LIST
            }
        } else {
            val saved = saveNote(
                space = activeSpace,
                id = editingNoteId,
                title = editorTitle.ifBlank { "Tanpa Judul" },
                bodyMd = editorBodyTf.text,
                categoryIds = editorCategoryIds.toList()
            )
            activeNote = saved
            editorDirty = false
            refreshList()
            screenMode = ScreenMode.READ
        }
    }

    BackHandler(enabled = screenMode != ScreenMode.LIST || showPrivasiOnboarding) {
        when {
            showPrivasiOnboarding -> showPrivasiOnboarding = false
            screenMode == ScreenMode.EDIT -> handleEditorExit()
            screenMode == ScreenMode.READ -> {
                activeNote = null
                screenMode = ScreenMode.LIST
            }
        }
    }

    MaterialTheme(colorScheme = colorScheme) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                if (activeSpace == SpaceKind.PRIVASI) "SandiLoka • Privasi" else "SandiLoka • Umum",
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (lowRam) "Profil Hemat RAM" else "Standar",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        if (screenMode == ScreenMode.LIST && !showPrivasiOnboarding) {
                            TextButton(
                                onClick = {
                                    activeSpace = SpaceKind.UMUM
                                    authError = null
                                }
                            ) {
                                Text(
                                    "Umum",
                                    fontWeight = if (activeSpace == SpaceKind.UMUM) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                            TextButton(
                                onClick = {
                                    if (!privasiConfigured) {
                                        onboardingSeedBlocks = generateRecoverySeedBlocks()
                                        showPrivasiOnboarding = true
                                    } else {
                                        activeSpace = SpaceKind.PRIVASI
                                        authError = null
                                    }
                                }
                            ) {
                                Text(
                                    "Privasi",
                                    fontWeight = if (activeSpace == SpaceKind.PRIVASI) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }

                        if (activeSpace == SpaceKind.PRIVASI && privasiUnlocked) {
                            TextButton(onClick = {
                                lockPrivasiNow(instantLockdown = true)
                                statusMessage = "Instant Lock aktif"
                            }) {
                                Text("Kunci")
                            }
                        }
                    }
                )
            },
            floatingActionButton = {
                if (screenMode == ScreenMode.LIST && !showPrivasiOnboarding &&
                    (activeSpace == SpaceKind.UMUM || privasiUnlocked)
                ) {
                    FloatingActionButton(onClick = {
                        editingNoteId = null
                        editorTitle = ""
                        editorBodyTf = TextFieldValue("")
                        editorCategoryIds = selectedCategoryId?.let { setOf(it) } ?: emptySet()
                        editorDirty = false
                        editorTab = EditorTab.CODE
                        screenMode = ScreenMode.EDIT
                    }) {
                        Text("+ Baru", modifier = Modifier.padding(horizontal = 12.dp))
                    }
                }
            }
        ) { innerPadding ->
            Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                if (showPrivasiOnboarding) {
                    PrivateOnboardingScreen(
                        seedBlocks = onboardingSeedBlocks,
                        hwStatus = remember { PrivateVaultManager.checkHardwareKeystore(context) },
                        onCompleteSetup = { pinChars ->
                            PrivateVaultManager.setupPrivasiWithSeed(context, onboardingSeedBlocks, pinChars)
                            onboardingSeedBlocks = emptyList()
                            privasiConfigured = true
                            privasiUnlocked = true
                            showPrivasiOnboarding = false
                            activeSpace = SpaceKind.PRIVASI
                            statusMessage = "Ruang Privasi siap digunakan"
                            refreshList()
                        },
                        onCancel = {
                            onboardingSeedBlocks = emptyList()
                            showPrivasiOnboarding = false
                        }
                    )
                } else if (activeSpace == SpaceKind.PRIVASI && !privasiUnlocked) {
                    val hw = remember { PrivateVaultManager.checkHardwareKeystore(context) }
                    PrivateUnlockScreen(
                        isHardwareBacked = hw.isHardwareBacked,
                        biometricAvailable = PrivateVaultManager.isBiometricEnrolled(context) &&
                            PrivateVaultManager.canUseBiometricStrong(context),
                        biometricLockedDown = PrivateVaultManager.isBiometricLockedDown,
                        initialCooldownSeconds = PrivateVaultManager.getCooldownRemainingSeconds(context),
                        errorMessage = authError,
                        onUnlockPin = { pinChars ->
                            when (val res = PrivateVaultManager.unlockWithPin(context, pinChars)) {
                                is PinUnlockResult.Success -> {
                                    authError = null
                                    privasiUnlocked = true
                                    refreshList()
                                }
                                is PinUnlockResult.Cooldown -> {
                                    authError = "Tunggu ${res.remainingSeconds} detik"
                                }
                                is PinUnlockResult.Failed -> {
                                    authError = if (res.cooldownSeconds > 0) {
                                        "PIN salah (${res.attempts}x). Cooldown ${res.cooldownSeconds} detik."
                                    } else {
                                        "PIN salah (${res.attempts}x)"
                                    }
                                }
                                is PinUnlockResult.Error -> {
                                    authError = res.message
                                }
                            }
                        },
                        onUnlockBiometric = {
                            PrivateVaultManager.unlockWithBiometric(
                                activity = activity,
                                onSuccess = {
                                    authError = null
                                    privasiUnlocked = true
                                    refreshList()
                                },
                                onFallbackToPin = { msg -> authError = msg }
                            )
                        },
                        onRecoverWithSeed = { blocks, newPin ->
                            try {
                                PrivateVaultManager.recoverAndResetPinWithSeed(context, blocks, newPin)
                                authError = null
                                privasiUnlocked = true
                                statusMessage = "PIN berhasil direset dari Master Seed"
                                refreshList()
                            } catch (t: Throwable) {
                                authError = "Seed tidak valid: ${t.message}"
                            }
                        }
                    )
                } else {
                    when (screenMode) {
                        ScreenMode.LIST -> {
                            NoteListScreen(
                                activeSpace = activeSpace,
                                notes = notes,
                                categories = categories,
                                selectedCategoryId = selectedCategoryId,
                                searchQuery = searchQuery,
                                lowRam = lowRam,
                                biometricEnrollNeeded = activeSpace == SpaceKind.PRIVASI &&
                                    !PrivateVaultManager.isBiometricEnrolled(context) &&
                                    PrivateVaultManager.canUseBiometricStrong(context),
                                onEnrollBiometric = { showEnrollBioDialog = true },
                                onSearchChange = { searchQuery = it },
                                onSelectCategory = { selectedCategoryId = it },
                                onOpenCategoryManager = { showCategoryDialog = true },
                                onOpenNote = { noteId ->
                                    activeNote = getNote(activeSpace, noteId)
                                    screenMode = ScreenMode.READ
                                }
                            )
                        }

                        ScreenMode.READ -> {
                            val note = activeNote
                            if (note == null) {
                                screenMode = ScreenMode.LIST
                            } else {
                                val blocks = remember(note.bodyMd) { parseMarkdownBlocks(note.bodyMd) }
                                NoteReadScreen(
                                    activeSpace = activeSpace,
                                    note = note,
                                    blocks = blocks,
                                    lowRam = lowRam,
                                    onBack = {
                                        activeNote = null
                                        screenMode = ScreenMode.LIST
                                    },
                                    onEdit = {
                                        editingNoteId = note.id
                                        editorTitle = note.title
                                        editorBodyTf = TextFieldValue(note.bodyMd)
                                        editorCategoryIds = note.categories.map { it.catId }.toSet()
                                        editorDirty = false
                                        editorTab = EditorTab.CODE
                                        screenMode = ScreenMode.EDIT
                                    },
                                    onDelete = {
                                        deleteNote(activeSpace, note.id)
                                        activeNote = null
                                        refreshList()
                                        screenMode = ScreenMode.LIST
                                    },
                                    onMoveOrCopy = {
                                        if (activeSpace == SpaceKind.UMUM) {
                                            if (!privasiConfigured) {
                                                statusMessage = "Aktifkan Ruang Privasi terlebih dahulu"
                                            } else if (!privasiUnlocked) {
                                                statusMessage = "Buka Ruang Privasi dulu sebelum memindahkan catatan"
                                            } else {
                                                moveNoteUmumToPrivasi(note.id)
                                                activeNote = null
                                                refreshList()
                                                screenMode = ScreenMode.LIST
                                                statusMessage = "Catatan dipindahkan ke Ruang Privasi"
                                            }
                                        } else {
                                            showCopyToUmumDialog = true
                                        }
                                    },
                                    onToggleTask = { taskIdx ->
                                        val updated = toggleChecklistItem(activeSpace, note.id, taskIdx.toUInt(), note.contentHash)
                                        activeNote = updated
                                        refreshList()
                                    },
                                    onCopyCode = { code ->
                                        clipboard.setText(AnnotatedString(code))
                                        if (activeSpace == SpaceKind.PRIVASI) {
                                            scheduleClipboardAutoClear(context)
                                            statusMessage = "Kode disalin (auto-clear 45 detik)"
                                        } else {
                                            statusMessage = "Blok kode disalin"
                                        }
                                    }
                                )
                            }
                        }

                        ScreenMode.EDIT -> {
                            NoteEditScreen(
                                title = editorTitle,
                                onTitleChange = { editorTitle = it; editorDirty = true },
                                bodyTf = editorBodyTf,
                                onBodyChange = { editorBodyTf = it; editorDirty = true },
                                editorTab = editorTab,
                                onTabChange = { editorTab = it },
                                categories = categories,
                                selectedCategoryIds = editorCategoryIds,
                                lowRam = lowRam,
                                onToggleCategory = { catId ->
                                    editorCategoryIds = if (catId in editorCategoryIds) {
                                        editorCategoryIds - catId
                                    } else {
                                        editorCategoryIds + catId
                                    }
                                    editorDirty = true
                                },
                                onOpenCategoryManager = { showCategoryDialog = true },
                                onPasteAi = {
                                    val pasted = clipboard.getText()?.text
                                    if (!pasted.isNullOrBlank()) {
                                        val cur = editorBodyTf.text
                                        val next = if (cur.isBlank()) pasted else "$cur\n\n$pasted"
                                        editorBodyTf = TextFieldValue(next)
                                        editorDirty = true
                                        statusMessage = "Teks AI ditempel"
                                    } else {
                                        statusMessage = "Clipboard kosong"
                                    }
                                },
                                onSave = { handleEditorExit() },
                                onCancel = { handleEditorExit() }
                            )
                        }
                    }
                }

                statusMessage?.let { msg ->
                    Snackbar(
                        modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
                        action = { TextButton(onClick = { statusMessage = null }) { Text("OK") } }
                    ) {
                        Text(msg)
                    }
                }
            }
        }

        if (showEmptyConfirmDialog) {
            EmptyNoteConfirmDialog(
                onConfirmSaveEmpty = {
                    showEmptyConfirmDialog = false
                    val saved = saveNote(
                        space = activeSpace,
                        id = editingNoteId,
                        title = "Tanpa Judul",
                        bodyMd = "",
                        categoryIds = editorCategoryIds.toList()
                    )
                    activeNote = saved
                    editorDirty = false
                    refreshList()
                    screenMode = ScreenMode.READ
                },
                onConfirmDelete = {
                    showEmptyConfirmDialog = false
                    editingNoteId?.let { deleteNote(activeSpace, it) }
                    activeNote = null
                    editorDirty = false
                    refreshList()
                    screenMode = ScreenMode.LIST
                },
                onDismiss = { showEmptyConfirmDialog = false }
            )
        }

        if (showCategoryDialog) {
            CategoryManagerDialog(
                categories = categories,
                onCreate = { name ->
                    if (name.isNotBlank()) {
                        val created = createCategory(activeSpace, name.trim(), null)
                        categories = listCategories(activeSpace)
                        if (screenMode == ScreenMode.EDIT) {
                            editorCategoryIds = editorCategoryIds + created.catId
                            editorDirty = true
                        }
                    }
                },
                onDelete = { catId ->
                    deleteCategory(activeSpace, catId)
                    if (selectedCategoryId == catId) selectedCategoryId = null
                    editorCategoryIds = editorCategoryIds - catId
                    refreshList()
                },
                onDismiss = { showCategoryDialog = false }
            )
        }

        if (showEnrollBioDialog) {
            val enrollPin = remember { mutableStateListOf<Char>() }
            AlertDialog(
                onDismissRequest = { enrollPin.clear(); showEnrollBioDialog = false },
                title = { Text("Aktifkan Sidik Jari") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Masukkan PIN Ruang Privasi Anda untuk mengikat kunci biometrik:", style = MaterialTheme.typography.bodySmall)
                        InternalPinKeypad(
                            pinLength = enrollPin.size,
                            onDigit = { enrollPin.add(it) },
                            onBackspace = { if (enrollPin.isNotEmpty()) enrollPin.removeAt(enrollPin.lastIndex) },
                            onSubmit = {
                                val arr = CharArray(enrollPin.size) { i -> enrollPin[i] }
                                enrollPin.clear()
                                showEnrollBioDialog = false
                                PrivateVaultManager.enrollBiometricWithPin(
                                    activity = activity,
                                    pinChars = arr,
                                    onSuccess = { statusMessage = "Sidik jari Ruang Privasi aktif" },
                                    onError = { err -> statusMessage = err }
                                )
                            }
                        )
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { enrollPin.clear(); showEnrollBioDialog = false }) { Text("Batal") }
                }
            )
        }

        if (showCopyToUmumDialog && activeNote != null) {
            var stripSecrets by remember { mutableStateOf(true) }
            AlertDialog(
                onDismissRequest = { showCopyToUmumDialog = false },
                title = { Text("Salin Bersih ke Ruang Umum") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Riwayat revisi tidak akan dibawa. Catatan asli di Ruang Privasi tetap aman kecuali Anda menghapusnya secara manual.", style = MaterialTheme.typography.bodySmall)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = stripSecrets, onCheckedChange = { stripSecrets = it })
                            Text("Buang blok :::secret & ||rahasia||", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        val n = activeNote!!
                        copyNotePrivasiToUmum(n.id, stripSecrets)
                        activeNote = getNote(SpaceKind.PRIVASI, n.id)
                        showCopyToUmumDialog = false
                        statusMessage = "Disalin bersih ke Ruang Umum"
                    }) { Text("Salin ke Umum") }
                },
                dismissButton = {
                    TextButton(onClick = { showCopyToUmumDialog = false }) { Text("Batal") }
                }
            )
        }
    }
}

private fun scheduleClipboardAutoClear(context: Context) {
    Handler(Looper.getMainLooper()).postDelayed({
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                cm.clearPrimaryClip()
            } else {
                cm.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        } catch (_: Throwable) {
        }
    }, 45_000L)
}

@Composable
private fun NoteListScreen(
    activeSpace: SpaceKind,
    notes: List<NoteSummaryDto>,
    categories: List<CategoryInfo>,
    selectedCategoryId: String?,
    searchQuery: String,
    lowRam: Boolean,
    biometricEnrollNeeded: Boolean,
    onEnrollBiometric: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSelectCategory: (String?) -> Unit,
    onOpenCategoryManager: () -> Unit,
    onOpenNote: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        if (biometricEnrollNeeded) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp).fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Sidik jari belum aktif di Ruang Privasi", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onEnrollBiometric) { Text("Aktifkan") }
                }
            }
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            label = {
                Text(if (activeSpace == SpaceKind.PRIVASI) "Cari di Ruang Privasi..." else "Cari catatan Umum...")
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
        )

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = selectedCategoryId == null,
                onClick = { onSelectCategory(null) },
                label = { Text("Semua") }
            )
            categories.forEach { cat ->
                FilterChip(
                    selected = selectedCategoryId == cat.catId,
                    onClick = { onSelectCategory(if (selectedCategoryId == cat.catId) null else cat.catId) },
                    label = { Text(cat.name) }
                )
            }
            OutlinedButton(onClick = onOpenCategoryManager, contentPadding = PaddingValues(horizontal = 10.dp)) {
                Text("+ Kategori")
            }
        }

        Spacer(Modifier.height(8.dp))

        if (notes.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "Belum ada catatan di ruang ini.\nKetuk \"+ Baru\" untuk menulis atau menempel output AI.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 84.dp)
            ) {
                items(notes, key = { it.id }) { item ->
                    val border = if (lowRam) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null
                    Card(
                        onClick = { onOpenNote(item.id) },
                        border = border,
                        elevation = CardDefaults.cardElevation(defaultElevation = if (lowRam) 0.dp else 2.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            if (item.preview.isNotBlank()) {
                                Text(
                                    item.preview,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    item.categories.joinToString(" • ") { it.name },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    formatUnixTime(item.updatedAt),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NoteReadScreen(
    activeSpace: SpaceKind,
    note: NoteDetailDto,
    blocks: List<NativeBlockDto>,
    lowRam: Boolean,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onMoveOrCopy: () -> Unit,
    onToggleTask: (Int) -> Unit,
    onCopyCode: (String) -> Unit
) {
    var confirmDelete by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onBack) { Text("← Daftar") }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = onMoveOrCopy) {
                    Text(if (activeSpace == SpaceKind.UMUM) "→ Privasi" else "Salin→Umum")
                }
                TextButton(onClick = onEdit) { Text("Edit") }
                TextButton(onClick = { confirmDelete = true }) {
                    Text("Hapus", color = MaterialTheme.colorScheme.error)
                }
            }
        }

        if (note.copiedToUmumAt != null && activeSpace == SpaceKind.PRIVASI) {
            Text(
                "Catatan ini pernah disalin bersih ke Ruang Umum",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        Text(note.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        if (note.categories.isNotEmpty()) {
            Text(
                note.categories.joinToString("  •  ") { "#${it.name}" },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
            )
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        MarkdownBlocksList(
            blocks = blocks,
            lowRam = lowRam,
            onToggleTask = onToggleTask,
            onCopyCode = onCopyCode,
            modifier = Modifier.fillMaxSize()
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Yakin Hapus Catatan?") },
            text = { Text("Catatan \"${note.title}\" akan dihapus.") },
            confirmButton = {
                Button(
                    onClick = { confirmDelete = false; onDelete() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Ya, Hapus") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Batal") }
            }
        )
    }
}

@Composable
private fun MarkdownBlocksList(
    blocks: List<NativeBlockDto>,
    lowRam: Boolean,
    onToggleTask: ((Int) -> Unit)?,
    onCopyCode: ((String) -> Unit)?,
    modifier: Modifier = Modifier
) {
    SelectionContainer(modifier = modifier) {
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            items(blocks) { block ->
                when (block.kind) {
                    BlockKind.HEADING -> {
                        val style = when (block.level.toInt()) {
                            1 -> MaterialTheme.typography.titleLarge
                            2 -> MaterialTheme.typography.titleMedium
                            else -> MaterialTheme.typography.titleSmall
                        }
                        Text(block.text, style = style, fontWeight = FontWeight.Bold)
                    }
                    BlockKind.PARAGRAPH -> Text(block.text, style = MaterialTheme.typography.bodyLarge)
                    BlockKind.QUOTE -> {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(block.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(10.dp))
                        }
                    }
                    BlockKind.BULLET_ITEM -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("•", fontWeight = FontWeight.Bold)
                            Text(block.text, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    BlockKind.TASK_ITEM -> {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Checkbox(
                                checked = block.checked,
                                enabled = onToggleTask != null && block.taskIndex >= 0,
                                onCheckedChange = {
                                    if (onToggleTask != null && block.taskIndex >= 0) {
                                        onToggleTask(block.taskIndex)
                                    }
                                }
                            )
                            Text(block.text, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    BlockKind.CODE_BLOCK -> {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = if (lowRam) BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(block.extra.ifBlank { "kode" }, style = MaterialTheme.typography.labelSmall)
                                    if (onCopyCode != null) {
                                        TextButton(onClick = { onCopyCode(block.text) }) { Text("Salin") }
                                    }
                                }
                                Text(
                                    block.text,
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.horizontalScroll(rememberScrollState())
                                )
                            }
                        }
                    }
                    BlockKind.DIVIDER -> HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun NoteEditScreen(
    title: String,
    onTitleChange: (String) -> Unit,
    bodyTf: TextFieldValue,
    onBodyChange: (TextFieldValue) -> Unit,
    editorTab: EditorTab,
    onTabChange: (EditorTab) -> Unit,
    categories: List<CategoryInfo>,
    selectedCategoryIds: Set<String>,
    lowRam: Boolean,
    onToggleCategory: (String) -> Unit,
    onOpenCategoryManager: () -> Unit,
    onPasteAi: () -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onCancel) { Text("← Kembali") }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = editorTab == EditorTab.CODE,
                    onClick = { onTabChange(EditorTab.CODE) },
                    label = { Text("Code .md") }
                )
                FilterChip(
                    selected = editorTab == EditorTab.PREVIEW,
                    onClick = { onTabChange(EditorTab.PREVIEW) },
                    label = { Text("Preview") }
                )
            }
            Button(onClick = onSave) { Text("Simpan") }
        }

        OutlinedTextField(
            value = title,
            onValueChange = onTitleChange,
            label = { Text("Judul Catatan") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            categories.forEach { cat ->
                FilterChip(
                    selected = cat.catId in selectedCategoryIds,
                    onClick = { onToggleCategory(cat.catId) },
                    label = { Text(cat.name) }
                )
            }
            TextButton(onClick = onOpenCategoryManager) { Text("+ Kategori") }
        }

        Spacer(Modifier.height(6.dp))

        if (editorTab == EditorTab.CODE) {
            OutlinedTextField(
                value = bodyTf,
                onValueChange = onBodyChange,
                label = { Text("Isi Catatan (teks biasa atau Markdown)") },
                modifier = Modifier.fillMaxWidth().weight(1f)
            )
            Spacer(Modifier.height(4.dp))
            MarkdownToolbar(
                value = bodyTf,
                onValueChange = onBodyChange,
                onPasteAi = onPasteAi
            )
        } else {
            val previewBlocks = remember(bodyTf.text) { parseMarkdownBlocks(bodyTf.text) }
            if (previewBlocks.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text("Belum ada teks untuk dipratinjau.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                MarkdownBlocksList(
                    blocks = previewBlocks,
                    lowRam = lowRam,
                    onToggleTask = null,
                    onCopyCode = null,
                    modifier = Modifier.fillMaxWidth().weight(1f)
                )
            }
        }
    }
}

@Composable
private fun CategoryManagerDialog(
    categories: List<CategoryInfo>,
    onCreate: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Kelola Kategori") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("Nama kategori baru") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = { onCreate(newName); newName = "" }) { Text("Tambah") }
                }
                HorizontalDivider()
                if (categories.isEmpty()) {
                    Text("Belum ada kategori.", style = MaterialTheme.typography.bodySmall)
                } else {
                    categories.forEach { cat ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(cat.name, style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { onDelete(cat.catId) }) {
                                Text("Hapus", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Tutup") } }
    )
}

private fun formatUnixTime(secs: Long): String {
    if (secs <= 0L) return ""
    val fmt = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())
    return fmt.format(Date(secs * 1000L))
}
