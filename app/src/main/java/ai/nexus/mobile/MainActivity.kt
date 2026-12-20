package ai.nexus.mobile

import android.app.Activity
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Build
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.File
import java.security.MessageDigest
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

// Web interface and knowledge-base updates are delivered from GitHub without reinstalling the APK.
class MainActivity : Activity() {
    private lateinit var webView: WebView
    private var downloadReceiverRegistered = false
    private var textToSpeech: TextToSpeech? = null
    private var speechReady = false
    private lateinit var localModel: NexusLocalModel

    private val visualReportReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val report = intent?.getStringExtra("visual_report").orEmpty()
            if (report.isBlank()) return
            if (this@MainActivity::localModel.isInitialized && localModel.isReady()) {
                localModel.send(
                    "Analiza esta captura de pantalla usando SOLO las etiquetas y el texto reconocidos localmente. " +
                        "Distingue hechos de suposiciones y responde en español.\n\n" + report.take(2600)
                ) { reply ->
                    val response = Intent(NexusOverlayService.ACTION_VISUAL_REPLY)
                        .setPackage(packageName)
                        .putExtra("visual_reply", reply.take(3000))
                    sendBroadcast(response)
                }
            } else {
                val response = Intent(NexusOverlayService.ACTION_VISUAL_REPLY)
                    .setPackage(packageName)
                    .putExtra(
                        "visual_reply",
                        "El reconocimiento visual local terminó. Para que NEXUS explique los resultados con lenguaje natural, abre la app completa, descarga y carga el modelo local de texto. No se envió la imagen a Internet."
                    )
                sendBroadcast(response)
            }
        }
    }

    private val updateDownloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val completedId = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
            val pendingId = getSharedPreferences("nexus_updates", MODE_PRIVATE)
                .getLong("pending_download_id", -2L)
            if (completedId == pendingId) tryInstallDownloadedUpdate()
            val modelId = getSharedPreferences("nexus_local_model", MODE_PRIVATE).getLong("download_id", -2L)
            if (completedId == modelId) verifyDownloadedLocalModel()
        }
    }

    companion object {
        private const val SHIZUKU_REQUEST_CODE = 4107
        private const val NOTIFICATION_REQUEST_CODE = 4108
        private const val IMPORT_MODEL_REQUEST_CODE = 4111
        private const val SCREEN_CAPTURE_REQUEST_CODE = 4112
        const val ACTION_CAPTURE_SCREEN = "ai.nexus.mobile.CAPTURE_SCREEN"
        private const val MODEL_SHA256 = "c5f39b4191926786c3e6668b62af4d6eb15248dfc7a5348252a9b406f33f2108"
        private const val MODEL_URL = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm"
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
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = true
        webView.settings.allowContentAccess = false
        webView.addJavascriptInterface(AppBridge(), "NexusAndroid")
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        setContentView(webView)
        localModel = NexusLocalModel(this) { message ->
            runOnUiThread {
                if (this::webView.isInitialized) webView.evaluateJavascript(
                    "window.nexusLocalModelStatus(" + JSONObject.quote(message) + ");", null
                )
            }
        }
        textToSpeech = TextToSpeech(this) { status ->
            speechReady = status == TextToSpeech.SUCCESS
            if (speechReady) textToSpeech?.language = Locale("es", "ES")
        }
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        val downloadFilter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(updateDownloadReceiver, downloadFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(updateDownloadReceiver, downloadFilter)
        }
        downloadReceiverRegistered = true
        if (savedInstanceState == null) {
            loadNexusWebApp()
        } else {
            webView.restoreState(savedInstanceState)
        }
        syncNexusWebAppFromGitHub()
        if (intent?.action == ACTION_CAPTURE_SCREEN) requestScreenCaptureConsent()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_CAPTURE_SCREEN) requestScreenCaptureConsent()
    }

    private fun requestScreenCaptureConsent() {
        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
            startActivityForResult(manager.createScreenCaptureIntent(), SCREEN_CAPTURE_REQUEST_CODE)
        } catch (_: Exception) {
            android.widget.Toast.makeText(this, "No se pudo solicitar permiso de captura.", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    // The HTML/JS layer can update independently from the installed APK.
    // Cached files stay inside the app sandbox; bundled assets remain the offline fallback.
    private fun webUpdateDirectory(): File = File(filesDir, "web-update")

    private fun loadNexusWebApp() {
        val directory = webUpdateDirectory()
        val index = File(directory, "index.html")
        val training = File(directory, "entrenamiento.txt")
        if (index.isFile && training.isFile && index.length() > 1000L) {
            webView.loadUrl(Uri.fromFile(index).toString())
        } else {
            webView.loadUrl("file:///android_asset/index.html")
        }
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun downloadWebAsset(path: String, destination: File, maxBytes: Long) {
        val allowed = setOf("index.html", "entrenamiento.txt")
        if (path !in allowed) throw IllegalArgumentException("Recurso web no permitido.")
        val address = "https://raw.githubusercontent.com/danielp3res2012-spec/NEXUS-AI/main/app/src/main/assets/$path"
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "NEXUS-AI-Android")
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("GitHub respondió HTTP $code al actualizar $path.")
            }
            val temp = File(destination.parentFile, destination.name + ".download")
            temp.delete()
            connection.inputStream.buffered().use { input ->
                temp.outputStream().buffered().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > maxBytes) throw IllegalStateException("El recurso $path supera el tamaño permitido.")
                        output.write(buffer, 0, count)
                    }
                    output.flush()
                }
            }
            if (!temp.isFile || temp.length() == 0L) {
                temp.delete()
                throw IllegalStateException("GitHub devolvió vacío: $path.")
            }
            if (destination.isFile && sha256Of(destination) == sha256Of(temp)) {
                temp.delete()
            } else {
                if (destination.exists() && !destination.delete()) {
                    temp.delete()
                    throw IllegalStateException("No se pudo reemplazar $path.")
                }
                if (!temp.renameTo(destination)) {
                    temp.delete()
                    throw IllegalStateException("No se pudo guardar $path.")
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun syncNexusWebAppFromGitHub() {
        Thread {
            try {
                val directory = webUpdateDirectory()
                if (!directory.exists() && !directory.mkdirs()) {
                    throw IllegalStateException("No se pudo crear el almacenamiento de actualizaciones.")
                }
                val index = File(directory, "index.html")
                val training = File(directory, "entrenamiento.txt")
                val stagedIndex = File(directory, "index.html.staged")
                val stagedTraining = File(directory, "entrenamiento.txt.staged")
                val backupIndex = File(directory, "index.html.backup")
                val backupTraining = File(directory, "entrenamiento.txt.backup")
                val beforeIndex = if (index.isFile) sha256Of(index) else ""
                val beforeTraining = if (training.isFile) sha256Of(training) else ""
                // Stage both files first. Never replace the active pair with a partial download.
                downloadWebAsset("index.html", stagedIndex, 2_000_000L)
                downloadWebAsset("entrenamiento.txt", stagedTraining, 10_000_000L)
                val changed = beforeIndex != sha256Of(stagedIndex) || beforeTraining != sha256Of(stagedTraining)
                if (changed) {
                    backupIndex.delete()
                    backupTraining.delete()
                    if (index.exists() && !index.renameTo(backupIndex)) {
                        throw IllegalStateException("No se pudo respaldar la interfaz anterior.")
                    }
                    if (training.exists() && !training.renameTo(backupTraining)) {
                        if (backupIndex.exists()) backupIndex.renameTo(index)
                        throw IllegalStateException("No se pudo respaldar la base anterior.")
                    }
                    val indexInstalled = stagedIndex.renameTo(index)
                    val trainingInstalled = stagedTraining.renameTo(training)
                    if (!indexInstalled || !trainingInstalled) {
                        index.delete()
                        training.delete()
                        if (backupIndex.exists()) backupIndex.renameTo(index)
                        if (backupTraining.exists()) backupTraining.renameTo(training)
                        throw IllegalStateException("No se pudo activar el paquete web nuevo.")
                    }
                    backupIndex.delete()
                    backupTraining.delete()
                    if (!isFinishing) {
                        runOnUiThread {
                            if (!isFinishing) loadNexusWebApp()
                        }
                    }
                } else {
                    stagedIndex.delete()
                    stagedTraining.delete()
                }
            } catch (_: Exception) {
                // Keep the last known-good cached version or bundled assets when offline.
            }
        }.start()
    }

    private fun tryInstallDownloadedUpdate() {
        val prefs = getSharedPreferences("nexus_updates", MODE_PRIVATE)
        val downloadId = prefs.getLong("pending_download_id", -1L)
        if (downloadId < 0L) return
        val manager = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
        val cursor = manager.query(DownloadManager.Query().setFilterById(downloadId)) ?: return
        cursor.use {
            if (!it.moveToFirst()) return
            val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            if (status != DownloadManager.STATUS_SUCCESSFUL) return
        }
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            startActivity(Intent(
                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")
            ))
            return
        }
        val apkUri = manager.getUriForDownloadedFile(downloadId) ?: return
        prefs.edit().remove("pending_download_id").apply()
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(installIntent)
    }

    private fun localModelFile(): File =
        File(getExternalFilesDir(null) ?: filesDir, "Qwen3-0.6B.litertlm")

    private fun verifyDownloadedLocalModel() {
        val prefs = getSharedPreferences("nexus_local_model", MODE_PRIVATE)
        val id = prefs.getLong("download_id", -1L)
        val manager = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
        val cursor = manager.query(DownloadManager.Query().setFilterById(id)) ?: return
        var successful = false
        cursor.use {
            if (it.moveToFirst()) {
                successful = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) ==
                    DownloadManager.STATUS_SUCCESSFUL
            }
        }
        if (!successful) {
            runOnUiThread { webView.evaluateJavascript("window.nexusLocalModelStatus('La descarga del modelo no terminó correctamente.');", null) }
            return
        }
        Thread {
            try {
                val file = localModelFile()
                if (!file.isFile || file.length() !in 600_000_000L..700_000_000L) {
                    throw IllegalStateException("El archivo descargado tiene un tamaño inesperado.")
                }
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().buffered().use { input ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                if (hash != MODEL_SHA256) {
                    file.delete()
                    throw IllegalStateException("La verificación SHA-256 falló; se eliminó el archivo incompleto.")
                }
                runOnUiThread {
                    webView.evaluateJavascript(
                        "window.nexusLocalModelStatus('Modelo descargado y verificado. Pulsa Cargar modelo local.');",
                        null
                    )
                }
                prefs.edit().remove("download_id").apply()
            } catch (e: Exception) {
                runOnUiThread {
                    webView.evaluateJavascript(
                        "window.nexusLocalModelStatus(" + JSONObject.quote(e.message ?: "Error al verificar el modelo") + ");",
                        null
                    )
                }
            }
        }.start()
    }

    private fun startLocalModelDownload(): String {
        val target = localModelFile()
        if (target.exists() && target.length() in 600_000_000L..700_000_000L) {
            return "El archivo del modelo ya está descargado. Pulsa Cargar modelo local."
        }
        val stats = android.os.StatFs((getExternalFilesDir(null) ?: filesDir).absolutePath)
        if (stats.availableBytes < 1_200_000_000L) {
            return "No hay suficiente espacio libre. Se recomienda tener al menos 1,2 GB disponibles antes de descargar el modelo."
        }
        return try {
            val uri = Uri.parse("https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm")
            val request = DownloadManager.Request(uri)
                .setTitle("Modelo local de NEXUS AI (614 MB)")
                .setDescription("Descarga opcional. Puede tardar y consume datos.")
                .setMimeType("application/octet-stream")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(false)
                .setDestinationInExternalFilesDir(this, null, "Qwen3-0.6B.litertlm")
            val id = (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
            getSharedPreferences("nexus_local_model", MODE_PRIVATE).edit()
                .putLong("download_id", id).apply()
            "Descarga iniciada. Android mostrará el progreso en las notificaciones."
        } catch (_: Exception) {
            "No se pudo iniciar la descarga del modelo local."
        }
    }


    private fun startLocalModelDownloadWithAdm(): String {
        return try {
            val uri = Uri.parse(MODEL_URL)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/octet-stream")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(Intent.createChooser(intent, "Descargar modelo con ADM"))
            "Elige ADM si aparece. Cuando termine, vuelve a NEXUS y pulsa Importar modelo descargado."
        } catch (_: Exception) {
            "No se pudo abrir una aplicación de descargas. Usa la descarga normal de NEXUS."
        }
    }

    private fun chooseDownloadedModel(): String {
        return try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/octet-stream"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivityForResult(intent, IMPORT_MODEL_REQUEST_CODE)
            "Selecciona Qwen3-0.6B.litertlm desde Descargas o la carpeta de ADM."
        } catch (_: Exception) {
            "No se pudo abrir el selector de archivos de Android."
        }
    }

    private fun importAndVerifyModel(source: Uri) {
        Thread {
            val target = localModelFile()
            val temp = File(target.parentFile, target.name + ".part")
            try {
                val stats = android.os.StatFs((getExternalFilesDir(null) ?: filesDir).absolutePath)
                if (stats.availableBytes < 1_200_000_000L) {
                    throw IllegalStateException("Se recomienda disponer de 1,2 GB libres para importar y verificar el modelo.")
                }
                runOnUiThread { webView.evaluateJavascript("window.nexusLocalModelStatus('Copiando archivo desde ADM…');", null) }
                val input = contentResolver.openInputStream(source)
                    ?: throw IllegalStateException("Android no pudo abrir el archivo seleccionado.")
                input.buffered().use { from ->
                    temp.outputStream().buffered().use { to ->
                        val buffer = ByteArray(1024 * 1024)
                        var copied = 0L
                        while (true) {
                            val count = from.read(buffer)
                            if (count < 0) break
                            to.write(buffer, 0, count)
                            copied += count
                            if (copied > 700_000_000L) throw IllegalStateException("El archivo supera el tamaño esperado.")
                        }
                        to.flush()
                    }
                }
                if (temp.length() !in 600_000_000L..700_000_000L) {
                    throw IllegalStateException("El archivo seleccionado no tiene el tamaño esperado (600–700 MB).")
                }
                runOnUiThread { webView.evaluateJavascript("window.nexusLocalModelStatus('Verificando integridad SHA-256…');", null) }
                val digest = MessageDigest.getInstance("SHA-256")
                temp.inputStream().buffered().use { stream ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                if (hash != MODEL_SHA256) {
                    throw IllegalStateException("SHA-256 no coincide. Comprueba que ADM descargó el archivo oficial completo.")
                }
                if (target.exists() && !target.delete()) throw IllegalStateException("No se pudo reemplazar el modelo anterior.")
                if (!temp.renameTo(target)) throw IllegalStateException("No se pudo guardar el modelo importado.")
                runOnUiThread {
                    webView.evaluateJavascript("window.nexusLocalModelStatus('Modelo importado y verificado. Pulsa Cargar modelo local.');", null)
                }
            } catch (e: Exception) {
                temp.delete()
                runOnUiThread {
                    webView.evaluateJavascript("window.nexusLocalModelStatus(" + JSONObject.quote(e.message ?: "Error al importar el modelo.") + ");", null)
                }
            }
        }.start()
    }

    private fun startNexusBackgroundService() {
        val intent = Intent(this, NexusBackgroundService::class.java)
            .setAction(NexusBackgroundService.ACTION_START)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 4109) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) launchSpeechRecognition()
            else if (this::webView.isInitialized) webView.evaluateJavascript("window.nexusVoiceResult('');", null)
        }
        if (requestCode == NOTIFICATION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startNexusBackgroundService()
                if (this::webView.isInitialized) webView.evaluateJavascript(
                    "window.nexusBackgroundResult(true, 'Servicio activo. Verás una notificación permanente.');", null
                )
            } else if (this::webView.isInitialized) {
                webView.evaluateJavascript(
                    "window.nexusBackgroundResult(false, 'No se activó: concede permiso de notificaciones para mostrar el servicio.');", null
                )
            }
        }
    }

    private fun launchSpeechRecognition() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Habla con NEXUS AI")
            }
            startActivityForResult(intent, 4110)
        } catch (_: Exception) {
            if (this::webView.isInitialized) webView.evaluateJavascript("window.nexusVoiceResult('');", null)
        }
    }

    @Deprecated("Deprecated in Android API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == IMPORT_MODEL_REQUEST_CODE && resultCode == RESULT_OK && data?.data != null) {
            importAndVerifyModel(data.data!!)
        }
        if (requestCode == SCREEN_CAPTURE_REQUEST_CODE) {
            if (resultCode == RESULT_OK && data != null) {
                val capture = Intent(this, NexusScreenCaptureService::class.java).apply {
                    putExtra("result_code", resultCode)
                    putExtra("capture_data", data)
                }
                try {
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(capture) else startService(capture)
                    android.widget.Toast.makeText(this, "Captura autorizada. Procesando pantalla…", android.widget.Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    android.widget.Toast.makeText(this, "Android no permitió iniciar la captura.", android.widget.Toast.LENGTH_LONG).show()
                }
            } else {
                android.widget.Toast.makeText(this, "Captura cancelada. No se tomó ninguna imagen.", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        if (requestCode == 4110 && this::webView.isInitialized) {
            val spoken = if (resultCode == RESULT_OK) data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() else null
            webView.evaluateJavascript("window.nexusVoiceResult(" + JSONObject.quote(spoken ?: "") + ");", null)
        }
    }

    private inner class AppBridge {
        @JavascriptInterface
        fun speak(text: String): String {
            return try {
                val value = text.take(3000)
                if (speechReady && value.isNotBlank()) {
                    textToSpeech?.speak(value, TextToSpeech.QUEUE_FLUSH, null, "nexus-tts")
                    "Leyendo respuesta."
                } else "La voz todavía no está lista."
            } catch (_: Exception) { "No se pudo reproducir la voz." }
        }

        @JavascriptInterface
        fun listen(): String {
            return try {
                runOnUiThread {
                    if (Build.VERSION.SDK_INT >= 23 &&
                        checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                    ) {
                        requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 4109)
                    } else {
                        launchSpeechRecognition()
                    }
                }
                "Abriendo el reconocimiento de voz."
            } catch (_: Exception) { "No se pudo iniciar el reconocimiento de voz." }
        }

        @JavascriptInterface
        fun downloadLocalModel(): String = startLocalModelDownload()

        @JavascriptInterface
        fun downloadLocalModelWithAdm(): String {
            return try {
                runOnUiThread {
                    val message = startLocalModelDownloadWithAdm()
                    webView.evaluateJavascript("window.nexusLocalModelStatus(" + JSONObject.quote(message) + ");", null)
                }
                "Abriendo opciones de descarga para ADM."
            } catch (_: Exception) { "No se pudo abrir ADM." }
        }

        @JavascriptInterface
        fun importLocalModel(): String {
            return try {
                runOnUiThread {
                    val message = chooseDownloadedModel()
                    webView.evaluateJavascript("window.nexusLocalModelStatus(" + JSONObject.quote(message) + ");", null)
                }
                "Abriendo el selector de archivos."
            } catch (_: Exception) { "No se pudo abrir el selector de archivos." }
        }

        @JavascriptInterface
        fun loadLocalModel(): String {
            val file = localModelFile()
            if (!file.isFile || file.length() !in 600_000_000L..700_000_000L) {
                return "Primero descarga el modelo local (614 MB)."
            }
            localModel.load(file)
            return "Se está cargando el modelo local. La primera carga puede tardar."
        }

        @JavascriptInterface
        fun isLocalModelReady(): Boolean = this@MainActivity.localModel.isReady()

        @JavascriptInterface
        fun sendLocalModelMessage(message: String, requestId: String): String {
            if (message.isBlank() || message.length > 2000 || requestId.length > 80) return "Mensaje no válido."
            if (!localModel.isReady()) return "El modelo local no está cargado."
            localModel.send(message) { reply ->
                runOnUiThread {
                    webView.evaluateJavascript(
                        "window.nexusLocalModelReply(" + JSONObject.quote(requestId) + "," +
                            JSONObject.quote(reply) + ");", null
                    )
                }
            }
            return "OK"
        }

        @JavascriptInterface
        fun requestAnonymousCloudAI(modelName: String, message: String, requestId: String): String {
            val allowedModels = setOf("auto", "auto:fast", "auto:smart")
            if (modelName !in allowedModels || message.isBlank() || message.length > 4000 ||
                requestId.isBlank() || requestId.length > 80
            ) return "Solicitud de nube no válida. Comprueba el modelo y el mensaje."
            Thread {
                var connection: HttpURLConnection? = null
                try {
                    val address = "https://api.llmfaucet.dev/v1/chat/completions"
                    connection = (URL(address).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 20000
                        readTimeout = 90000
                        doOutput = true
                        setRequestProperty("User-Agent", "NEXUS-AI-Android")
                        setRequestProperty("Authorization", "Bearer free")
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty("Cache-Control", "no-cache")
                    }
                    val body = JSONObject()
                        .put("model", modelName)
                        .put("messages", JSONArray().put(
                            JSONObject().put("role", "user").put("content", message)
                        ))
                        .put("temperature", 0.7)
                        .put("max_tokens", 1200)
                        .put("stream", false)
                        .toString()
                    connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    if (code !in 200..299) {
                        val detail = try {
                            JSONObject(raw).optJSONObject("error")?.optString("message")
                                ?: JSONObject(raw).optString("message")
                        } catch (_: Exception) { null }
                        val fallback = when (code) {
                            401, 403 -> "El servicio rechazó la solicitud anónima."
                            429 -> "Se alcanzó el límite gratuito o hay demasiadas consultas. Inténtalo más tarde."
                            502, 503, 504 -> "La nube está temporalmente saturada o no disponible."
                            else -> "LLMFaucet respondió HTTP $code."
                        }
                        throw IllegalStateException(detail?.take(240)?.takeIf { it.isNotBlank() } ?: fallback)
                    }
                    val json = JSONObject(raw)
                    val choice = json.optJSONArray("choices")?.optJSONObject(0)
                    val answer = choice?.optJSONObject("message")?.optString("content").orEmpty()
                    if (answer.isBlank()) {
                        throw IllegalStateException("La nube no devolvió texto. Prueba de nuevo o cambia al modo local.")
                    }
                    runOnUiThread {
                        webView.evaluateJavascript(
                            "window.nexusOnlineReply(" + JSONObject.quote(requestId) + "," +
                                JSONObject.quote(answer) + ",null);", null
                        )
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        webView.evaluateJavascript(
                            "window.nexusOnlineReply(" + JSONObject.quote(requestId) + ",\"\"," +
                                JSONObject.quote(e.message ?: "No se pudo conectar con la nube.") + ");", null
                        )
                    }
                } finally {
                    connection?.disconnect()
                }
            }.start()
            return "REQUEST_STARTED"
        }

        @JavascriptInterface
        fun getAppVersion(): String {
            return try {
                packageManager.getPackageInfo(packageName, 0).versionName ?: "0.1.0"
            } catch (_: Exception) { "0.1.0" }
        }

        @JavascriptInterface
        fun startBackgroundService(): String {
            return try {
                runOnUiThread {
                    if (Build.VERSION.SDK_INT >= 33 &&
                        checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        requestPermissions(
                            arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                            NOTIFICATION_REQUEST_CODE
                        )
                    } else {
                        startNexusBackgroundService()
                        webView.evaluateJavascript(
                            "window.nexusBackgroundResult(true, 'Se solicitó iniciar el servicio. Comprueba la notificación de NEXUS.');",
                            null
                        )
                    }
                }
                "Solicitud de activación enviada a Android."
            } catch (_: Exception) {
                "Android no permitió iniciar el servicio en segundo plano."
            }
        }

        @JavascriptInterface
        fun stopBackgroundService(): String {
            return try {
                runOnUiThread {
                    startService(
                        Intent(this@MainActivity, NexusBackgroundService::class.java)
                            .setAction(NexusBackgroundService.ACTION_STOP)
                    )
                    webView.evaluateJavascript(
                        "window.nexusBackgroundResult(false, 'Se solicitó detener el servicio.');",
                        null
                    )
                }
                "Solicitud para detener NEXUS enviada."
            } catch (_: Exception) {
                "No se pudo detener el servicio en segundo plano."
            }
        }

        @JavascriptInterface
        fun isBackgroundServiceActive(): Boolean {
            return getSharedPreferences("nexus_background", MODE_PRIVATE)
                .getBoolean("active", false)
        }

        @JavascriptInterface
        fun downloadAndInstallUpdate(downloadUrl: String): String {
            return try {
                val uri = Uri.parse(downloadUrl)
                val path = uri.path.orEmpty()
                if (uri.scheme != "https" || uri.host != "github.com" ||
                    !path.contains("/releases/download/") ||
                    !path.endsWith(".apk", ignoreCase = true)
                ) return "Enlace de actualización no válido."
                val request = DownloadManager.Request(uri)
                    .setTitle("Actualización de NEXUS AI")
                    .setDescription("Descargando una versión firmada de NEXUS AI")
                    .setMimeType("application/vnd.android.package-archive")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setAllowedOverMetered(true)
                    .setAllowedOverRoaming(false)
                val id = (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
                getSharedPreferences("nexus_updates", MODE_PRIVATE).edit()
                    .putLong("pending_download_id", id).apply()
                "Descarga iniciada. Android mostrará una notificación al terminar."
            } catch (_: Exception) { "No se pudo iniciar la descarga de la actualización." }
        }
        @JavascriptInterface
        fun canDrawOverlays(): Boolean = Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(this@MainActivity)
        @JavascriptInterface
        fun requestOverlayPermission(): String {
            if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(this@MainActivity)) {
                return try {
                    runOnUiThread { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
                    "Activa «Mostrar sobre otras aplicaciones» para NEXUS y vuelve a la app."
                } catch (_: Exception) { "No se pudieron abrir los ajustes de superposición." }
            }
            return startFloatingOverlay()
        }
        @JavascriptInterface
        fun startFloatingOverlay(): String {
            if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(this@MainActivity)) return "Falta el permiso de superposición."
            return try {
                startService(Intent(this@MainActivity, NexusOverlayService::class.java).setAction(NexusOverlayService.ACTION_SHOW))
                "Burbuja flotante solicitada."
            } catch (_: Exception) { "No se pudo iniciar la burbuja flotante." }
        }
        @JavascriptInterface
        fun stopFloatingOverlay(): String {
            stopService(Intent(this@MainActivity, NexusOverlayService::class.java))
            return "Burbuja flotante detenida."
        }
        @JavascriptInterface
        fun isAccessibilityConnected(): Boolean = NexusAccessibilityService.isConnected()

        @JavascriptInterface
        fun openAccessibilitySettings(): String {
            return try {
                runOnUiThread {
                    startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
                "Se abrieron los ajustes de accesibilidad. Activa NEXUS AI en Servicios instalados."
            } catch (_: Exception) {
                "No se pudieron abrir los ajustes de accesibilidad."
            }
        }

        @JavascriptInterface
        fun readVisibleScreen(): String {
            return try {
                runOnUiThread {
                    val result = NexusAccessibilityService.readVisibleText()
                    webView.evaluateJavascript(
                        "window.nexusScreenResult(" + JSONObject.quote(result) + ");", null
                    )
                }
                "Leyendo los elementos accesibles de la pantalla…"
            } catch (_: Exception) {
                "No se pudo analizar la pantalla."
            }
        }

        @JavascriptInterface
        fun clickVisibleText(label: String): String {
            if (label.isBlank() || label.length > 120) return "Escribe un texto visible válido."
            return try {
                runOnUiThread {
                    val result = NexusAccessibilityService.clickVisibleText(label)
                    webView.evaluateJavascript(
                        "window.nexusActionResult(" + JSONObject.quote(result) + ");", null
                    )
                }
                "Buscando el elemento solicitado…"
            } catch (_: Exception) {
                "No se pudo enviar la acción."
            }
        }

        @JavascriptInterface
        fun tapScreenPoint(x: Int, y: Int, screenWidth: Int, screenHeight: Int): String {
            if (x < 0 || y < 0 || screenWidth <= 0 || screenHeight <= 0) return "Coordenadas no válidas."
            return try {
                runOnUiThread {
                    val result = NexusAccessibilityService.tapScreenPoint(x, y, screenWidth, screenHeight)
                    webView.evaluateJavascript(
                        "window.nexusActionResult(" + JSONObject.quote(result) + ");", null
                    )
                }
                "Enviando gesto táctil solicitado…"
            } catch (_: Exception) {
                "No se pudo enviar el gesto táctil."
            }
        }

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

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls()) {
            tryInstallDownloadedUpdate()
        }
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        if (downloadReceiverRegistered) {
            unregisterReceiver(updateDownloadReceiver)
            downloadReceiverRegistered = false
        }
        if (this::localModel.isInitialized) localModel.close()
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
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


/** Floating NEXUS mini-chat. It stays over the current app and only performs user-requested actions. */
class NexusOverlayService : android.app.Service() {
    private var captureReceiverRegistered = false
    @Volatile private var lastVisualFrameAt = 0L
    @Volatile private var lastCloudAnalysisAt = 0L
    @Volatile private var lastCloudAnalysisText = ""
    @Volatile private var visualAnalysisEnabled = true
    @Volatile private var assistModeEnabled = false
    private val captureReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action == ACTION_VISUAL_REPLY) {
                addLine(intent.getStringExtra("visual_reply") ?: "NEXUS no recibió respuesta.")
                return
            }
            if (intent?.action == ACTION_VISUAL_REPORT) {
                val report = intent.getStringExtra("visual_report").orEmpty()
                val now = android.os.SystemClock.elapsedRealtime()
                if (report.isNotBlank() && report != lastCloudAnalysisText && now - lastCloudAnalysisAt >= 10000L) {
                    lastCloudAnalysisText = report
                    lastCloudAnalysisAt = now
                    askCloud("Analiza esta pantalla con estos resultados de OCR y etiquetas visuales. " +
                        "Distingue hechos de inferencias, responde en español, indica incertidumbre y no inventes botones ni posiciones.\\n\\n" + report)
                }
                return
            }
            if (!visualAnalysisEnabled) return
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastVisualFrameAt < 2500L) return
            lastVisualFrameAt = now
            val bytes = if (android.os.Build.VERSION.SDK_INT >= 33) intent?.getByteArrayExtra("jpeg") else @Suppress("DEPRECATION") intent?.getByteArrayExtra("jpeg")
            if (bytes == null || bytes.isEmpty()) {
                addLine("No se pudo obtener la imagen de la pantalla.")
                return
            }
            addLine("Captura recibida. Analizando imagen y texto localmente; no se sube la imagen.")
            val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bitmap == null) {
                addLine("No se pudo abrir la imagen capturada.")
                return
            }
            val image = com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap, 0)
            val recognizer = com.google.mlkit.vision.text.TextRecognition.getClient(
                com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS
            )
            val labeler = com.google.mlkit.vision.label.ImageLabeling.getClient(
                com.google.mlkit.vision.label.defaults.ImageLabelerOptions.DEFAULT_OPTIONS
            )
            val finished = AtomicInteger(0)
            var recognizedText = ""
            var recognizedLabels = ""
            fun completeOne() {
                if (finished.incrementAndGet() != 2) return
                try { recognizer.close() } catch (_: Exception) {}
                try { labeler.close() } catch (_: Exception) {}
                try { bitmap.recycle() } catch (_: Exception) {}
                val report = buildString {
                    append("ETIQUETAS VISUALES (reconocimiento local):\n")
                    append(recognizedLabels.ifBlank { "No se detectaron etiquetas claras." })
                    append("\n\nTEXTO LEÍDO EN PANTALLA (OCR):\n")
                    append(recognizedText.ifBlank { "No se encontró texto legible." })
                }.take(2600)
                addLine(report)
                val request = android.content.Intent(ACTION_VISUAL_REPORT)
                    .setPackage(packageName)
                    .putExtra("visual_report", report)
                sendBroadcast(request)
            }
            recognizer.process(image)
                .addOnSuccessListener { result -> recognizedText = result.text.take(1800); completeOne() }
                .addOnFailureListener { completeOne() }
            labeler.process(image)
                .addOnSuccessListener { labels ->
                    recognizedLabels = labels.sortedByDescending { it.confidence }
                        .take(8)
                        .joinToString("\n") { it.text + " (" + (it.confidence * 100).toInt() + "%)" }
                    completeOne()
                }
                .addOnFailureListener { completeOne() }
        }
    }
    companion object {
        const val ACTION_SHOW = "ai.nexus.mobile.SHOW_OVERLAY"
        const val ACTION_VISUAL_REPORT = "ai.nexus.mobile.VISUAL_REPORT"
        const val ACTION_VISUAL_REPLY = "ai.nexus.mobile.VISUAL_REPLY"
    }
    private var wm: android.view.WindowManager? = null
    private var root: android.widget.FrameLayout? = null
    private var bubble: android.widget.TextView? = null
    private var panel: android.widget.LinearLayout? = null
    private var transcript: android.widget.TextView? = null
    private var input: android.widget.EditText? = null
    private var windowParams: android.view.WindowManager.LayoutParams? = null
    private var expanded = false
    private val blue = android.graphics.Color.rgb(49, 95, 187)
    private val white = android.graphics.Color.WHITE

    override fun onCreate() {
        super.onCreate()
        val filter = android.content.IntentFilter().apply {
            addAction(NexusScreenCaptureService.ACTION_CAPTURED)
            addAction(ACTION_VISUAL_REPLY)
            addAction(ACTION_VISUAL_REPORT)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(captureReceiver, filter, android.content.Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(captureReceiver, filter)
        captureReceiverRegistered = true
    }

    override fun onBind(intent: android.content.Intent?): android.os.IBinder? = null
    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SHOW) showFloatingAssistant()
        return START_NOT_STICKY
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, radius: Int = 14): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            setStroke(dp(1), android.graphics.Color.rgb(75, 103, 148))
        }

    private fun addLine(message: String, isUser: Boolean = false) {
        val target = transcript ?: return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            target.append(if (isUser) "\n\nTÚ: " else "\n\nNEXUS: ")
            target.append(message)
            (target.parent as? android.widget.ScrollView)?.post {
                (target.parent as? android.widget.ScrollView)?.fullScroll(android.view.View.FOCUS_DOWN)
            }
        }
    }

    private fun showFloatingAssistant() {
        if (root != null) return
        if (android.os.Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(this)) {
            stopSelf(); return
        }
        wm = getSystemService(WINDOW_SERVICE) as android.view.WindowManager
        val container = android.widget.FrameLayout(this)
        root = container
        val bubbleView = android.widget.TextView(this).apply {
            text = "N"
            textSize = 19f
            setTextColor(white)
            gravity = android.view.Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(blue)
                setStroke(dp(2), android.graphics.Color.rgb(131, 169, 255))
            }
            contentDescription = "Abrir panel flotante NEXUS"
            elevation = dp(8).toFloat()
        }
        bubble = bubbleView
        val card = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
            background = rounded(android.graphics.Color.rgb(16, 27, 45), 18)
            elevation = dp(12).toFloat()
            visibility = android.view.View.GONE
        }
        panel = card
        val top = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val title = android.widget.TextView(this).apply {
            text = "NEXUS AI · ASISTENTE"
            textSize = 13f; setTextColor(white); setTypeface(null, android.graphics.Typeface.BOLD)
        }
        val minimize = android.widget.TextView(this).apply {
            text = " — "
            textSize = 22f; setTextColor(white); gravity = android.view.Gravity.CENTER
            setPadding(dp(10), 0, dp(4), 0)
            setOnClickListener { collapsePanel() }
        }
        val close = android.widget.TextView(this).apply {
            text = " ✕ "
            textSize = 18f; setTextColor(white); gravity = android.view.Gravity.CENTER
            setPadding(dp(8), 0, 0, 0)
            setOnClickListener { stopSelf() }
        }
        top.addView(title, android.widget.LinearLayout.LayoutParams(0, dp(36), 1f))
        top.addView(minimize, android.widget.LinearLayout.LayoutParams(dp(40), dp(36)))
        top.addView(close, android.widget.LinearLayout.LayoutParams(dp(36), dp(36)))
        card.addView(top)

        val scroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            background = rounded(android.graphics.Color.rgb(10, 18, 31), 12)
        }
        val log = android.widget.TextView(this).apply {
            text = "NEXUS: Estoy encima de tu aplicación. Escribe una pregunta o pulsa «Analizar pantalla»."
            textSize = 13f; setTextColor(android.graphics.Color.rgb(222, 233, 250))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        transcript = log
        scroll.addView(log)
        card.addView(scroll, android.widget.LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(190)
        ).apply { topMargin = dp(7) })

        val field = android.widget.EditText(this).apply {
            hint = "Pregunta a NEXUS…"
            setHintTextColor(android.graphics.Color.LTGRAY)
            setTextColor(white)
            textSize = 14f
            maxLines = 3
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = rounded(android.graphics.Color.rgb(29, 43, 65), 12)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
        }
        input = field
        card.addView(field, android.widget.LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { topMargin = dp(8) })

        val actions = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
        }
        fun actionButton(label: String, onClick: () -> Unit): android.widget.TextView =
            android.widget.TextView(this).apply {
                text = label; textSize = 12f; setTextColor(white)
                gravity = android.view.Gravity.CENTER
                setPadding(dp(7), dp(10), dp(7), dp(10))
                background = rounded(android.graphics.Color.rgb(35, 59, 94), 10)
                setOnClickListener { onClick() }
            }
        val send = actionButton("Enviar") { sendQuestion() }
        val analyze = actionButton("▶ Asistir") {
            assistModeEnabled = true
            visualAnalysisEnabled = true
            addLine("Asistencia visual activada. NEXUS observará la pantalla periódicamente y explicará lo que reconoce. Las acciones táctiles automáticas no se ejecutan sin una orden y confirmación.")
            requestVisualCapture()
        }
        val stopCapture = actionButton("Detener") {
            assistModeEnabled = false
            visualAnalysisEnabled = false
            try { startService(android.content.Intent(this, NexusScreenCaptureService::class.java).setAction(NexusScreenCaptureService.ACTION_STOP)) } catch (_: Exception) {}
            addLine("Compartir pantalla y análisis detenidos.")
        }
        val open = actionButton("App completa") { openMainApp() }
        actions.addView(send, android.widget.LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(4) })
        actions.addView(analyze, android.widget.LinearLayout.LayoutParams(0, dp(42), 1.15f).apply { rightMargin = dp(4) })
        actions.addView(stopCapture, android.widget.LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(4) })
        actions.addView(open, android.widget.LinearLayout.LayoutParams(0, dp(42), 1f))
        card.addView(actions, android.widget.LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
        ).apply { topMargin = dp(8) })

        container.addView(card, android.widget.FrameLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.TOP
        ).apply { leftMargin = dp(10); rightMargin = dp(10); topMargin = dp(0) })
        container.addView(bubbleView, android.widget.FrameLayout.LayoutParams(dp(54), dp(54),
            android.view.Gravity.BOTTOM or android.view.Gravity.END))

        val type = if (android.os.Build.VERSION.SDK_INT >= 26)
            android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else android.view.WindowManager.LayoutParams.TYPE_PHONE
        val display = resources.displayMetrics
        val params = android.view.WindowManager.LayoutParams(
            dp(54), dp(54), type,
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.LEFT
            x = (display.widthPixels - dp(70)).coerceAtLeast(0)
            y = (display.heightPixels - dp(170)).coerceAtLeast(dp(40))
        }
        windowParams = params

        var downX = 0f; var downY = 0f; var moved = false
        bubbleView.setOnTouchListener { _, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = event.rawX; downY = event.rawY; moved = false; true }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX; val dy = event.rawY - downY
                    if (kotlin.math.abs(dx) > dp(5) || kotlin.math.abs(dy) > dp(5)) moved = true
                    if (moved) {
                        val lp = windowParams ?: return@setOnTouchListener true
                        val bounds = resources.displayMetrics
                        lp.x = (lp.x + dx.toInt()).coerceIn(0, (bounds.widthPixels - dp(54)).coerceAtLeast(0))
                        lp.y = (lp.y + dy.toInt()).coerceIn(dp(24), (bounds.heightPixels - dp(54)).coerceAtLeast(dp(24)))
                        try { wm?.updateViewLayout(root, lp) } catch (_: Exception) {}
                        downX = event.rawX; downY = event.rawY
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP -> { if (!moved) expandPanel(); true }
                else -> true
            }
        }
        try { wm?.addView(container, params) } catch (_: Exception) { root = null; stopSelf() }
    }

    private fun expandPanel() {
        if (root == null || expanded) return
        expanded = true
        panel?.visibility = android.view.View.VISIBLE
        bubble?.visibility = android.view.View.GONE
        val params = windowParams ?: return
        params.width = (resources.displayMetrics.widthPixels - dp(20)).coerceAtLeast(dp(260))
        params.height = android.view.WindowManager.LayoutParams.WRAP_CONTENT
        params.gravity = android.view.Gravity.TOP or android.view.Gravity.LEFT
        params.x = dp(10)
        params.y = dp(32)
        params.flags = android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        try { wm?.updateViewLayout(root, params) } catch (_: Exception) {}
    }

    private fun collapsePanel() {
        expanded = false
        panel?.visibility = android.view.View.GONE
        bubble?.visibility = android.view.View.VISIBLE
        val params = windowParams ?: return
        params.width = dp(54)
        params.height = dp(54)
        params.x = params.x.coerceIn(0, (resources.displayMetrics.widthPixels - dp(54)).coerceAtLeast(0))
        params.y = params.y.coerceIn(dp(24), (resources.displayMetrics.heightPixels - dp(54)).coerceAtLeast(dp(24)))
        params.gravity = android.view.Gravity.TOP or android.view.Gravity.LEFT
        params.flags = android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        try { wm?.updateViewLayout(root, params) } catch (_: Exception) {}
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        input?.let { imm.hideSoftInputFromWindow(it.windowToken, 0) }
    }

    private fun sendQuestion() {
        val question = input?.text?.toString()?.trim().orEmpty()
        if (question.isBlank()) { addLine("Escribe primero tu pregunta."); return }
        input?.setText("")
        addLine(question, true)
        when {
            question.startsWith("/pulsar ", ignoreCase = true) -> {
                val target = question.substringAfter(' ').trim()
                if (target.isBlank() || target.length > 120) {
                    addLine("Uso: /pulsar texto visible del botón. Solo se pulsan controles que Android exponga mediante accesibilidad.")
                    return
                }
                addLine("Buscando el control «$target»…")
                Thread { addLine(NexusAccessibilityService.clickVisibleText(target)) }.start()
            }
            question.startsWith("/tocar ", ignoreCase = true) -> {
                val point = question.substringAfter(' ').split(",").map { it.trim().toIntOrNull() }
                if (point.size != 2 || point.any { it == null }) {
                    addLine("Uso: /tocar x,y. Envía un único toque en las coordenadas indicadas.")
                    return
                }
                val metrics = resources.displayMetrics
                addLine(NexusAccessibilityService.tapScreenPoint(point[0]!!, point[1]!!, metrics.widthPixels, metrics.heightPixels))
            }
            question.equals("/leer", ignoreCase = true) || question.equals("leer pantalla", ignoreCase = true) -> {
                val visible = NexusAccessibilityService.readVisibleText()
                addLine("Texto accesible de pantalla:\\n" + visible.take(2400))
                askCloud("Analiza este contenido visible, responde en español y no inventes datos.\\n\\n" + visible.take(2400))
            }
            else -> askCloud(question)
        }
    }

    private fun requestVisualCapture() {
        visualAnalysisEnabled = true
        addLine("Solicitando permiso de captura de Android. La captura seguirá activa hasta que pulses Detener o Android la revoque.")
        try {
            val launch = android.content.Intent(this, MainActivity::class.java).apply {
                action = MainActivity.ACTION_CAPTURE_SCREEN
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(launch)
        } catch (_: Exception) {
            addLine("No se pudo abrir el permiso de captura. Pulsa «App completa» e inténtalo de nuevo.")
        }
    }

    private fun analyzeVisibleScreen() {
        val visible = try { NexusAccessibilityService.readVisibleText() } catch (_: Exception) { "" }
        if (visible.isBlank() || visible.contains("no está conectado", true)) {
            addLine("No pude leer texto accesible de esta pantalla. Activa el servicio de accesibilidad de NEXUS en Android. Algunos juegos no exponen sus elementos a accesibilidad.")
            return
        }
        addLine("Analizar el texto visible:\n" + visible.take(1800), true)
        askCloud("Analiza el estado actual de la aplicación o juego usando únicamente este texto visible. Explica qué parece estar ocurriendo y qué opciones prudentes tiene el usuario. No afirmes ver gráficos ni datos que no aparecen aquí.\n\nTEXTO DE PANTALLA:\n" + visible.take(1800))
    }

    private fun askCloud(prompt: String) {
        addLine("Estoy trabajando…")
        Thread {
            var connection: java.net.HttpURLConnection? = null
            try {
                connection = (java.net.URL("https://api.llmfaucet.dev/v1/chat/completions")
                    .openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 18000
                    readTimeout = 70000
                    doOutput = true
                    setRequestProperty("User-Agent", "NEXUS-AI-Android")
                    setRequestProperty("Authorization", "Bearer free")
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "application/json")
                }
                val body = org.json.JSONObject()
                    .put("model", "auto:smart")
                    .put("messages", org.json.JSONArray().put(
                        org.json.JSONObject().put("role", "user").put("content", prompt.take(4000))
                    ))
                    .put("temperature", 0.6)
                    .put("max_tokens", 900)
                    .put("stream", false)
                    .toString()
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    val detail = try { org.json.JSONObject(raw).optJSONObject("error")?.optString("message") } catch (_: Exception) { null }
                    throw IllegalStateException(detail?.takeIf { it.isNotBlank() } ?: when (code) {
                        429 -> "Se alcanzó el límite gratuito. Inténtalo más tarde."
                        401, 403 -> "El servicio gratuito rechazó la solicitud."
                        else -> "La nube respondió HTTP $code."
                    })
                }
                val answer = org.json.JSONObject(raw).optJSONArray("choices")
                    ?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty()
                if (answer.isBlank()) throw IllegalStateException("La IA no devolvió una respuesta.")
                addLine(answer.take(5000))
            } catch (e: Exception) {
                addLine("No pude responder: " + (e.message ?: "error de conexión") +
                    "\nComprueba Internet o usa la aplicación completa para consultar el modo local.")
            } finally { connection?.disconnect() }
        }.start()
    }

    private fun openMainApp() {
        try {
            val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
            launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            startActivity(launch)
        } catch (_: Exception) { addLine("No se pudo abrir NEXUS completo.") }
    }

    override fun onDestroy() {
        if (captureReceiverRegistered) {
            try { unregisterReceiver(captureReceiver) } catch (_: Exception) {}
            captureReceiverRegistered = false
        }
        try { root?.let { wm?.removeView(it) } } catch (_: Exception) {}
        root = null; bubble = null; panel = null; transcript = null; input = null; wm = null
        super.onDestroy()
    }
}

