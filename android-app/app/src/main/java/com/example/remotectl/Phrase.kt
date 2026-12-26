package com.example.remotectl

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Mã tra link do app tự tạo; link (không kèm mật khẩu) được đăng lên kênh ntfy suy ra từ mã. */
object Phrase {
    // đổi dòng này nếu đặt trang tra link ở địa chỉ khác
    const val PAGE = "https://minhvukgh1979-ux.github.io/remotectl/"

    private fun prefs(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)

    @Synchronized
    fun code(c: Context): String = prefs(c).getString("linkCode", null) ?: newCode(c)

    /** Tạo mã mới; mã và QR cũ không nhận thêm link nữa. */
    @Synchronized
    fun newCode(c: Context): String {
        val chars = "abcdefghjkmnpqrstuvwxyz23456789"
        val rnd = java.security.SecureRandom()
        val code = (1..16).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
        prefs(c).edit().putString("linkCode", code).apply()
        return code
    }

    /** Đặt ám hiệu tự chọn; trả về false nếu quá ngắn. */
    @Synchronized
    fun set(c: Context, phrase: String): Boolean {
        val p = java.text.Normalizer.normalize(phrase.lowercase(), java.text.Normalizer.Form.NFD)
            .replace('đ', 'd').replace(Regex("[^a-z0-9]"), "")
        if (p.length < 12) return false
        prefs(c).edit().putString("linkCode", p).apply()
        return true
    }

    // phải giống hệt cách làm trong docs/index.html
    private fun topic(code: String): String {
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(code.toCharArray(), "remotectl".toByteArray(), 200_000, 128)).encoded
        return "rcl-" + key.joinToString("") { "%02x".format(it) }
    }

    fun publish(c: Context, link: String) {
        Thread {
            runCatching {
                val h = URL("https://ntfy.sh/" + topic(code(c))).openConnection() as HttpURLConnection
                h.requestMethod = "POST"
                h.doOutput = true
                h.connectTimeout = 10_000
                h.outputStream.use { it.write(link.toByteArray()) }
                Logger.add("NTFY", "đăng link cho trang tra: ${h.responseCode}")
            }.onFailure { Logger.add("NTFY", "lỗi: $it") }
        }.start()
    }
}
