package ai.nexus.mobile

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku

class MainActivity : Activity() {
    private lateinit var webView: WebView

    companion object {
        private const val SHIZUKU_REQUEST_CODE = 4107
    }

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == SHIZUKU_REQUEST_CODE && this::webView.isInitialized) {
            runOnUiThread {
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                webView.evaluateJavascript("window.nexusShizukuPermissionResult($granted);", null)
            }
        }
    }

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
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        if (savedInstanceState == null) {
            webView.loadUrl("file:///android_asset/index.html")
        } else {
            webView.restoreState(savedInstanceState)
        }
    }

    private inner class AppBridge {
        @JavascriptInterface
        fun getShizukuStatus(): String {
            val result = JSONObject()
            return try {
                val running = Shizuku.pingBinder()
                val granted = running && !Shizuku.isPreV11() &&
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                result.put("running", running)
                    .put("granted", granted)
                    .put("uid", if (running) Shizuku.getUid() else -1)
                    .put("message", when {
                        !running -> "Shizuku no está iniciado."
                        granted -> "Shizuku conectado y autorizado."
                        else -> "Shizuku está iniciado; falta autorizar NEXUS."
                    })
                result.toString()
            } catch (_: Exception) {
                result.put("running", false).put("granted", false)
                    .put("uid", -1).put("message", "No se pudo consultar Shizuku.")
                    .toString()
            }
        }

        @JavascriptInterface
        fun requestShizukuPermission(): String {
            return try {
                if (!Shizuku.pingBinder()) {
                    "Shizuku no está iniciado. Abre Shizuku e inicia su servicio."
                } else if (Shizuku.isPreV11()) {
                    "La versión de Shizuku instalada no es compatible. Actualízala."
                } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    "NEXUS ya tiene autorización de Shizuku."
                } else {
                    runOnUiThread {
                        try {
                            Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
                        } catch (_: Exception) {
                            webView.evaluateJavascript("window.nexusShizukuPermissionResult(false);", null)
                        }
                    }
                    "Solicitud enviada. Revisa la ventana de autorización de Shizuku."
                }
            } catch (_: Exception) {
                "No se pudo solicitar autorización. Comprueba que Shizuku siga iniciado."
            }
        }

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

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        super.onDestroy()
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