/** Keeps a user-authorized MediaProjection session active and samples frames until explicitly stopped. */
class NexusScreenCaptureService : android.app.Service() {
    companion object {
        const val ACTION_CAPTURED = "ai.nexus.mobile.SCREEN_CAPTURED"
        const val ACTION_STOP = "ai.nexus.mobile.STOP_SCREEN_CAPTURE"
        private const val NOTIFICATION_ID = 7312
        private const val CHANNEL_ID = "nexus_screen_capture"
    }

    private var projection: android.media.projection.MediaProjection? = null
    private var virtualDisplay: android.hardware.display.VirtualDisplay? = null
    private var reader: android.media.ImageReader? = null
    private var worker: android.os.HandlerThread? = null
    private var stopped = false
    private var lastBroadcastAt = 0L

    override fun onBind(intent: android.content.Intent?): android.os.IBinder? = null

    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            return START_NOT_STICKY
        }
        if (projection != null) return START_STICKY
        val resultCode = intent?.getIntExtra("result_code", android.app.Activity.RESULT_CANCELED)
            ?: android.app.Activity.RESULT_CANCELED
        val data = intent?.getParcelableExtra<android.content.Intent>("capture_data")
        if (resultCode != android.app.Activity.RESULT_OK || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            createCaptureNotification()
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, buildNotification(),
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else startForeground(NOTIFICATION_ID, buildNotification())

            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, data)
            val metrics = resources.displayMetrics
            val width = metrics.widthPixels.coerceAtLeast(1)
            val height = metrics.heightPixels.coerceAtLeast(1)
            val density = metrics.densityDpi
            worker = android.os.HandlerThread("NexusScreenCapture").also { it.start() }
            val handler = android.os.Handler(worker!!.looper)
            reader = android.media.ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 2)
            reader!!.setOnImageAvailableListener({ source ->
                val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * width
                    val padded = android.graphics.Bitmap.createBitmap(
                        width + rowPadding / pixelStride, height, android.graphics.Bitmap.Config.ARGB_8888
                    )
                    padded.copyPixelsFromBuffer(buffer)
                    val full = android.graphics.Bitmap.createBitmap(padded, 0, 0, width, height)
                    padded.recycle()
                    val maxSide = 1280
                    val scale = minOf(1f, maxSide.toFloat() / maxOf(width, height))
                    val output = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(
                        full, (width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1), true
                    ) else full
                    val bytes = java.io.ByteArrayOutputStream().use { stream ->
                        output.compress(android.graphics.Bitmap.CompressFormat.JPEG, 78, stream)
                        stream.toByteArray()
                    }
                    if (output !== full) output.recycle()
                    full.recycle()
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastBroadcastAt >= 2500L && !stopped) {
                        lastBroadcastAt = now
                        val result = android.content.Intent(ACTION_CAPTURED).setPackage(packageName)
                            .putExtra("jpeg", bytes)
                        sendBroadcast(result)
                    }
                } catch (_: Exception) {
                    // Keep the projection alive; the next frame may still be usable.
                } finally {
                    image.close()
                }
            }, handler)
            projection!!.registerCallback(object : android.media.projection.MediaProjection.Callback() {
                override fun onStop() { stopCapture() }
            }, handler)
            virtualDisplay = projection!!.createVirtualDisplay(
                "NEXUS-screen-capture", width, height, density,
                android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader!!.surface, null, handler
            )
        } catch (_: Exception) {
            sendBroadcast(android.content.Intent(ACTION_CAPTURED).setPackage(packageName))
            stopCapture()
        }
        return START_NOT_STICKY
    }

    private fun createCaptureNotification() {
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(android.app.NotificationManager::class.java)
            manager.createNotificationChannel(android.app.NotificationChannel(
                CHANNEL_ID, "Captura visual de NEXUS", android.app.NotificationManager.IMPORTANCE_LOW
            ))
        }
    }

    private fun buildNotification(): android.app.Notification {
        val builder = if (android.os.Build.VERSION.SDK_INT >= 26)
            android.app.Notification.Builder(this, CHANNEL_ID) else android.app.Notification.Builder(this)
        val stopIntent = android.content.Intent(this, NexusScreenCaptureService::class.java).setAction(ACTION_STOP)
        val stopPending = android.app.PendingIntent.getService(
            this, 7313, stopIntent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                (if (android.os.Build.VERSION.SDK_INT >= 23) android.app.PendingIntent.FLAG_IMMUTABLE else 0)
        )
        return builder.setContentTitle("NEXUS AI · pantalla compartida")
            .setContentText("Captura activa. Pulsa Detener para finalizar.")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .addAction(android.R.drawable.ic_media_pause, "Detener", stopPending)
            .setOngoing(true)
            .build()
    }

    @Synchronized
    private fun stopCapture() {
        if (stopped) return
        stopped = true
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { reader?.close() } catch (_: Exception) {}
        reader = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        try { worker?.quitSafely() } catch (_: Exception) {}
        worker = null
        if (android.os.Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }
}
