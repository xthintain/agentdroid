package com.agentdroid.app.androidapi

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Path 2: Optional Android AccessibilityService enabling cross-app UI inspection and automation.
 * Users enable it in Android Settings -> Accessibility -> AgentDroid UI Automation.
 */
class AgentAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        private var activeService: AgentAccessibilityService? = null

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()

        fun isRunning(): Boolean = activeService != null
        fun current(): AgentAccessibilityService? = activeService
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
        _connected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand inspection; no background event spam.
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        if (activeService === this) {
            activeService = null
            _connected.value = false
        }
        super.onDestroy()
    }

    fun dumpUiTree(maxNodes: Int = 120, includeNonInteractive: Boolean = false): JsonObject {
        val root = rootInActiveWindow ?: return buildJsonObject {
            put("ok", false)
            put("error", "No active window root available")
        }
        val pkg = root.packageName?.toString().orEmpty()
        val nodes = mutableListOf<JsonObject>()
        val limit = maxNodes.coerceIn(10, 400)

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || nodes.size >= limit || depth > 24) return
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val viewId = node.viewIdResourceName?.substringAfter(":id/", node.viewIdResourceName.orEmpty()).orEmpty()
            val interactive = node.isClickable || node.isEditable || node.isScrollable || node.isCheckable
            val meaningful = interactive || text.isNotEmpty() || desc.isNotEmpty()

            if (includeNonInteractive || meaningful) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0) {
                    nodes.add(buildJsonObject {
                        put("idx", nodes.size)
                        put("cls", node.className?.toString()?.substringAfterLast('.').orEmpty())
                        if (text.isNotEmpty()) put("text", text.take(160))
                        if (desc.isNotEmpty()) put("desc", desc.take(160))
                        if (viewId.isNotEmpty()) put("id", viewId)
                        put("bounds", "[${rect.left},${rect.top},${rect.right},${rect.bottom}]")
                        put("cx", rect.centerX())
                        put("cy", rect.centerY())
                        if (node.isClickable) put("clickable", true)
                        if (node.isEditable) put("editable", true)
                        if (node.isScrollable) put("scrollable", true)
                        if (node.isChecked) put("checked", true)
                        if (node.isFocused) put("focused", true)
                    })
                }
            }
            for (i in 0 until node.childCount) {
                if (nodes.size >= limit) break
                visit(node.getChild(i), depth + 1)
            }
        }

        visit(root, 0)
        return buildJsonObject {
            put("ok", true)
            put("package", pkg)
            put("nodeCount", nodes.size)
            put("nodes", buildJsonArray { nodes.forEach { add(it) } })
        }
    }

    fun performUiAction(
        action: String,
        target: String = "",
        text: String = "",
        x: Float = -1f,
        y: Float = -1f,
        x2: Float = -1f,
        y2: Float = -1f,
        durationMs: Long = 220L
    ): Pair<Boolean, String> {
        val act = action.trim().lowercase(Locale.ROOT)
        return when (act) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK) to "Global BACK"
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME) to "Global HOME"
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS) to "Global RECENTS"
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS) to "Global NOTIFICATIONS"
            "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS) to "Global QUICK_SETTINGS"
            "click_xy" -> {
                if (x < 0f || y < 0f) return false to "x and y coordinates (>=0) are required for click_xy"
                dispatchTap(x, y, 60L) to "Tapped ($x, $y)"
            }
            "long_click_xy" -> {
                if (x < 0f || y < 0f) return false to "x and y coordinates (>=0) are required for long_click_xy"
                dispatchTap(x, y, 650L) to "Long-pressed ($x, $y)"
            }
            "swipe" -> {
                if (x < 0f || y < 0f || x2 < 0f || y2 < 0f) {
                    return false to "x, y, x2, y2 coordinates are required for swipe"
                }
                dispatchSwipe(x, y, x2, y2, durationMs.coerceIn(80L, 2000L)) to "Swiped ($x,$y)->($x2,$y2)"
            }
            "click_text" -> clickByMatcher("text=$target") { node ->
                val t = node.text?.toString().orEmpty()
                val d = node.contentDescription?.toString().orEmpty()
                t.contains(target, ignoreCase = true) || d.contains(target, ignoreCase = true)
            }
            "click_id" -> clickByMatcher("id=$target") { node ->
                val id = node.viewIdResourceName.orEmpty()
                id.endsWith(":id/$target") || id == target
            }
            "input_text" -> setTextOnNode(target, text)
            "scroll_down" -> scrollContainer(forward = true)
            "scroll_up" -> scrollContainer(forward = false)
            else -> false to "Unsupported ui action: $action"
        }
    }

    private fun clickByMatcher(label: String, predicate: (AccessibilityNodeInfo) -> Boolean): Pair<Boolean, String> {
        val root = rootInActiveWindow ?: return false to "No active window"
        val match = findFirstNode(root, predicate) ?: return false to "Node not found for $label"
        var clickable: AccessibilityNodeInfo? = match
        while (clickable != null && !clickable.isClickable) {
            clickable = clickable.parent
        }
        if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true to "Clicked node ($label)"
        }
        val rect = Rect()
        match.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) {
            val ok = dispatchTap(rect.centerX().toFloat(), rect.centerY().toFloat(), 60L)
            return ok to "Gesture-tapped center (${rect.centerX()}, ${rect.centerY()}) for $label"
        }
        return false to "Found node for $label but could not click"
    }

    private fun setTextOnNode(target: String, text: String): Pair<Boolean, String> {
        val root = rootInActiveWindow ?: return false to "No active window"
        val node = if (target.isNotBlank()) {
            findFirstNode(root) { n ->
                n.isEditable && (
                    n.text?.toString()?.contains(target, true) == true ||
                        n.contentDescription?.toString()?.contains(target, true) == true ||
                        n.viewIdResourceName?.endsWith(":id/$target") == true
                    )
            }
        } else {
            findFirstNode(root) { it.isEditable && it.isFocused }
                ?: findFirstNode(root) { it.isEditable }
        } ?: return false to "No editable input node found"

        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return ok to if (ok) "Set text (${text.length} chars)" else "ACTION_SET_TEXT failed"
    }

    private fun scrollContainer(forward: Boolean): Pair<Boolean, String> {
        val root = rootInActiveWindow ?: return false to "No active window"
        val scrollable = findFirstNode(root) { it.isScrollable }
        if (scrollable != null) {
            val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (scrollable.performAction(action)) {
                return true to if (forward) "Scrolled down" else "Scrolled up"
            }
        }
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val yStart = if (forward) dm.heightPixels * 0.72f else dm.heightPixels * 0.28f
        val yEnd = if (forward) dm.heightPixels * 0.28f else dm.heightPixels * 0.72f
        val ok = dispatchSwipe(cx, yStart, cx, yEnd, 280L)
        return ok to if (forward) "Gesture scrolled down" else "Gesture scrolled up"
    }

    private fun findFirstNode(root: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 500) {
            val cur = queue.removeFirst()
            visited++
            if (predicate(cur)) return cur
            for (i in 0 until cur.childCount) {
                cur.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun dispatchTap(x: Float, y: Float, durationMs: Long): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchGestureBlocking(GestureDescription.Builder().addStroke(stroke).build())
    }

    private fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchGestureBlocking(GestureDescription.Builder().addStroke(stroke).build())
    }

    private fun dispatchGestureBlocking(gesture: GestureDescription): Boolean {
        var ok = false
        val latch = CountDownLatch(1)
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                ok = true
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                ok = false
                latch.countDown()
            }
        }, null)
        if (!dispatched) return false
        latch.await(3, TimeUnit.SECONDS)
        return ok
    }
}
