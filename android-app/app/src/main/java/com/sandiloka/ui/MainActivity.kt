package com.sandiloka.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.sandiloka.sandbox.SandboxSpikeActivity
import com.sandiloka.security.KeystoreSpike
import uniffi.sandiloka_core.coreVersion
import uniffi.sandiloka_core.runCryptoSelfTest
import uniffi.sandiloka_core.testSqlcipherVault
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Hardening OS dasar pada layar sensitif
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.setHideOverlayWindows(true)
        }

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Fase0SpikeScreen(
                        onLaunchSandboxSpike = {
                            startActivity(Intent(this, SandboxSpikeActivity::class.java))
                        },
                        runKeystoreDiagnostic = {
                            KeystoreSpike.runDeviceAndKeystoreDiagnostic(this)
                        },
                        runRustCoreChecks = {
                            try {
                                val ver = coreVersion()
                                val crypto = runCryptoSelfTest()
                                val dbPath = File(filesDir, "fase0_spike.db").absolutePath
                                val db = testSqlcipherVault(dbPath)
                                "$ver\n$crypto\n$db"
                            } catch (t: Throwable) {
                                "ERROR: ${t.javaClass.simpleName}: ${t.message}"
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun Fase0SpikeScreen(
    onLaunchSandboxSpike: () -> Unit,
    runKeystoreDiagnostic: () -> String,
    runRustCoreChecks: () -> String,
) {
    var rustOutput by remember { mutableStateOf("Tekan tombol untuk menguji Rust Core + SQLCipher via UniFFI.") }
    var keystoreOutput by remember { mutableStateOf("Tekan tombol untuk menguji RAM & Android Keystore.") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("SandiLoka — Fase 0 Walking Skeleton", style = MaterialTheme.typography.headlineSmall)
        Text("Verifikasi empiris Rust Core, SQLCipher, Keystore, dan Sandbox .invalid.", style = MaterialTheme.typography.bodyMedium)

        Button(onClick = { rustOutput = runRustCoreChecks() }, modifier = Modifier.fillMaxWidth()) {
            Text("1. Uji Rust Core (Crypto + SQLCipher)")
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Text(rustOutput, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
        }

        Button(onClick = { keystoreOutput = runKeystoreDiagnostic() }, modifier = Modifier.fillMaxWidth()) {
            Text("2. Uji RAM & Android Keystore (Spike 6)")
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Text(keystoreOutput, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
        }

        Button(onClick = onLaunchSandboxSpike, modifier = Modifier.fillMaxWidth()) {
            Text("3. Buka Sandbox Spike (.invalid + CSP + WebRTC)")
        }
    }
}
