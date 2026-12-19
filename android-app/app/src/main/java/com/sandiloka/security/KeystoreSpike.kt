package com.sandiloka.security

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

object KeystoreSpike {
    private const val SPIKE_ALIAS = "sandiloka_fase0_spike_key"

    fun runDeviceAndKeystoreDiagnostic(context: Context): String {
        val sb = StringBuilder()

        // RAM & Low-RAM Profile Check
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val totalGiB = memInfo.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val lowRamProfile = am.isLowRamDevice || memInfo.totalMem <= (3.5 * 1024 * 1024 * 1024).toLong()
        sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
        sb.appendLine("Total RAM: ${"%.2f".format(totalGiB)} GiB | Low-RAM Profile: $lowRamProfile")

        // Keystore & setUnlockedDeviceRequired(true) Spike
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(SPIKE_ALIAS)) {
                ks.deleteEntry(SPIKE_ALIAS)
            }

            val builder = KeyGenParameterSpec.Builder(
                SPIKE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUnlockedDeviceRequired(true)

            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            kg.init(builder.build())
            val key: SecretKey = kg.generateKey()

            val factory = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
            val keyInfo = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo

            val secLevel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                when (keyInfo.securityLevel) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> "STRONGBOX"
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TEE"
                    KeyProperties.SECURITY_LEVEL_SOFTWARE -> "SOFTWARE_ONLY"
                    else -> "UNKNOWN(${keyInfo.securityLevel})"
                }
            } else {
                @Suppress("DEPRECATION")
                if (keyInfo.isInsideSecureHardware) "TEE_OR_STRONGBOX(legacy)" else "SOFTWARE_ONLY(legacy)"
            }

            sb.appendLine("Keystore SecurityLevel: $secLevel")
            sb.appendLine("setUnlockedDeviceRequired(true): ACCEPTED")
            ks.deleteEntry(SPIKE_ALIAS)
            sb.toString().trim()
        } catch (e: Exception) {
            sb.appendLine("Keystore Spike ERROR: ${e.javaClass.simpleName}: ${e.message}")
            sb.toString().trim()
        }
    }
}
