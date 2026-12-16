package io.github.lkyauto.lynkco.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import io.github.lkyauto.lynkco.rules.UiNode
import io.github.lkyauto.lynkco.shizuku.AccessibilityBackend
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class LynkCoAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Pull-based snapshots via NodeTreeSnapshotter; no heavy event listeners needed.
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) {
            instance = null
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    suspend fun performGestureTap(x: Int, y: Int): Boolean {
        val sx = x.coerceAtLeast(0).toFloat()
        val sy = y.coerceAtLeast(0).toFloat()
        val path = Path().apply { moveTo(sx, sy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        return dispatchGestureAwait(GestureDescription.Builder().addStroke(stroke).build(), 3_000L)
    }

    suspend fun performGestureSwipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        val path = Path().apply {
            moveTo(x1.coerceAtLeast(0).toFloat(), y1.coerceAtLeast(0).toFloat())
            lineTo(x2.coerceAtLeast(0).toFloat(), y2.coerceAtLeast(0).toFloat())
        }
        val safeDuration = durationMs.coerceIn(80L, 2_000L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
        return dispatchGestureAwait(GestureDescription.Builder().addStroke(stroke).build(), safeDuration + 3_000L)
    }

    fun performClickAt(x: Int, y: Int): Boolean {
        val svc = this
        for (window in runCatching { svc.windows }.getOrNull().orEmpty()) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            val target = findClickableAt(root, x, y) ?: continue
            return target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
        }
        return false
    }

    private fun findClickableAt(
        node: android.view.accessibility.AccessibilityNodeInfo,
        x: Int,
        y: Int
    ): android.view.accessibility.AccessibilityNodeInfo? {
        val bounds = Rect()
        runCatching { node.getBoundsInScreen(bounds) }
        if (!bounds.contains(x, y)) return null

        var best = node.takeIf { it.isClickable && it.isEnabled }
        for (i in 0 until runCatching { node.childCount }.getOrDefault(0)) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val hit = findClickableAt(child, x, y) ?: continue
            if (best == null || clickableArea(hit) < clickableArea(best)) {
                best = hit
            }
        }
        return best
    }

    private fun clickableArea(node: android.view.accessibility.AccessibilityNodeInfo): Long {
        val bounds = Rect()
        runCatching { node.getBoundsInScreen(bounds) }
        return bounds.width().toLong() * bounds.height().toLong()
    }

    private suspend fun dispatchGestureAwait(gesture: GestureDescription, timeoutMs: Long): Boolean {
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val dispatched = dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    null
                )
                if (!dispatched && cont.isActive) {
                    cont.resume(false)
                }
            }
        } ?: false
    }

    companion object {
        @Volatile
        var instance: LynkCoAccessibilityService? = null
            private set

        val backend: AccessibilityBackend = object : AccessibilityBackend {
            override val isConnected: Boolean
                get() = instance != null

            override fun dumpRoots(): List<UiNode> {
                val svc = instance ?: return emptyList()
                return NodeTreeSnapshotter.snapshot(svc)
            }

            override suspend fun dispatchTap(x: Int, y: Int): Boolean {
                val svc = instance ?: return false
                return svc.performGestureTap(x, y)
            }

            override suspend fun dispatchSwipe(
                x1: Int,
                y1: Int,
                x2: Int,
                y2: Int,
                durationMs: Long
            ): Boolean {
                val svc = instance ?: return false
                return svc.performGestureSwipe(x1, y1, x2, y2, durationMs)
            }

            override fun performBack(): Boolean {
                val svc = instance ?: return false
                return svc.performGlobalAction(GLOBAL_ACTION_BACK)
            }

            override fun performClick(x: Int, y: Int): Boolean {
                val svc = instance ?: return false
                return svc.performClickAt(x, y)
            }
        }
    }
}
