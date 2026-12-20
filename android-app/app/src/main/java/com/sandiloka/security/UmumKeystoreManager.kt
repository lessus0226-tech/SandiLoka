package com.sandiloka.security

import android.app.ActivityManager
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import uniffi.sandiloka_core.SpaceKind
import uniffi.sandiloka_core.generateRandomDek
import uniffi.sandiloka_core.openVault
import uniffi.sandiloka_core.wrapDekWithKek
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Mengelola Slot 1 (Auto-Unlock Keystore AES-256-GCM) & Slot 2 (Recovery Subkey) untuk Ruang Umum.
 */
object UmumKeystoreManager {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "sandiloka_umum_slot1_v1"
    private const val SLOT1_FILE = "umum_slot1.bin"
    private const val SLOT2_FILE = "umum_slot2.bin"
    private const val DB_FILE = "umum_vault.db"
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128

    fun isLowRamDevice(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        return am.isLowRamDevice || memInfo.totalMem <= (3.5 * 1024 * 1024 * 1024).toLong()
    }

    fun recommendedArgon2MemKib(context: Context): UInt {
        return if (isLowRamDevice(context)) 16384u else 65536u
    }

    fun unlockOrInitUmumVault(context: Context) {
        val dbPath = File(context.filesDir, DB_FILE).absolutePath
        val dek = obtainOrCreateUmumDek(context)
        try {
            openVault(SpaceKind.UMUM, dbPath, dek)
        } finally {
            dek.fill(0)
        }
    }

    fun bindRecoverySlot2(context: Context, kekRecoveryUmum: ByteArray) {
        val dek = obtainOrCreateUmumDek(context)
        try {
            val wrapped = wrapDekWithKek(kekRecoveryUmum.copyOf(), dek.copyOf(), "v1|umum|slot2")
            File(context.filesDir, SLOT2_FILE).writeBytes(wrapped)
        } finally {
            dek.fill(0)
        }
    }

    private fun obtainOrCreateUmumDek(context: Context): ByteArray {
        val slotFile = File(context.filesDir, SLOT1_FILE)
        val secretKey = getOrCreateKeystoreKey()

        return if (slotFile.exists()) {
            val raw = slotFile.readBytes()
            require(raw.size > GCM_IV_LEN) { "Slot 1 Ruang Umum rusak" }
            val iv = raw.copyOfRange(0, GCM_IV_LEN)
            val ct = raw.copyOfRange(GCM_IV_LEN, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(ct)
        } else {
            val freshDek = generateRandomDek()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val ct = cipher.doFinal(freshDek)
            val out = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, out, 0, iv.size)
            System.arraycopy(ct, 0, out, iv.size, ct.size)
            slotFile.writeBytes(out)
            freshDek
        }
    }

    private fun getOrCreateKeystoreKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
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
}
