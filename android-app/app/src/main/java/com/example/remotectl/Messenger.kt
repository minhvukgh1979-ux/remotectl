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
        if (msg.has("reply")) prefs(c).edit().putBoolean("msg_reply", msg.optBoolean("reply")).apply()
        msg.optJSONObject("self")?.let { prefs(c).edit().putString("msg_self", it.toString()).apply() }
        out(JSONObject().put("type", "msg").put("self", self(c).optString("name")).put("people", people(c)).put("auto", target(c).optString("name")).put("reply", replyOn(c)))
        val text = msg.optString("text").trim()
        if (text.isEmpty()) return
        send(msg.optString("name").trim(), msg.optString("user").trim(), text) { s ->
            Logger.add("MSG", s)
            out(JSONObject().put("type", "msg").put("status", s))
        }
    }

    private fun self(c: Context) = JSONObject(prefs(c).getString("msg_self", "{}")!!)
    private var sentLink = ""

    /** Link vừa đổi: gửi vào đoạn chat của chính chủ máy. Máy đang khóa hay bận thì thử lại mỗi phút. */
    fun onLink(c: Context, url: String, tries: Int = 0) {
        main.postDelayed({
            val who = self(c)
            val name = who.optString("name")
            if (name.isEmpty() || url == sentLink || Tunnel.status != url) return@postDelayed
            val text = "RemoteCtl\nLink mới: $url\nMật khẩu: ${prefs(c).getString("auto_token", "")}"
            send(name, who.optString("user"), text) { s ->
                Logger.add("MSG", "gửi link mới: $s")
                if (s.startsWith("Đã bấm Gửi")) sentLink = url
                else if (tries < 10) onLink(c, url, tries + 1)
            }
        }, if (tries == 0) 8000L else 60000L)
    }

    private fun target(c: Context) = JSONObject(prefs(c).getString("msg_auto", "{}")!!)
    private fun replyOn(c: Context) = prefs(c).getBoolean("msg_reply", false)

    /** Người đã chỉ định nhắn tin tới (app bất kỳ trong 5 app đang theo dõi) thì gửi lại link+mật khẩu. */
    fun onInbound(c: Context, from: String) {
        val who = target(c)
        val name = who.optString("name")
        if (!replyOn(c) || name.isEmpty() || !from.contains(name, ignoreCase = true)) return
        if (!Tunnel.status.startsWith("https://")) return
        val text = "RemoteCtl\nLink: ${Tunnel.status}\nMật khẩu: ${prefs(c).getString("auto_token", "")}"
        send(name, who.optString("user"), text) { s ->
            Logger.add("MSG", "trả lời $name: $s")
            if (s.startsWith("Đã bấm Gửi")) Notify.send(c, "Đã gửi link cho $name vì họ vừa nhắn tin tới")
        }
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
