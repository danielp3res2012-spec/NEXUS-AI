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

// Web interface and knowledge-base updates are delivered from GitHub without reinstalling the APK.
class MainActivity : Activity() {
    private lateinit var webView: WebView
    private var downloadReceiverRegistered = false
    private var textToSpeech: TextToSpeech? = null
    private var speechReady = false
    private lateinit var localModel: NexusLocalModel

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


/** Draggable user-invoked bubble. Tapping it reopens NEXUS; it does not inject game actions. */
class NexusOverlayService : android.app.Service() {
    companion object { const val ACTION_SHOW = "ai.nexus.mobile.SHOW_OVERLAY" }
    private var wm: android.view.WindowManager? = null
    private var bubble: android.widget.TextView? = null
    override fun onBind(intent: android.content.Intent?): android.os.IBinder? = null
    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SHOW) showBubble()
        return START_NOT_STICKY
    }
    private fun showBubble() {
        if (bubble != null) return
        if (android.os.Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(this)) { stopSelf(); return }
        wm = getSystemService(WINDOW_SERVICE) as android.view.WindowManager
        val view = android.widget.TextView(this).apply {
            text = "N"; textSize = 19f; setTextColor(android.graphics.Color.WHITE)
            gravity = android.view.Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(android.graphics.Color.rgb(49,95,187))
                setStroke((2 * resources.displayMetrics.density).toInt(), android.graphics.Color.rgb(131,169,255))
            }
            contentDescription = "Abrir NEXUS AI"
        }
        val type = if (android.os.Build.VERSION.SDK_INT >= 26) android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else android.view.WindowManager.LayoutParams.TYPE_PHONE
        val lp = android.view.WindowManager.LayoutParams(
            (54 * resources.displayMetrics.density).toInt(), (54 * resources.displayMetrics.density).toInt(),
            type, android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply { gravity = android.view.Gravity.TOP or android.view.Gravity.END; x = 12; y = 180 }
        var rawX = 0f; var rawY = 0f; var originX = 0; var originY = 0
        view.setOnTouchListener { v, e ->
            when (e.action) {
                android.view.MotionEvent.ACTION_DOWN -> { rawX=e.rawX; rawY=e.rawY; originX=lp.x; originY=lp.y; true }
                android.view.MotionEvent.ACTION_MOVE -> {
                    lp.x=(originX+rawX-e.rawX).toInt(); lp.y=(originY+e.rawY-rawY).toInt()
                    try { wm?.updateViewLayout(v,lp) } catch (_:Exception) {}
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    if (kotlin.math.abs(e.rawX-rawX)<12 && kotlin.math.abs(e.rawY-rawY)<12) {
                        packageManager.getLaunchIntentForPackage(packageName)?.let {
                            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            startActivity(it)
                        }
                    }; true
                }
                else -> true
            }
        }
        try { wm?.addView(view,lp); bubble=view } catch (_:Exception) { stopSelf() }
    }
    override fun onDestroy() {
        try { bubble?.let { wm?.removeView(it) } } catch (_:Exception) {}
        bubble=null; wm=null; super.onDestroy()
    }
}
