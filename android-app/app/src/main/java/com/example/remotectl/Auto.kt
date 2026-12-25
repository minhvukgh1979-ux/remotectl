package com.example.remotectl

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo

/** Tự bấm nút cài đặt / quay màn hình, chỉ trong 5 phút sau khi ra lệnh cập nhật. */
object Auto {
    private val installWords = setOf("cài đặt", "install", "cập nhật", "update", "tiếp tục", "continue")
    private val captureWords = setOf("bắt đầu ngay", "start now", "bắt đầu", "cho phép", "allow")
    private var last = 0L

    private fun prefs(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)

    fun arm(c: Context, resume: Boolean) {
        prefs(c).edit().putLong("auto_until", System.currentTimeMillis() + 300_000)
            .putBoolean("resume", resume).commit()
    }

    fun disarm(c: Context) {
        prefs(c).edit().remove("auto_until").remove("resume").apply()
    }

    fun armed(c: Context) = System.currentTimeMillis() < prefs(c).getLong("auto_until", 0)

    fun shouldResume(c: Context) = armed(c) && prefs(c).getBoolean("resume", false)

    fun handle(c: Context, root: AccessibilityNodeInfo) {
        val pkg = root.packageName?.toString() ?: return
        val words = when {
            pkg.contains("packageinstaller") -> installWords
            pkg == "com.android.systemui" -> captureWords
            else -> return
        }
        val now = System.currentTimeMillis()
        if (now - last < 1500) return
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collect(root, nodes)
        val texts = nodes.mapNotNull { it.text?.toString() }
        if (texts.none { it.contains("RemoteCtl") }) return
        last = now
        val button = nodes.firstOrNull { it.isClickable && it.text?.toString()?.trim()?.lowercase() in words }
        if (button == null) {
            Logger.add("AUTO", "không thấy nút trong $pkg: $texts")
            return
        }
        val ok = button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        Logger.add("AUTO", "bấm '${button.text}' trong $pkg: $ok")
    }

    private fun collect(n: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (n == null || out.size > 300) return
        out.add(n)
        for (i in 0 until n.childCount) collect(n.getChild(i), out)
    }
}
