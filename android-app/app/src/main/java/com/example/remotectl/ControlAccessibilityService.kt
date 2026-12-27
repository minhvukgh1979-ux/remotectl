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
        main.removeCallbacks(autoHide)
        hideCursor()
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

    // gõ phím trực tiếp: nhớ chữ vừa đặt, vì nội dung đọc lại từ ô có thể chưa kịp cập nhật
    private var lastNode: AccessibilityNodeInfo? = null
    private var lastText = ""
    private var lastAt = 0L

    private fun typeKeys(cmd: JSONObject) {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (node == null || !node.isEditable) return pressPad(cmd.optInt("del"), cmd.optString("ins"))
        if (cmd.optBoolean("enter")) {
            lastAt = 0
            if (Build.VERSION.SDK_INT >= 30 &&
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return
        }
        val now = android.os.SystemClock.uptimeMillis()
        val recent = node == lastNode && now - lastAt < 2000
        // ô mật khẩu chỉ đọc được dấu chấm, nên chỉ dựa vào chữ đã gõ từ máy tính
        val base = when {
            recent || (node.isPassword && node == lastNode) -> lastText
            node.isPassword || (Build.VERSION.SDK_INT >= 26 && node.isShowingHintText) -> ""
            else -> node.text?.toString() ?: ""
        }
        val text = base.dropLast(cmd.optInt("del")) +
            (if (cmd.optBoolean("enter")) "\n" else cmd.optString("ins"))
        typeText(text)
        lastNode = node
        lastText = text
        lastAt = now
    }

    /** Không có ô nhập chữ (quay số, mã PIN): bấm nút số trên màn hình ứng với phím đã gõ. */
    private fun pressPad(del: Int, ins: String) {
        repeat(del) {
            pressButton { label -> listOf("delete", "backspace", "xóa", "xoá").any { label.startsWith(it, true) } }
        }
        for (c in ins) {
            if (c !in "0123456789*#") continue
            pressButton { label ->
                label == c.toString() || (label.length > 1 && label[0] == c && label[1] in ", \n")
            }
        }
    }

    private fun pressButton(match: (String) -> Boolean) {
        fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            val labels = listOfNotNull(n.text?.toString(), n.contentDescription?.toString())
            if (n.isVisibleToUser && labels.any { match(it.trim()) }) return n
            for (i in 0 until n.childCount) find(n.getChild(i))?.let { return it }
            return null
        }
        var node = find(rootInActiveWindow) ?: return Logger.add("ACCESS", "gõ phím: không thấy nút tương ứng")
        // nhãn thường nằm trong nút, nên bấm vào phần tử cha bấm được
        while (!node.isClickable) node = node.parent ?: return
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** Tivi: gửi phím, chạm qua ADB trong máy; không được thì dùng cách cũ. */
    private fun viaAdb(cmd: JSONObject): Boolean {
        if (!packageManager.hasSystemFeature("android.software.leanback") || cmd.optBoolean("noAdb")) return false
        val (w, h) = screenSize()
        fun px(k: String, size: Int) = (cmd.optDouble(k, 0.0).coerceIn(0.0, 1.0) * size).toInt()
        val codes = mapOf("up" to 19, "down" to 20, "left" to 21, "right" to 22, "ok" to 23, "back" to 4,
            "home" to 3, "menu" to 82, "volup" to 24, "voldown" to 25, "mute" to 164, "play" to 85,
            "power" to 26, "recents" to 187)
        val args = when (cmd.optString("action")) {
            "tap" -> "tap ${px("x", w)} ${px("y", h)}"
            "swipe" -> "swipe ${px("x1", w)} ${px("y1", h)} ${px("x2", w)} ${px("y2", h)} ${cmd.optLong("ms", 250).coerceIn(50, 2000)}"
            "rc", "key" -> "keyevent ${codes[cmd.optString("value")] ?: return false}"
            else -> return false
        }
        LocalAdb.input(filesDir, args, { Logger.add("ADB", it) }) {
            main.post { runCatching { handleCommand(cmd.put("noAdb", true)) } }
        }
        return true
    }

    private fun handleCommand(cmd: JSONObject) {
        if (viaAdb(cmd)) return
        // bấm, vuốt hay phím điều hướng thì ô đang gõ có thể đã đổi
        if (cmd.optString("action") in listOf("tap", "swipe", "key", "paste", "text")) {
            lastNode = null
            lastAt = 0
        }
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
            "cursor" -> {
                val (w, h) = screenSize()
                val hide = cmd.optBoolean("hide")
                val x = (cmd.optDouble("x", 0.0) * w).toInt()
                val y = (cmd.optDouble("y", 0.0) * h).toInt()
                main.post { runCatching { if (hide) hideCursor() else showCursor(x, y) }.onFailure { Logger.add("CURSOR", "lỗi: $it") } }
            }
            "rc" -> remote(cmd.optString("value"))
            "text" -> typeText(cmd.optString("value"))
            "type" -> typeKeys(cmd)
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

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var cursor: android.view.View? = null
    // tự ẩn nếu 10 giây không nhận vị trí mới, phòng khi mất kết nối
    private val autoHide = Runnable { hideCursor() }

    private fun showCursor(x: Int, y: Int) {
        val size = (22 * resources.displayMetrics.density).toInt()
        val place = android.view.WindowManager.LayoutParams(size, size,
            android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT)
        place.gravity = android.view.Gravity.TOP or android.view.Gravity.LEFT
        place.x = x - size / 2
        place.y = y - size / 2
        val old = cursor
        if (old != null) windowManager().updateViewLayout(old, place)
        else {
            val dot = android.view.View(this)
            dot.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0x99FF2828.toInt())
                setStroke(size / 9, -1)
            }
            windowManager().addView(dot, place)
            cursor = dot
        }
        main.removeCallbacks(autoHide)
        main.postDelayed(autoHide, 10_000)
    }

    private fun hideCursor() {
        main.removeCallbacks(autoHide)
        cursor?.let { runCatching { windowManager().removeView(it) } }
        cursor = null
    }

    /** Nút điều khiển cho tivi: dùng Shizuku nếu có, không thì di chuyển ô chọn bằng Trợ năng. */
    private fun remote(name: String) {
        val code = mapOf("up" to 19, "down" to 20, "left" to 21, "right" to 22, "ok" to 23, "back" to 4,
            "home" to 3, "menu" to 82, "volup" to 24, "voldown" to 25, "mute" to 164, "play" to 85, "power" to 26)[name] ?: return
        if (rikka.shizuku.Shizuku.pingBinder()) {
            if (rikka.shizuku.Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                Thread { runCatching { Cleaner.sh("input keyevent $code") } }.start()
                return
            }
            rikka.shizuku.Shizuku.requestPermission(8)
        }
        val audio = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        fun volume(how: Int) = audio.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, how, android.media.AudioManager.FLAG_SHOW_UI)
        val focused = rootInActiveWindow?.let { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: it.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) }
        fun move(dir: Int) { focused?.focusSearch(dir)?.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        when (name) {
            "up" -> move(android.view.View.FOCUS_UP)
            "down" -> move(android.view.View.FOCUS_DOWN)
            "left" -> move(android.view.View.FOCUS_LEFT)
            "right" -> move(android.view.View.FOCUS_RIGHT)
            "ok" -> focused?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "volup" -> volume(android.media.AudioManager.ADJUST_RAISE)
            "voldown" -> volume(android.media.AudioManager.ADJUST_LOWER)
            "mute" -> volume(android.media.AudioManager.ADJUST_TOGGLE_MUTE)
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
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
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
