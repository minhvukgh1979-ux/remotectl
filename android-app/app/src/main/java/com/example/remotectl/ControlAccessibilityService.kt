package com.example.remotectl

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.util.DisplayMetrics
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

/**
 * The "hands" of the remote-control system. Android will not let an app type
 * or tap into other apps (including Zalo) without the user explicitly
 * granting this Accessibility permission once, in Settings.
 *
 * Commands arrive as JSON over HostServer with x/y given as 0..1 fractions of the screen, so the PC side
 * never needs to know the phone's actual resolution.
 */
class ControlAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: ControlAccessibilityService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val main = android.os.Handler(mainLooper)
        instance = this
        Logger.init(this)
        Logger.add("ACCESS", "Trợ năng đã kết nối")
        HostServer.onCommand = { cmd -> main.post {
            runCatching { handleCommand(cmd) }.onFailure { Logger.add("ACCESS", "lệnh lỗi: $it") }
        } }
        if (Auto.shouldResume(this)) main.postDelayed({
            Logger.add("AUTO", "mở lại app sau cập nhật")
            startActivity(android.content.Intent(this, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("auto", true))
        }, 3000)
    }

    override fun onDestroy() {
        Logger.add("ACCESS", "Trợ năng đã tắt")
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!Auto.armed(this)) return
        val root = rootInActiveWindow ?: return
        runCatching { Auto.handle(this, root) }.onFailure { Logger.add("AUTO", "lỗi: $it") }
    }
    override fun onInterrupt() { }

    private fun screenSize(): Pair<Int, Int> {
        val metrics = DisplayMetrics()
        windowManager().defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun windowManager() = getSystemService(WINDOW_SERVICE) as android.view.WindowManager

    private fun handleCommand(cmd: JSONObject) {
        when (cmd.optString("action")) {
            "tap" -> {
                val (w, h) = screenSize()
                tap(cmd.getDouble("x").toFloat() * w, cmd.getDouble("y").toFloat() * h)
            }
            "swipe" -> {
                val (w, h) = screenSize()
                swipe(
                    cmd.getDouble("x1").toFloat() * w, cmd.getDouble("y1").toFloat() * h,
                    cmd.getDouble("x2").toFloat() * w, cmd.getDouble("y2").toFloat() * h,
                    cmd.optLong("ms", 250)
                )
            }
            "text" -> typeText(cmd.optString("value"))
            "paste" -> {
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("RemoteCtl", cmd.optString("value")))
                findFocusedEditable(rootInActiveWindow)?.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }
            "key" -> when (cmd.optString("value")) {
                "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            }
        }
    }

    private fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    /**
     * Sets text on whichever input field currently has focus (e.g. the Zalo
     * chat box after the user/PC has tapped it). This only works on a field
     * that is already focused and editable.
     */
    private fun typeText(value: String) {
        val node = findFocusedEditable(rootInActiveWindow) ?: return
        val arguments = android.os.Bundle()
        arguments.putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value
        )
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    private fun findFocusedEditable(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        if (root.isFocused && root.isEditable) return root
        for (i in 0 until root.childCount) {
            val found = findFocusedEditable(root.getChild(i))
            if (found != null) return found
        }
        return null
    }
}
