package de.familie.kuechenradio

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/** Zeigt die Küchen-Ansicht im Vollbild; der Bildschirm bleibt an. */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private val handler = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BridgeService.start(this)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.parseColor("#14171f")
        window.navigationBarColor = Color.parseColor("#14171f")

        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#14171f"))
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webChromeClient = WebChromeClient()   // für Rückfragen wie „Wirklich entfernen?“
        web.webViewClient = object : WebViewClient() {
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                // Server startet noch – kurz warten und neu laden
                if (request.isForMainFrame) handler.postDelayed({ view.reload() }, 1000)
            }
        }
        setContentView(web)
        hideSystemBars()
        handler.postDelayed({ web.loadUrl(START_URL) }, 600)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else if (web.url?.contains("/kueche") != true) web.loadUrl(START_URL)
        // In der Küchen-Ansicht selbst passiert nichts: Die App soll offen bleiben.
    }

    companion object {
        private const val START_URL = "http://127.0.0.1:${BridgeService.PORT}/kueche"
    }
}
