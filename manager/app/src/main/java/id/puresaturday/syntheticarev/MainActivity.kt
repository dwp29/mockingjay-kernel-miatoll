package id.puresaturday.syntheticarev

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private lateinit var bridge: MockingjayJsBridge
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    @Volatile
    private var safeTopCssPx = 28

    @Volatile
    private var safeBottomCssPx = 14

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val d = result.data!!
            when {
                d.clipData != null -> Array(d.clipData!!.itemCount) { i -> d.clipData!!.getItemAt(i).uri }
                d.data != null -> arrayOf(d.data!!)
                else -> null
            }
        } else null
        fileChooserCallback?.onReceiveValue(uris)
        fileChooserCallback = null
    }

    private val moduleZipLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri -> bridge.installModuleZipUri(uri) }
        }
    }

    private fun pushInsetsToWebView() {
        val top = safeTopCssPx
        val bottom = safeBottomCssPx
        runOnUiThread {
            webView.evaluateJavascript(
                "document.documentElement.style.setProperty('--safe-top','${top}px');" +
                    "document.documentElement.style.setProperty('--safe-bottom','${bottom}px');",
                null
            )
        }
    }

    private fun applySystemBarAppearance(isLightMode: Boolean) {
        runOnUiThread {
            val ctrl = WindowInsetsControllerCompat(window, webView)
            ctrl.isAppearanceLightStatusBars = isLightMode
            ctrl.isAppearanceLightNavigationBars = isLightMode
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RootShell.init(this)

        // Proper Edge-to-Edge handling for Android 10-17 with live cutout/systemBar CSS vars
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }

        webView = WebView(this)
        webView.setBackgroundColor(Color.parseColor("#060911"))
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val prefs = getSharedPreferences(MockingjayJsBridge.PREFS_NAME, MODE_PRIVATE)
        applySystemBarAppearance(prefs.getString("ui_mode", "dark") == "light")

        ViewCompat.setOnApplyWindowInsetsListener(webView) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val density = resources.displayMetrics.density.coerceAtLeast(1f)
            safeTopCssPx = (bars.top / density).toInt().coerceAtLeast(0)
            safeBottomCssPx = (bars.bottom / density).toInt().coerceAtLeast(0)
            pushInsetsToWebView()
            insets
        }

        bridge = MockingjayJsBridge(
            context = this,
            onPickModuleZip = {
                runOnUiThread {
                    val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "application/zip"
                    }
                    moduleZipLauncher.launch(i)
                }
            },
            onEvalJs = { script ->
                runOnUiThread { webView.evaluateJavascript(script, null) }
            },
            getSafeInsets = { Pair(safeTopCssPx, safeBottomCssPx) },
            onLightModeChanged = { isLight -> applySystemBarAppearance(isLight) },
        )

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }

        webView.addJavascriptInterface(bridge, "MockingjayBridge")
        webView.webViewClient = object : WebViewClient() {
            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                pushInsetsToWebView()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                pushInsetsToWebView()
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith("https://")) {
                    bridge.openExternalUrl(url)
                    return true
                }
                return false
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = callback
                val intent = params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                return try {
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Throwable) {
                    fileChooserCallback = null
                    false
                }
            }
        }

        setContentView(webView)
        ViewCompat.requestApplyInsets(webView)
        webView.loadUrl("file:///android_asset/www/index.html")
    }

    override fun onDestroy() {
        RootShell.closeWarmSession()
        webView.destroy()
        super.onDestroy()
    }
}
