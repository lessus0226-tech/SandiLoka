package com.sandiloka.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.sandiloka.security.HardwareKeystoreStatus
import kotlinx.coroutines.delay

@Composable
fun InternalPinKeypad(
    pinLength: Int,
    minLength: Int = 6,
    maxLength: Int = 16,
    enabled: Boolean = true,
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
    onSubmit: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            repeat(maxOf(minLength, pinLength)) { idx ->
                val filled = idx < pinLength
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = if (filled) MaterialTheme.colorScheme.primary else Color.Transparent,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.size(14.dp)
                ) {}
            }
        }
        Text(
            text = "$pinLength / $maxLength digit (min $minLength)",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        val rows = listOf(
            listOf('1', '2', '3'),
            listOf('4', '5', '6'),
            listOf('7', '8', '9')
        )
        rows.forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.widthIn(max = 280.dp).fillMaxWidth()
            ) {
                row.forEach { digit ->
                    OutlinedButton(
                        onClick = { if (pinLength < maxLength) onDigit(digit) },
                        enabled = enabled,
                        modifier = Modifier.weight(1f).height(52.dp)
                    ) {
                        Text(digit.toString(), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.widthIn(max = 280.dp).fillMaxWidth()
        ) {
            OutlinedButton(
                onClick = onBackspace,
                enabled = enabled && pinLength > 0,
                modifier = Modifier.weight(1f).height(52.dp)
            ) {
                Text("Hapus")
            }
            OutlinedButton(
                onClick = { if (pinLength < maxLength) onDigit('0') },
                enabled = enabled,
                modifier = Modifier.weight(1f).height(52.dp)
            ) {
                Text("0", style = MaterialTheme.typography.titleMedium)
            }
            Button(
                onClick = onSubmit,
                enabled = enabled && pinLength >= minLength,
                modifier = Modifier.weight(1f).height(52.dp)
            ) {
                Text("OK")
            }
        }
    }
}

@Composable
fun PrivateOnboardingScreen(
    seedBlocks: List<String>,
    hwStatus: HardwareKeystoreStatus,
    onCompleteSetup: (pinChars: CharArray) -> Unit,
    onCancel: () -> Unit
) {
    var step by remember { mutableIntStateOf(1) }
    val verifyIndices = remember(seedBlocks) {
        if (seedBlocks.size == 24) listOf(2, 10, 19) else listOf(0, 1, 2)
    }
    var verifyInputs by remember { mutableStateOf(mapOf<Int, String>()) }
    var verifyError by remember { mutableStateOf<String?>(null) }

    val pinChars = remember { mutableStateListOf<Char>() }
    var passphraseChars by remember { mutableStateOf("") }
    var setupError by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            pinChars.clear()
            passphraseChars = ""
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Aktifkan Ruang Privasi (Langkah $step/4)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            TextButton(onClick = onCancel) { Text("Batal") }
        }

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            )
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Status Keamanan Perangkat: ${hwStatus.levelLabel}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    if (hwStatus.isHardwareBacked) {
                        "Hardware Keystore terkonfirmasi. PIN Anda dilindungi Argon2id + Hardware Pepper."
                    } else {
                        "PERINGATAN: Keystore berbasis software-only. Wajib gunakan Master Passphrase alfanumerik kuat (minimal 8 karakter)."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        when (step) {
            1 -> {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Peringatan Penting Master Recovery Seed",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "SandiLoka memakai SATU Master Recovery Seed (24 blok) untuk memulihkan Ruang Umum dan Ruang Privasi sekaligus.\n\n" +
                                "• Siapa pun yang memegang 24 blok ini dapat membuka seluruh catatan Anda.\n" +
                                "• Seed tidak pernah disimpan di memori HP setelah verifikasi selesai.\n" +
                                "• Tangkapan layar diblokir — catatlah secara manual di kertas fisik.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Button(onClick = { step = 2 }, modifier = Modifier.fillMaxWidth()) {
                    Text("Saya Mengerti, Tampilkan 24 Blok Seed")
                }
            }

            2 -> {
                Text(
                    "Catat 24 blok berikut secara berurutan di kertas (layar dilindungi FLAG_SECURE):",
                    style = MaterialTheme.typography.bodySmall
                )
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxWidth().height(320.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(seedBlocks) { idx, block ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("${idx + 1}.", style = MaterialTheme.typography.labelSmall)
                                Text(
                                    block,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                }
                Button(onClick = { step = 3 }, modifier = Modifier.fillMaxWidth()) {
                    Text("Sudah Saya Catat, Lanjut Verifikasi")
                }
            }

            3 -> {
                Text(
                    "Masukkan 3 blok acak berikut untuk memastikan catatan kertas Anda benar:",
                    style = MaterialTheme.typography.bodySmall
                )
                verifyIndices.forEach { idx ->
                    OutlinedTextField(
                        value = verifyInputs[idx].orEmpty(),
                        onValueChange = { v ->
                            verifyInputs = verifyInputs + (idx to v.uppercase().take(3))
                            verifyError = null
                        },
                        label = { Text("Blok #${idx + 1}") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                verifyError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { step = 2 }, modifier = Modifier.weight(1f)) {
                        Text("Lihat Ulang")
                    }
                    Button(
                        onClick = {
                            val ok = verifyIndices.all { idx ->
                                verifyInputs[idx]?.trim()?.uppercase() == seedBlocks.getOrNull(idx)
                            }
                            if (ok) {
                                verifyInputs = emptyMap()
                                step = 4
                            } else {
                                verifyError = "Ada blok yang tidak cocok dengan daftar 24 blok."
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Verifikasi")
                    }
                }
            }

            4 -> {
                if (hwStatus.isHardwareBacked) {
                    Text(
                        "Buat PIN Ruang Privasi (6–16 digit) lewat keypad internal:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    InternalPinKeypad(
                        pinLength = pinChars.size,
                        minLength = 6,
                        maxLength = 16,
                        onDigit = { pinChars.add(it); setupError = null },
                        onBackspace = { if (pinChars.isNotEmpty()) pinChars.removeAt(pinChars.lastIndex) },
                        onSubmit = {
                            val arr = CharArray(pinChars.size) { i -> pinChars[i] }
                            pinChars.clear()
                            try {
                                onCompleteSetup(arr)
                            } catch (t: Throwable) {
                                setupError = t.message ?: "Gagal mengatur Ruang Privasi"
                            }
                        }
                    )
                } else {
                    Text(
                        "Buat Master Passphrase alfanumerik kuat (minimal 8 karakter):",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = passphraseChars,
                        onValueChange = { passphraseChars = it; setupError = null },
                        label = { Text("Master Passphrase") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Password
                        ),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            if (passphraseChars.length < 8) {
                                setupError = "Minimal 8 karakter"
                            } else {
                                val arr = passphraseChars.toCharArray()
                                passphraseChars = ""
                                onCompleteSetup(arr)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Simpan & Buka Ruang Privasi")
                    }
                }
                setupError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
fun PrivateUnlockScreen(
    isHardwareBacked: Boolean,
    biometricAvailable: Boolean,
    biometricLockedDown: Boolean,
    initialCooldownSeconds: Long,
    errorMessage: String?,
    onUnlockPin: (CharArray) -> Unit,
    onUnlockBiometric: () -> Unit,
    onRecoverWithSeed: (blocks: List<String>, newPin: CharArray) -> Unit
) {
    val pinChars = remember { mutableStateListOf<Char>() }
    var passphrase by remember { mutableStateOf("") }
    var cooldownSec by remember(initialCooldownSeconds) { mutableLongStateOf(initialCooldownSeconds) }
    var showRecoveryDialog by remember { mutableStateOf(false) }

    LaunchedEffect(cooldownSec) {
        if (cooldownSec > 0) {
            delay(1000)
            cooldownSec -= 1
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            pinChars.clear()
            passphrase = ""
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(Modifier.height(8.dp))
        Text("Ruang Privasi Terkunci", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "Dilindungi FLAG_SECURE & enkripsi terpisah",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (cooldownSec > 0) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(
                    "Terlalu banyak percobaan gagal. Tunggu $cooldownSec detik.",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        errorMessage?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        if (isHardwareBacked) {
            InternalPinKeypad(
                pinLength = pinChars.size,
                enabled = cooldownSec <= 0,
                onDigit = { pinChars.add(it) },
                onBackspace = { if (pinChars.isNotEmpty()) pinChars.removeAt(pinChars.lastIndex) },
                onSubmit = {
                    val arr = CharArray(pinChars.size) { i -> pinChars[i] }
                    pinChars.clear()
                    onUnlockPin(arr)
                }
            )
        } else {
            OutlinedTextField(
                value = passphrase,
                onValueChange = { passphrase = it },
                label = { Text("Master Passphrase") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                enabled = cooldownSec <= 0,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = {
                    val arr = passphrase.toCharArray()
                    passphrase = ""
                    onUnlockPin(arr)
                },
                enabled = cooldownSec <= 0 && passphrase.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Buka Ruang Privasi")
            }
        }

        if (biometricAvailable && !biometricLockedDown) {
            OutlinedButton(
                onClick = onUnlockBiometric,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Buka dengan Sidik Jari (BIOMETRIC_STRONG)")
            }
        } else if (biometricLockedDown) {
            Text(
                "Instant Lock aktif: biometrik dinonaktifkan sampai PIN utama dimasukkan.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        TextButton(onClick = { showRecoveryDialog = true }) {
            Text("Lupa PIN? Pulihkan dengan 24 Blok Seed")
        }
    }

    if (showRecoveryDialog) {
        var seedRaw by remember { mutableStateOf("") }
        var newPin by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showRecoveryDialog = false },
            title = { Text("Pemulihan Master Seed") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Masukkan 24 blok seed dipisahkan spasi, lalu masukkan PIN/Passphrase baru (min 6 karakter):",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = seedRaw,
                        onValueChange = { seedRaw = it },
                        label = { Text("24 Blok Seed") },
                        minLines = 3
                    )
                    OutlinedTextField(
                        value = newPin,
                        onValueChange = { newPin = it },
                        label = { Text("PIN / Passphrase Baru") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val blocks = seedRaw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                        val pinArr = newPin.toCharArray()
                        seedRaw = ""
                        newPin = ""
                        showRecoveryDialog = false
                        onRecoverWithSeed(blocks, pinArr)
                    },
                    enabled = newPin.length >= 6
                ) {
                    Text("Pulihkan")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRecoveryDialog = false }) { Text("Batal") }
            }
        )
    }
}
