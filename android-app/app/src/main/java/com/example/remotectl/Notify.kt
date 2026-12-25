package com.example.remotectl

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL

/** Gửi link mới qua ntfy.sh (chỉ khi đã bật). Không gửi mật khẩu. */
object Notify {
    fun topic(c: Context): String? =
        c.getSharedPreferences("remotectl", Context.MODE_PRIVATE).getString("topic", null)

    fun enable(c: Context): String = topic(c) ?: run {
        val chars = "abcdefghjkmnpqrstuvwxyz23456789"
        val rnd = java.security.SecureRandom()
        val t = "rc-" + (1..20).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
        c.getSharedPreferences("remotectl", Context.MODE_PRIVATE).edit().putString("topic", t).apply()
        t
    }

    fun send(c: Context, link: String) {
        val t = topic(c) ?: return
        Thread {
            runCatching {
                val h = URL("https://ntfy.sh/$t").openConnection() as HttpURLConnection
                h.requestMethod = "POST"
                h.doOutput = true
                h.connectTimeout = 10_000
                h.outputStream.use { it.write(link.toByteArray()) }
                Logger.add("NTFY", "gửi link: ${h.responseCode}")
            }.onFailure { Logger.add("NTFY", "lỗi: $it") }
        }.start()
    }
}
