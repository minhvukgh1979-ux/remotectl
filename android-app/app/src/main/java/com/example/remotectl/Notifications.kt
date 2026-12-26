package com.example.remotectl

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/** Đọc thông báo tin nhắn tới (không đọc được tin đã gửi), báo lên web và qua ntfy. */
class Notifications : NotificationListenerService() {
    companion object {
        // app : nhãn hiện trên web
        private val APPS = mapOf(
            "com.facebook.orca" to "Messenger", "com.facebook.katana" to "Facebook",
            "com.zing.zalo" to "Zalo", "com.whatsapp" to "WhatsApp", "com.instagram.android" to "Instagram",
        )
        private var file: java.io.File? = null

        @Synchronized private fun add(c: Context, app: String, from: String, text: String) {
            val f = file ?: java.io.File(c.filesDir, "notifs.txt").also { file = it }
            runCatching {
                if (f.length() > 200_000) f.writeText(f.readLines().takeLast(200).joinToString("\n"))
                val safe = (from.take(60) + "\u0001" + text.take(200)).replace("\n", " ")
                f.appendText("${System.currentTimeMillis()},$app,$safe\n")
            }
            val label = APPS[app] ?: app
            Logger.add("NOTIF", "$label: $from")
            if (enabled(c, app)) Notify.send(c, "$label · $from: ${text.take(100)}")
            Messenger.onInbound(c, from)
        }

        /** 300 tin gần nhất, mới nhất trước. */
        fun list(c: Context): JSONArray {
            val f = File2(c) ?: return JSONArray()
            val out = JSONArray()
            f.readLines().asReversed().take(300).forEach {
                val p = it.split(",", limit = 3)
                val fromText = p.getOrElse(2) { "" }.split("\u0001", limit = 2)
                out.put(JSONObject().put("t", p[0].toLongOrNull() ?: 0L).put("app", APPS[p.getOrElse(1) { "" }] ?: p.getOrElse(1) { "" })
                    .put("from", fromText.getOrElse(0) { "" }).put("text", fromText.getOrElse(1) { "" }))
            }
            return out
        }
        private fun File2(c: Context) = java.io.File(c.filesDir, "notifs.txt").takeIf { it.exists() }

        private fun prefs(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
        fun apps(c: Context) = JSONObject(prefs(c).getString("notifApps", "{}") ?: "{}")
        private fun enabled(c: Context, pkg: String) = apps(c).optBoolean(pkg, false)

        fun action(c: Context, m: JSONObject): JSONObject {
            m.optJSONObject("save")?.let { on -> prefs(c).edit().putString("notifApps", on.toString()).apply() }
            if (m.optBoolean("clear")) runCatching { File2(c)?.delete() }
            val bound = android.provider.Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners")
                .orEmpty().contains(c.packageName + "/")
            return JSONObject().put("type", "notifs").put("list", list(c)).put("apps", apps(c))
                .put("choices", JSONObject(APPS)).put("bound", bound)
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg !in APPS) return
        val extra = sbn.notification.extras
        val title = extra.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        // nhóm nhiều tin cùng người thành một dòng: lấy dòng cuối
        val lines = extra.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        val body = (lines?.lastOrNull()?.toString()
            ?: extra.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty())
        if (title.isEmpty() && body.isEmpty()) return
        // bỏ các thông báo không phải tin nhắn (ví dụ "đang đồng bộ")
        if (sbn.notification.category != Notification.CATEGORY_MESSAGE && lines == null) return
        add(applicationContext, pkg, title, body)
    }
}
