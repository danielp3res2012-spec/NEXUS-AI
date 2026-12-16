package ai.nexus.mobile

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var webView: WebView

    @Suppress("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = false
        webView.settings.allowFileAccess = true
        webView.settings.allowContentAccess = false
        webView.addJavascriptInterface(AppBridge(), "NexusAndroid")
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        setContentView(webView)
        if (savedInstanceState == null) {
            webView.loadUrl("file:///android_asset/index.html")
        } else {
            webView.restoreState(savedInstanceState)
        }
    }

    private inner class AppBridge {
        @JavascriptInterface
        fun getApps(): String {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = packageManager.queryIntentActivities(launcher, 0)
                .map { info ->
                    JSONObject().put("name", info.loadLabel(packageManager).toString())
                        .put("package", info.activityInfo.packageName)
                }
                .distinctBy { it.getString("package") }
                .sortedBy { it.getString("name").lowercase() }
            return JSONArray(apps).toString()
        }

        @JavascriptInterface
        fun openApp(packageName: String): String {
            if (packageName.isBlank() || packageName.length > 200) return "Nombre de aplicación no válido."
            val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
                ?: return "No encuentro una aplicación que pueda abrirse con ese nombre."
            return try {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launchIntent)
                "Abriendo la aplicación."
            } catch (_: Exception) {
                "Android no permitió abrir esa aplicación."
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() {
        if (this::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
