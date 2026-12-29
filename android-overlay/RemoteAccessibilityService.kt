package com.transferlink.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.view.accessibility.AccessibilityEvent

/**
 * Executa somente gestos de toque/deslize autorizados na sessão ativa.
 * O display de destino é sempre o display virtual informado pelo serviço,
 * evitando encaminhar gestos para a tela física do aparelho.
 */
class RemoteAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) { }
    override fun onInterrupt() { }

    fun dispatchRemoteGesture(
        displayId: Int,
        type: String,
        x: Double,
        y: Double,
        x2: Double,
        y2: Double,
        durationMs: Int,
        onFinished: (Boolean) -> Unit
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        if (displayId < 0 || type !in setOf("tap", "swipe")) return false
        if (!x.isFinite() || !y.isFinite() || x !in 0.0..1.0 || y !in 0.0..1.0) return false
        if (type == "swipe" && (!x2.isFinite() || !y2.isFinite() || x2 !in 0.0..1.0 || y2 !in 0.0..1.0)) return false

        val targetDisplay = getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(displayId)
            ?: return false
        val targetMetrics = createDisplayContext(targetDisplay).resources.displayMetrics
        val width = targetMetrics.widthPixels.toFloat()
        val height = targetMetrics.heightPixels.toFloat()
        if (width <= 0f || height <= 0f) return false
        val path = Path().apply {
            moveTo((x * width).toFloat(), (y * height).toFloat())
            if (type == "swipe") lineTo((x2 * width).toFloat(), (y2 * height).toFloat())
        }
        val duration = if (type == "tap") 80L else durationMs.coerceIn(80, 1500).toLong()
        val gesture = GestureDescription.Builder()
            .setDisplayId(displayId)
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        return dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                onFinished(true)
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                onFinished(false)
            }
        }, null)
    }

    companion object {
        @Volatile private var instance: RemoteAccessibilityService? = null

        fun dispatchRemoteGesture(
            displayId: Int,
            type: String,
            x: Double,
            y: Double,
            x2: Double,
            y2: Double,
            durationMs: Int,
            onFinished: (Boolean) -> Unit
        ): Boolean {
            val service = instance ?: return false
            return service.dispatchRemoteGesture(displayId, type, x, y, x2, y2, durationMs) { completed ->
                onFinished(completed)
            }
        }
    }
}
