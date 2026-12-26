package com.example.remotectl

import android.net.Uri
import android.util.Base64
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Xoay camera bằng ONVIF (cổng 5000). Lấy IP, tài khoản từ địa chỉ RTSP. */
object Ptz {
    private val queue = Executors.newSingleThreadExecutor()

    private var cached: Pair<String, Triple<(String, String) -> String, String, String>>? = null
    @Volatile var manualAt = 0L
    @Volatile var stepMs = 400L // mô-tơ chạy bao lâu cho một nấc
    @Volatile var movedAt = 0L

    fun move(rtsp: String, dir: String, auto: Boolean = false, note: (String) -> Unit) {
        if (!auto) {
            manualAt = System.currentTimeMillis()
            Patrol.stopTest() // bấm tay thì ngừng chạy thử
            Spots.stop()
        }
        val (x, y) = when (dir) {
            "left" -> -0.5 to 0.0
            "right" -> 0.5 to 0.0
            "up" -> 0.0 to 0.5
            "down" -> 0.0 to -0.5
            else -> return
        }
        queue.execute {
            try {
                // nhớ phiên để mỗi nấc khỏi hỏi lại camera
                val (call, ptz, token) = cached?.takeIf { it.first == rtsp }?.second
                    ?: session(rtsp).also { cached = rtsp to it }
                val ns = "xmlns=\"http://www.onvif.org/ver20/ptz/wsdl\""
                val began = System.currentTimeMillis()
                call(ptz, "<ContinuousMove $ns><ProfileToken>$token</ProfileToken><Velocity>" +
                    "<PanTilt x=\"$x\" y=\"$y\" xmlns=\"http://www.onvif.org/ver10/schema\"/></Velocity></ContinuousMove>")
                val started = System.currentTimeMillis()
                Thread.sleep(stepMs)
                Logger.add("PTZ", "camera nhận lệnh $dir")
                movedAt = System.currentTimeMillis()
                // lệnh dừng mà hỏng thì camera quay mãi, nên thử lại một lần
                val halt = "<Stop $ns><ProfileToken>$token</ProfileToken><PanTilt>true</PanTilt></Stop>"
                // Có camera (Yoosee) tự dừng sau một nấc và ngắt kết nối khi nhận Stop:
                // lệnh xoay đã xong nên không coi là lỗi, nếu không Về gốc và đi vị trí bị bỏ giữa chừng
                runCatching { call(ptz, halt) }.recoverCatching { call(ptz, halt) }
                    .onFailure { Logger.add("PTZ", "camera không nhận lệnh dừng (bỏ qua): ${it.message}") }
                val ended = System.currentTimeMillis()
                Spots.moved(dir, "${if (auto) "tự" else "tay"}, gửi lệnh ${started - began}ms, mô-tơ chạy ${ended - started}ms")
            } catch (e: Exception) {
                cached = null
                Logger.add("PTZ", e.message ?: e.javaClass.simpleName)
                Spots.log("LỖI $dir: ${e.message}")
                runCatching { note("Không xoay được: ${e.message}") }
            }
        }
    }

    private fun session(rtsp: String): Triple<(String, String) -> String, String, String> {
        val uri = Uri.parse(rtsp)
        val info = uri.userInfo.orEmpty()
        val user = info.substringBefore(':')
        val pass = info.substringAfter(':', "")
        val base = "http://${uri.host}:5000"
        fun call(path: String, body: String) = post(base + path, user, pass, body)

        val caps = call("/onvif/device_service",
            "<GetCapabilities xmlns=\"http://www.onvif.org/ver10/device/wsdl\"><Category>All</Category></GetCapabilities>")
        // chỉ lấy đường dẫn, giữ nguyên IP đã nhập
        fun path(service: String) = Regex("<(?:\\w+:)?$service[ >].*?XAddr>([^<]+)<", RegexOption.DOT_MATCHES_ALL)
            .find(caps)?.groupValues?.get(1)?.let { URL(it.trim()).path }
        val media = path("Media") ?: error("không thấy dịch vụ Media")
        val ptz = path("PTZ") ?: error("camera không báo hỗ trợ xoay")
        val profiles = call(media, "<GetProfiles xmlns=\"http://www.onvif.org/ver10/media/wsdl\"/>")
        val token = Regex("Profiles[^>]*\\stoken=\"([^\"]+)\"").find(profiles)?.groupValues?.get(1)
            ?: error("không thấy profile")
        return Triple(::call, ptz, token)
    }

    /** Hỏi camera có báo được góc thật hoặc lưu vị trí sẵn không, ghi vào nhật ký. */
    fun probe(rtsp: String, out: (String) -> Unit) = queue.execute {
        try {
            val (call, ptz, token) = session(rtsp)
            for (name in listOf("GetStatus", "GetPresets")) out("$name: " + runCatching {
                call(ptz, "<$name xmlns=\"http://www.onvif.org/ver20/ptz/wsdl\"><ProfileToken>$token</ProfileToken></$name>").take(2000)
            }.getOrElse { it.message.orEmpty() })
        } catch (e: Exception) {
            out("Không hỏi được: ${e.message}")
        }
    }

    private fun post(url: String, user: String, pass: String, body: String): String {
        val nonce = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val created = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date())
        val digest = MessageDigest.getInstance("SHA-1").digest(nonce + (created + pass).toByteArray())
        fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
        val safeUser = user.replace("&", "&amp;").replace("<", "&lt;")
        val wsse = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss"
        val xml = "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\"><s:Header>" +
            "<Security xmlns=\"$wsse-wssecurity-secext-1.0.xsd\"><UsernameToken><Username>$safeUser</Username>" +
            "<Password Type=\"$wsse-username-token-profile-1.0#PasswordDigest\">${b64(digest)}</Password>" +
            "<Nonce>${b64(nonce)}</Nonce><Created xmlns=\"$wsse-wssecurity-utility-1.0.xsd\">$created</Created>" +
            "</UsernameToken></Security></s:Header><s:Body>$body</s:Body></s:Envelope>"
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 3000
            c.readTimeout = 3000
            c.doOutput = true
            c.setRequestProperty("Connection", "close") // camera hay ngắt kết nối dùng lại
            c.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8")
            c.outputStream.use { it.write(xml.toByteArray()) }
            if (c.responseCode != 200) error("camera trả mã ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }
}
