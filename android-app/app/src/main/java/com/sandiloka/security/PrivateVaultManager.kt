package com.sandiloka.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import uniffi.sandiloka_core.SpaceKind
import uniffi.sandiloka_core.closeVault
import uniffi.sandiloka_core.derivePinKekFfi
import uniffi.sandiloka_core.deriveRecoveryKeksFromBlocks
import uniffi.sandiloka_core.generateRandomDek
import uniffi.sandiloka_core.openVault
import uniffi.sandiloka_core.unwrapDekWithKek
import uniffi.sandiloka_core.wrapDekWithKek
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

data class HardwareKeystoreStatus(
    val isHardwareBacked: Boolean,
    val levelLabel: String
)

sealed class PinUnlockResult {
    data object Success : PinUnlockResult()
    data class Cooldown(val remainingSeconds: Long) : PinUnlockResult()
    data class Failed(val attempts: Int, val cooldownSeconds: Long) : PinUnlockResult()
    data class Error(val message: String) : PinUnlockResult()
}

/**
 * Mengelola 3 Key Slot Ruang Privasi (Vault):
 * - Slot 1: PIN / Passphrase + Argon2id + Hardware Keystore Pepper + XChaCha20-Poly1305
 * - Slot 2: BIOMETRIC_STRONG (Android Keystore AES-256-GCM via BiometricPrompt.CryptoObject)
 * - Slot 3: Master Recovery Seed Subkey (XChaCha20-Poly1305)
 */
object PrivateVaultManager {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val PEPPER_KEY_ALIAS = "sandiloka_privasi_pepper_v1"
    private const val BIO_KEY_ALIAS = "sandiloka_privasi_bio_slot2_v1"

    private const val PRIVASI_DB_FILE = "privasi_vault.db"
    private const val PEPPER_FILE = "privasi_pepper.bin"
    private const val SLOT1_FILE = "privasi_slot1.bin"
    private const val SLOT1_SALT_FILE = "privasi_slot1_salt.bin"
    private const val SLOT1_PARAMS_FILE = "privasi_slot1_mem.txt"
    private const val SLOT2_FILE = "privasi_slot2.bin"
    private const val SLOT3_FILE = "privasi_slot3.bin"
    private const val COOLDOWN_FILE = "privasi_cooldown.dat"

    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128

    @Volatile
    var isBiometricLockedDown: Boolean = false
        private set

    fun isPrivasiConfigured(context: Context): Boolean {
        return File(context.filesDir, SLOT1_FILE).exists() &&
            File(context.filesDir, SLOT3_FILE).exists()
    }

    fun isBiometricEnrolled(context: Context): Boolean {
        return File(context.filesDir, SLOT2_FILE).exists()
    }

