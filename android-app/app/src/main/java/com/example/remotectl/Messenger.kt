package com.example.remotectl

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

/** Gửi một tin qua app Messenger bằng quyền Trợ năng, chỉ khi người dùng bấm Gửi. */
object Messenger {
    private const val PKG = "com.facebook.orca"
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var busy = false

    private fun prefs(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
    fun people(c: Context) = JSONArray(prefs(c).getString("msg_people", "[]"))

    fun handle(c: Context, msg: JSONObject, reply: (String) -> Unit) {
        msg.optJSONArray("save")?.let { prefs(c).edit().putString("msg_people", it.toString()).apply() }
        fun out(o: JSONObject) { Thread { runCatching { reply(o.toString()) } }.start() }
        msg.optJSONObject("auto")?.let { prefs(c).edit().putString("msg_auto", it.toString()).apply() }
        out(JSONObject().put("type", "msg").put("people", people(c)).put("auto", target(c).optString("name")))
        val text = msg.optString("text").trim()
        if (text.isEmpty()) return
        send(msg.optString("name").trim(), msg.optString("user").trim(), text) { s ->
            Logger.add("MSG", s)
            out(JSONObject().put("type", "msg").put("status", s))
        }
    }

    private fun target(c: Context) = JSONObject(prefs(c).getString("msg_auto", "{}")!!)

    /** Gửi link mới và mật khẩu cho người đã chọn; lỗi thì thử lại sau 30 giây. */
    fun sendLink(c: Context, link: String, tries: Int = 0) {
        main.postDelayed({
            // bỏ qua nếu đã có link khác hoặc đã tắt tự gửi
            val who = target(c)
            if (Tunnel.status != link || who.optString("user").isEmpty()) return@postDelayed
            val text = "RemoteCtl\nLink: $link\nMật khẩu: ${prefs(c).getString("auto_token", "")}"
            send(who.optString("name"), who.optString("user"), text) { s ->
                Logger.add("MSG", s)
                if (!s.startsWith("Đã bấm Gửi") && tries < 5) sendLink(c, link, tries + 1)
            }
        }, if (tries == 0) 5_000L else 30_000L)
    }

    private fun send(name: String, user: String, text: String, done: (String) -> Unit) {
        val s = ControlAccessibilityService.instance ?: return done("Chưa bật Trợ năng cho RemoteCtl")
        if (name.isEmpty() || !user.matches(Regex("[A-Za-z0-9.]+"))) return done("Tên hoặc username không hợp lệ")
        if ((s.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked)
            return done("Máy đang khóa màn hình, hãy mở khóa trước")
        if (busy) return done("Đang gửi tin trước, chờ chút")
        busy = true
        val finish = { r: String -> busy = false; done(r) }
        runCatching {
            s.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://m.me/$user"))
                .setPackage(PKG).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }.onFailure { return finish("Không mở được Messenger: ${it.message}") }

        var tries = 0
        var typed = false
        fun step() {
            val nodes = ArrayList<AccessibilityNodeInfo>()
            val root = s.rootInActiveWindow
            if (root?.packageName == PKG) collect(root, nodes)
            val box = nodes.firstOrNull { it.isEditable }
            // chỉ gõ khi màn hình có đúng tên người nhận, tránh gửi nhầm khung chat
            val right = nodes.any { !it.isEditable && label(it).contains(name, ignoreCase = true) }
            if (box != null && right) {
                if (!typed) {
                    val a = Bundle()
                    a.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                    typed = box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, a)
                } else if (box.text?.toString() == text) {
                    val button = nodes.firstOrNull {
                        it.isClickable && label(it).trim().lowercase() in setOf("gửi", "send")
                    }
                    if (button != null && button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                        return finish("Đã bấm Gửi cho $name. Xem màn hình để chắc tin đã đi.")
                }
            }
            if (++tries < 20) main.postDelayed({ step() }, 700)
            else {
                Logger.add("MSG", "nút thấy được: " + nodes.filter { it.isClickable }.map { label(it) })
                finish(if (typed) "Đã điền chữ nhưng không tìm thấy nút Gửi, xem log"
                    else "Không thấy khung chat của $name, chưa gửi gì")
            }
        }
        main.postDelayed({ step() }, 1500)
    }

    private fun label(n: AccessibilityNodeInfo) = (n.text ?: n.contentDescription)?.toString().orEmpty()

    private fun collect(n: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (n == null || out.size > 400) return
        out.add(n)
        for (i in 0 until n.childCount) collect(n.getChild(i), out)
    }
}
