package ai.nexus.mobile

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import java.io.File
import java.util.concurrent.Executors

/**
 * Owns one LiteRT-LM Engine and Conversation on a single worker thread.
 * The model is stored outside the APK in app-specific external files.
 */
class NexusLocalModel(context: Context, private val onState: (String) -> Unit) {
    private val appContext = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor()
    private var engine: Engine? = null
    private var conversation: Conversation? = null
    @Volatile private var ready = false

    fun isReady(): Boolean = ready

    fun load(modelFile: File) {
        worker.execute {
            if (ready) {
                onState("El modelo local ya está cargado.")
                return@execute
            }
            var candidate: Engine? = null
            var initialized = false
            try {
                if (!modelFile.isFile || modelFile.length() < 600_000_000L) {
                    onState("No se encontró el archivo completo del modelo local.")
                    return@execute
                }
                onState("Cargando el modelo local. La primera carga puede tardar.")
                candidate = Engine(
                    EngineConfig(
                        modelPath = modelFile.absolutePath,
                        backend = Backend.CPU(),
                        cacheDir = appContext.cacheDir.absolutePath
                    )
                )
                candidate.initialize()
                initialized = true
                val chat = candidate.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(
                            "Eres NEXUS AI, un asistente útil y preciso. Responde en español. " +
                            "Si no sabes algo, dilo claramente y no inventes información. " +
                            "No afirmes que puedes controlar el teléfono si no tienes esa función."
                        )
                    )
                )
                engine = candidate
                conversation = chat
                ready = true
                onState("Modelo local listo.")
            } catch (e: Exception) {
                if (initialized) {
                    try { candidate?.close() } catch (_: Exception) {}
                }
                onState("No se pudo cargar el modelo local: " + (e.message ?: "error del motor"))
            }
        }
    }

    fun send(message: String, onReply: (String) -> Unit) {
        worker.execute {
            val activeConversation = conversation
            if (!ready || activeConversation == null) {
                onReply("El modelo local no está cargado. Descárgalo y pulsa «Cargar modelo local».")
                return@execute
            }
            try {
                val response = activeConversation.sendMessage(message.take(2000))
                val answer = response.toString()
                onReply(if (answer.isBlank()) "El modelo no generó una respuesta." else answer)
            } catch (e: Exception) {
                onReply("Error del modelo local: " + (e.message ?: "fallo de inferencia"))
            }
        }
    }

    fun close() {
        worker.execute {
            ready = false
            try { conversation?.close() } catch (_: Exception) {}
            conversation = null
            try { engine?.close() } catch (_: Exception) {}
            engine = null
            worker.shutdown()
        }
    }
}