    fun canUseBiometricStrong(context: Context): Boolean {
        val bm = BiometricManager.from(context)
        return bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    fun checkHardwareKeystore(context: Context): HardwareKeystoreStatus {
        return try {
            val key = getOrCreatePepperKeystoreKey()
            val factory = SecretKeyFactory.getInstance(key.algorithm, KEYSTORE_PROVIDER)
            val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val lvl = info.securityLevel
                val hw = lvl == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                    lvl == KeyProperties.SECURITY_LEVEL_STRONGBOX ||
                    lvl == KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE
                val label = when (lvl) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> "StrongBox"
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TEE"
                    KeyProperties.SECURITY_LEVEL_SOFTWARE -> "SOFTWARE_ONLY"
                    else -> "Secure Hardware"
                }
                HardwareKeystoreStatus(hw, label)
            } else {
                @Suppress("DEPRECATION")
                val hw = info.isInsideSecureHardware
                HardwareKeystoreStatus(
                    hw,
                    if (hw) "TEE / StrongBox (Legacy API)" else "SOFTWARE_ONLY"
                )
            }
        } catch (_: Throwable) {
            HardwareKeystoreStatus(false, "SOFTWARE_ONLY")
        }
    }

    fun getCooldownRemainingSeconds(context: Context): Long {
        val (_, untilMs) = readCooldownState(context)
        val rem = untilMs - System.currentTimeMillis()
        return if (rem > 0) (rem + 999) / 1000 else 0L
    }

    /**
     * Setup awal Ruang Privasi + pengikatan Slot 2 Ruang Umum dengan Master Recovery Seed 24 blok.
     * Menyerahkan 3 Key Slot yang aman dan menimpa nol seluruh buffer kunci sementara.
     */
    fun setupPrivasiWithSeed(
        context: Context,
        seedBlocks: List<String>,
        pinChars: CharArray
    ) {
        val keks = deriveRecoveryKeksFromBlocks(seedBlocks)
        val kekUmum = keks.kekUmum.copyOf()
        val kekPrivasi = keks.kekPrivasi.copyOf()
        val freshDek = generateRandomDek()
        val pinBytes = charsToUtf8Bytes(pinChars)
        val salt = ByteArray(16).apply { SecureRandom().nextBytes(this) }
        val memKib = UmumKeystoreManager.recommendedArgon2MemKib(context)
        val pepper = obtainOrCreatePepper(context)

        try {
            // 1. Ikat Slot 2 Ruang Umum (Recovery)
            UmumKeystoreManager.bindRecoverySlot2(context, kekUmum)

            // 2. Slot 1 Ruang Privasi (PIN/Passphrase + Argon2id + Hardware Pepper)
            val kekPin = derivePinKekFfi(
                pinBytes.copyOf(),
                salt.copyOf(),
                pepper.copyOf(),
                memKib
            )
            try {
                val wrappedSlot1 = wrapDekWithKek(kekPin.copyOf(), freshDek.copyOf(), "v1|privasi|slot1")
                File(context.filesDir, SLOT1_FILE).writeBytes(wrappedSlot1)
                File(context.filesDir, SLOT1_SALT_FILE).writeBytes(salt)
                File(context.filesDir, SLOT1_PARAMS_FILE).writeText(memKib.toString())
            } finally {
                kekPin.fill(0)
            }

            // 3. Slot 3 Ruang Privasi (Recovery)
            val wrappedSlot3 = wrapDekWithKek(kekPrivasi.copyOf(), freshDek.copyOf(), "v1|privasi|slot3")
            File(context.filesDir, SLOT3_FILE).writeBytes(wrappedSlot3)

            // 4. Buka Vault Privasi & reset cooldown
            resetCooldown(context)
            isBiometricLockedDown = false
            val dbPath = File(context.filesDir, PRIVASI_DB_FILE).absolutePath
            openVault(SpaceKind.PRIVASI, dbPath, freshDek.copyOf())
        } finally {
            kekUmum.fill(0)
            kekPrivasi.fill(0)
            freshDek.fill(0)
            pinBytes.fill(0)
            pepper.fill(0)
            pinChars.fill('\u0000')
        }
    }

    fun unlockWithPin(context: Context, pinChars: CharArray): PinUnlockResult {
        val rem = getCooldownRemainingSeconds(context)
        if (rem > 0) {
            pinChars.fill('\u0000')
            return PinUnlockResult.Cooldown(rem)
        }

        val slot1File = File(context.filesDir, SLOT1_FILE)
        val saltFile = File(context.filesDir, SLOT1_SALT_FILE)
        val memFile = File(context.filesDir, SLOT1_PARAMS_FILE)
        if (!slot1File.exists() || !saltFile.exists()) {
            pinChars.fill('\u0000')
            return PinUnlockResult.Error("Ruang Privasi belum dikonfigurasi")
        }

        val pinBytes = charsToUtf8Bytes(pinChars)
        val salt = saltFile.readBytes()
        val memKib = memFile.takeIf { it.exists() }?.readText()?.trim()?.toUIntOrNull()
            ?: UmumKeystoreManager.recommendedArgon2MemKib(context)
        val pepper = obtainOrCreatePepper(context)

        return try {
            val kekPin = derivePinKekFfi(pinBytes.copyOf(), salt, pepper.copyOf(), memKib)
            val dek = try {
                unwrapDekWithKek(kekPin.copyOf(), slot1File.readBytes(), "v1|privasi|slot1")
            } finally {
                kekPin.fill(0)
            }
            try {
                val dbPath = File(context.filesDir, PRIVASI_DB_FILE).absolutePath
                openVault(SpaceKind.PRIVASI, dbPath, dek.copyOf())
                resetCooldown(context)
                isBiometricLockedDown = false
                PinUnlockResult.Success
            } finally {
                dek.fill(0)
            }
        } catch (_: Throwable) {
            val (attempts, cdSec) = recordFailedAttempt(context)
            PinUnlockResult.Failed(attempts, cdSec)
        } finally {
            pinBytes.fill(0)
            pepper.fill(0)
            pinChars.fill('\u0000')
        }
    }

    /**
     * Memulai proses ikat Slot 2 (Biometrik BIOMETRIC_STRONG) dengan PIN aktif.
     */
    fun prepareBiometricEnrollmentCipher(context: Context): Cipher? {
        return try {
            val key = createBiometricKeystoreKey()
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key)
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun enrollBiometricWithPin(
        activity: FragmentActivity,
        pinChars: CharArray,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val pinBytes = charsToUtf8Bytes(pinChars)
        val salt = File(activity.filesDir, SLOT1_SALT_FILE).readBytes()
        val memKib = File(activity.filesDir, SLOT1_PARAMS_FILE).takeIf { it.exists() }
            ?.readText()?.trim()?.toUIntOrNull() ?: UmumKeystoreManager.recommendedArgon2MemKib(activity)
        val pepper = obtainOrCreatePepper(activity)
        val dek: ByteArray = try {
            val kekPin = derivePinKekFfi(pinBytes.copyOf(), salt, pepper.copyOf(), memKib)
            try {
                unwrapDekWithKek(kekPin.copyOf(), File(activity.filesDir, SLOT1_FILE).readBytes(), "v1|privasi|slot1")
            } finally {
                kekPin.fill(0)
            }
        } catch (_: Throwable) {
            onError("PIN tidak cocok untuk mengaktifkan biometrik")
            return
        } finally {
            pinBytes.fill(0)
            pepper.fill(0)
            pinChars.fill('\u0000')
        }

        val cipher = prepareBiometricEnrollmentCipher(activity)
        if (cipher == null) {
            dek.fill(0)
            onError("Hardware biometric keystore tidak tersedia")
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val authedCipher = result.cryptoObject?.cipher
                    try {
                        if (authedCipher != null) {
                            val iv = authedCipher.iv
                            val ct = authedCipher.doFinal(dek)
                            val out = ByteArray(iv.size + ct.size)
                            System.arraycopy(iv, 0, out, 0, iv.size)
                            System.arraycopy(ct, 0, out, iv.size, ct.size)
                            File(activity.filesDir, SLOT2_FILE).writeBytes(out)
                            onSuccess()
                        } else {
                            onError("CryptoObject biometrik kosong")
                        }
                    } catch (t: Throwable) {
                        onError("Gagal menyimpan slot biometrik: ${t.message}")
                    } finally {
                        dek.fill(0)
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    dek.fill(0)
                    onError(errString.toString())
                }

                override fun onAuthenticationFailed() {
                    // Biarkan pengguna mencoba sidik jari lagi
                }
            }
        )

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Aktifkan Biometrik Ruang Privasi")
            .setSubtitle("Konfirmasi sidik jari untuk mengikat kunci perangkat keras")
            .setNegativeButtonText("Batal")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

        prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    fun unlockWithBiometric(
        activity: FragmentActivity,
        onSuccess: () -> Unit,
        onFallbackToPin: (String) -> Unit
    ) {
        if (isBiometricLockedDown) {
            onFallbackToPin("Mode Instant Lock aktif — masukkan PIN utama untuk membuka kembali.")
            return
        }
        val slot2File = File(activity.filesDir, SLOT2_FILE)
        if (!slot2File.exists()) {
            onFallbackToPin("Biometrik belum diaktifkan.")
            return
        }

        val raw = slot2File.readBytes()
        if (raw.size <= GCM_IV_LEN) {
            slot2File.delete()
            onFallbackToPin("Data slot biometrik rusak — silakan gunakan PIN.")
            return
        }
        val iv = raw.copyOfRange(0, GCM_IV_LEN)
        val ct = raw.copyOfRange(GCM_IV_LEN, raw.size)

        val cipher = try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val key = ks.getKey(BIO_KEY_ALIAS, null) as? SecretKey
                ?: run {
                    slot2File.delete()
                    onFallbackToPin("Kunci biometrik tidak ditemukan — gunakan PIN.")
                    return
                }
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            }
        } catch (_: KeyPermanentlyInvalidatedException) {
            slot2File.delete()
            onFallbackToPin("Sidik jari perangkat berubah — kunci biometrik dicabut, masukkan PIN.")
            return
        } catch (t: Throwable) {
            onFallbackToPin("Biometrik tidak tersedia (${t.javaClass.simpleName}) — gunakan PIN.")
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val authedCipher = result.cryptoObject?.cipher ?: return
                    val dek = try {
                        authedCipher.doFinal(ct)
                    } catch (t: Throwable) {
                        onFallbackToPin("Dekripsi biometrik gagal — gunakan PIN.")
                        return
                    }
                    try {
                        val dbPath = File(activity.filesDir, PRIVASI_DB_FILE).absolutePath
                        openVault(SpaceKind.PRIVASI, dbPath, dek.copyOf())
                        resetCooldown(activity)
                        onSuccess()
                    } catch (t: Throwable) {
                        onFallbackToPin("Gagal membuka Ruang Privasi: ${t.message}")
                    } finally {
                        dek.fill(0)
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onFallbackToPin(errString.toString())
                }
            }
        )

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Buka Ruang Privasi")
            .setSubtitle("Gunakan sidik jari terdaftar (BIOMETRIC_STRONG)")
            .setNegativeButtonText("Gunakan PIN")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

        prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    /**
     * Memulihkan/membuka Ruang Privasi lewat Master Recovery Seed 24 blok (Slot 3)
     * dan mengatur ulang PIN baru (Slot 1).
     */
    fun recoverAndResetPinWithSeed(
        context: Context,
        seedBlocks: List<String>,
        newPinChars: CharArray
    ) {
        val slot3File = File(context.filesDir, SLOT3_FILE)
        require(slot3File.exists()) { "Slot 3 Recovery tidak ditemukan" }

        val keks = deriveRecoveryKeksFromBlocks(seedBlocks)
        val kekPrivasi = keks.kekPrivasi.copyOf()
        val kekUmum = keks.kekUmum.copyOf()
        val dek = unwrapDekWithKek(kekPrivasi.copyOf(), slot3File.readBytes(), "v1|privasi|slot3")
        val pinBytes = charsToUtf8Bytes(newPinChars)
        val salt = ByteArray(16).apply { SecureRandom().nextBytes(this) }
        val memKib = UmumKeystoreManager.recommendedArgon2MemKib(context)
        val pepper = obtainOrCreatePepper(context)

        try {
            val kekPin = derivePinKekFfi(pinBytes.copyOf(), salt.copyOf(), pepper.copyOf(), memKib)
            try {
                val wrappedSlot1 = wrapDekWithKek(kekPin.copyOf(), dek.copyOf(), "v1|privasi|slot1")
                File(context.filesDir, SLOT1_FILE).writeBytes(wrappedSlot1)
                File(context.filesDir, SLOT1_SALT_FILE).writeBytes(salt)
                File(context.filesDir, SLOT1_PARAMS_FILE).writeText(memKib.toString())
            } finally {
                kekPin.fill(0)
            }
            resetCooldown(context)
            isBiometricLockedDown = false
            val dbPath = File(context.filesDir, PRIVASI_DB_FILE).absolutePath
            openVault(SpaceKind.PRIVASI, dbPath, dek.copyOf())
        } finally {
            kekPrivasi.fill(0)
            kekUmum.fill(0)
            dek.fill(0)
            pinBytes.fill(0)
            pepper.fill(0)
            newPinChars.fill('\u0000')
        }
    }

    fun lockPrivasi(instantLockdown: Boolean = false) {
        if (instantLockdown) {
            isBiometricLockedDown = true
        }
        closeVault(SpaceKind.PRIVASI)
    }

    private fun obtainOrCreatePepper(context: Context): ByteArray {
        val pepperFile = File(context.filesDir, PEPPER_FILE)
        val key = getOrCreatePepperKeystoreKey()
        return if (pepperFile.exists()) {
            val raw = pepperFile.readBytes()
            val iv = raw.copyOfRange(0, GCM_IV_LEN)
            val ct = raw.copyOfRange(GCM_IV_LEN, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(ct)
        } else {
            val freshPepper = ByteArray(32).apply { SecureRandom().nextBytes(this) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(freshPepper)
            val out = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, out, 0, iv.size)
            System.arraycopy(ct, 0, out, iv.size, ct.size)
            pepperFile.writeBytes(out)
            freshPepper
        }
    }

    private fun getOrCreatePepperKeystoreKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(PEPPER_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val spec = KeyGenParameterSpec.Builder(
            PEPPER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()

        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        kg.init(spec)
        return kg.generateKey()
    }

    private fun createBiometricKeystoreKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (ks.containsAlias(BIO_KEY_ALIAS)) {
            ks.deleteEntry(BIO_KEY_ALIAS)
        }
        val builder = KeyGenParameterSpec.Builder(
            BIO_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }

        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        kg.init(builder.build())
        return kg.generateKey()
    }

    private fun readCooldownState(context: Context): Pair<Int, Long> {
        val f = File(context.filesDir, COOLDOWN_FILE)
        if (!f.exists()) return 0 to 0L
        val parts = f.readText().trim().split(":")
        val attempts = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val until = parts.getOrNull(1)?.toLongOrNull() ?: 0L
        return attempts to until
    }

    private fun resetCooldown(context: Context) {
        File(context.filesDir, COOLDOWN_FILE).delete()
    }

    private fun recordFailedAttempt(context: Context): Pair<Int, Long> {
        val (prevAttempts, _) = readCooldownState(context)
        val attempts = prevAttempts + 1
        val cooldownSec = when {
            attempts < 3 -> 0L
            attempts == 3 -> 30L
            attempts == 4 -> 60L
            attempts == 5 -> 300L
            else -> 900L
        }
        val untilMs = if (cooldownSec > 0) System.currentTimeMillis() + cooldownSec * 1000L else 0L
        File(context.filesDir, COOLDOWN_FILE).writeText("$attempts:$untilMs")
        return attempts to cooldownSec
    }

    private fun charsToUtf8Bytes(chars: CharArray): ByteArray {
        val bb = Charsets.UTF_8.encode(java.nio.CharBuffer.wrap(chars))
        val out = ByteArray(bb.remaining())
        bb.get(out)
        if (bb.hasArray()) {
            bb.array().fill(0)
        }
        return out
    }
}
