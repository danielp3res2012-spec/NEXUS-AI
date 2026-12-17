package ai.nexus.mobile

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray

/**
 * Reads visible accessibility labels and performs only an explicitly requested
 * click on a matching visible, clickable UI element.
 */
class NexusAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile private var active: NexusAccessibilityService? = null

        fun isConnected(): Boolean = active != null

        fun readVisibleText(): String {
            val service = active ?: return "El servicio de accesibilidad no está activado."
            val root = service.rootInActiveWindow
                ?: return "Android no proporcionó una ventana activa."
            val values = JSONArray()
            try {
                collectText(root, values, 0)
            } finally {
                root.recycle()
            }
            return if (values.length() == 0) {
                "No se encontraron textos accesibles en la pantalla actual."
            } else values.toString()
        }

        fun tapScreenPoint(x: Int, y: Int, screenWidth: Int, screenHeight: Int): String {
            val service = active ?: return "Activa primero el servicio de accesibilidad de NEXUS."
            if (Build.VERSION.SDK_INT < 24) return "Los gestos táctiles requieren Android 7 o posterior."
            if (screenWidth <= 0 || screenHeight <= 0 || x !in 0 until screenWidth || y !in 0 until screenHeight) {
                return "Coordenadas fuera de la pantalla."
            }
            val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 90))
                .build()
            val sent = service.dispatchGesture(gesture, null, null)
            return if (sent) "Se envió una pulsación en las coordenadas solicitadas."
                else "Android no aceptó el gesto táctil."
        }

        fun clickVisibleText(query: String): String {
            val service = active ?: return "Activa primero el servicio de accesibilidad de NEXUS."
            val root = service.rootInActiveWindow
                ?: return "No hay una ventana activa disponible."
            try {
                val target = findNode(root, query.trim().lowercase(), 0)
                    ?: return "No encontré un elemento visible que coincida con: $query"
                var clickable: AccessibilityNodeInfo? = target
                var depth = 0
                while (clickable != null && depth < 7) {
                    if (clickable.isClickable) {
                        val done = clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        return if (done) "Se envió la acción de pulsación al elemento: $query"
                        else "Android rechazó la pulsación del elemento: $query"
                    }
                    clickable = clickable.parent
                    depth++
                }
                return "Encontré el texto, pero Android no expuso un control pulsable asociado."
            } finally {
                root.recycle()
            }
        }

        private fun collectText(node: AccessibilityNodeInfo, out: JSONArray, depth: Int) {
            if (depth > 30 || out.length() >= 250) return
            val text = node.text?.toString()?.trim().orEmpty()
            val description = node.contentDescription?.toString()?.trim().orEmpty()
            if (text.isNotEmpty()) out.put(text.take(300))
            if (description.isNotEmpty() && description != text) out.put(description.take(300))
            for (i in 0 until node.childCount) {
                if (out.length() >= 250) break
                val child = node.getChild(i) ?: continue
                collectText(child, out, depth + 1)
                child.recycle()
            }
        }

        private fun findNode(node: AccessibilityNodeInfo, query: String, depth: Int): AccessibilityNodeInfo? {
            if (depth > 30) return null
            val text = node.text?.toString().orEmpty().lowercase()
            val description = node.contentDescription?.toString().orEmpty().lowercase()
            if (text.contains(query) || description.contains(query)) return node
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                val match = findNode(child, query, depth + 1)
                if (match != null) return match
                child.recycle()
            }
            return null
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        active = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (active === this) active = null
        super.onDestroy()
    }
}
