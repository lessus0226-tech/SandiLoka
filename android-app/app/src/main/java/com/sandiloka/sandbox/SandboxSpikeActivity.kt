package com.sandiloka.sandbox

import android.annotation.SuppressLint
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Message
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import androidx.activity.ComponentActivity
import java.io.ByteArrayInputStream
import java.util.UUID

/**
 * Fase 0 Empirical Spike for:
 * - Virtual origin https://<uuid>.sandiloka.invalid/ via shouldInterceptRequest
 * - Strict CSP without 'unsafe-eval'
 * - WebRTC / RTCPeerConnection presence check
 */
class SandboxSpikeActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private val sessionHost = "${UUID.randomUUID()}.sandiloka.invalid"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            databaseEnabled = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setGeolocationEnabled(false)
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?
            ): Boolean = false

            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.deny()
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true

            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                handler?.cancel()
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url: Uri = request?.url ?: return null
                if (url.host != sessionHost) {
                    return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }

                val html = """
                    <!doctype html>
                    <html>
                    <head><meta charset="utf-8"><title>SandiLoka Fase 0 Sandbox Spike</title></head>
                    <body style="font-family:sans-serif;padding:16px;background:#111;color:#eee;">
                      <h3>SandiLoka Fase 0 Sandbox Spike</h3>
                      <p>Origin: <code id="origin"></code></p>
                      <p>CSP eval() blocked: <code id="eval_res">testing...</code></p>
                      <p>RTCPeerConnection present: <code id="rtc_res">testing...</code></p>
                      <script>
                        document.getElementById('origin').textContent = window.location.origin;
                        try { eval('1+1'); document.getElementById('eval_res').textContent = 'FAIL (eval allowed)'; }
                        catch (e) { document.getElementById('eval_res').textContent = 'PASS (blocked by CSP)'; }
                        document.getElementById('rtc_res').textContent = (typeof RTCPeerConnection !== 'undefined') ? 'PRESENT (needs mitigation)' : 'ABSENT';
                      </script>
                    </body>
                    </html>
                """.trimIndent()

                val headers = mapOf(
                    "Content-Security-Policy" to "default-src 'none'; base-uri 'none'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data:; connect-src 'self' blob: data:; worker-src 'self' blob:; form-action 'none';"
                )
                return WebResourceResponse(
                    "text/html",
                    "UTF-8",
                    200,
                    "OK",
                    headers,
                    ByteArrayInputStream(html.toByteArray(Charsets.UTF_8))
                )
            }
        }

        webView.loadUrl("https://$sessionHost/index.html")
    }

    override fun onDestroy() {
        webView.clearCache(true)
        WebStorage.getInstance().deleteAllData()
        webView.destroy()
        super.onDestroy()
    }
}
