package com.example.remotectl

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoWSD
import fi.iki.elonen.NanoWSD.WebSocketFrame.CloseCode
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress

/** Web page + WebSocket server chạy ngay trong app, cổng 8080. */
object HostServer {
    const val PORT = 8080
    @Volatile var width = 720
        private set
    @Volatile var onCommand: ((JSONObject) -> Unit)? = null
    @Volatile private var viewer: NanoWSD.WebSocket? = null
    @Volatile private var lastFrame: ByteArray? = null
    private var server: NanoWSD? = null
    private var app: Context? = null
    private var prefs: android.content.SharedPreferences? = null

    private fun history() = org.json.JSONArray(prefs?.getString("log", "[]") ?: "[]")

    /** Giữ 100 lần đăng nhập gần nhất, mới nhất ở đầu. */
    @Synchronized private fun record(ok: Boolean, ip: String, device: String) {
        val old = history()
        val list = org.json.JSONArray().put(
            JSONObject().put("t", System.currentTimeMillis()).put("ok", ok)
                .put("ip", ip).put("ua", device.take(200))
        )
        for (i in 0 until minOf(old.length(), 99)) list.put(old.get(i))
        prefs?.edit()?.putString("log", list.toString())?.apply()
        Logger.add("LOGIN", "${if (ok) "vào được" else "bị từ chối"} từ $ip $device")
    }
    private var fails = 0
    @Volatile var password = ""
    private var lockedUntil = 0L

    fun start(context: Context, token: String) {
        stop()
        password = token
        app = context.applicationContext
        Logger.add("SERVER", "bật server")
        prefs = context.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
        val page = context.assets.open("index.html").bufferedReader().use { it.readText() }
        server = object : NanoWSD(PORT) {
            override fun serveHttp(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response =
                if (allowed(session.remoteIpAddress))
                    newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "text/html; charset=utf-8", page)
                else newFixedLengthResponse(NanoHTTPD.Response.Status.FORBIDDEN, "text/plain", "forbidden")

            override fun openWebSocket(handshake: NanoHTTPD.IHTTPSession): NanoWSD.WebSocket =
                Client(handshake)
        }.also { it.start(0) } // 0 = không ngắt kết nối khi rảnh
    }

    /** Chỉ nhận mạng nội bộ và Tailscale (100.64.0.0/10). */
    private fun allowed(ip: String): Boolean {
        val a = InetAddress.getByName(ip)
        val b = a.address
        return a.isLoopbackAddress || a.isSiteLocalAddress ||
            (b.size == 4 && b[0].toInt() == 100 && (b[1].toInt() and 0xC0) == 64)
    }

    /** Sai 5 lần thì khóa 60 giây. */
    @Synchronized private fun checkToken(given: String, real: String): Boolean {
        val now = System.currentTimeMillis()
        if (now < lockedUntil) return false
        if (given == real) { fails = 0; return true }
        if (++fails >= 5) { fails = 0; lockedUntil = now + 60_000 }
        return false
    }

    fun changePassword(value: String) {
        password = value
        val v = viewer ?: return
        viewer = null
        Thread { runCatching { v.close(CloseCode.NormalClosure, "password", false) } }.start()
    }

    fun sendFrame(jpeg: ByteArray) {
        lastFrame = jpeg
        val v = viewer ?: return
        try { v.send(jpeg) } catch (e: IOException) { if (viewer === v) viewer = null }
    }

    fun stop() {
        server?.stop()
        server = null
        viewer = null
        lastFrame = null
    }

    private class Client(h: NanoHTTPD.IHTTPSession) : NanoWSD.WebSocket(h) {
        private val ok = allowed(h.remoteIpAddress)
        // qua đường hầm thì IP thật nằm trong header của Cloudflare
        private val ip = h.headers["cf-connecting-ip"]
            ?.takeIf { InetAddress.getByName(h.remoteIpAddress).isLoopbackAddress }
            ?: h.remoteIpAddress
        private val device = h.headers["user-agent"] ?: "?"
        override fun onOpen() {}
        override fun onMessage(message: NanoWSD.WebSocketFrame) {
            try {
                val msg = JSONObject(message.textPayload)
                if (viewer === this) {
                    if (msg.optString("action") == "quality") width = msg.optInt("w", 720).coerceIn(360, 1080)
                    else if (msg.optString("action") == "ping") send(JSONObject().put("type", "pong").put("t", msg.optLong("t")).toString())
                    else if (msg.optString("action") == "update") {
                        app?.let { c ->
                            // bật ntfy để trang đang mở tìm được link mới
                            send(JSONObject().put("type", "topic").put("topic", Notify.enable(c)).toString())
                            if (Tunnel.status.startsWith("https://")) Notify.send(c, Tunnel.status)
                        }
                        app?.let { c -> Updater.install(c) { s -> runCatching {
                            send(JSONObject().put("type", "note").put("text", s).toString()) } } }
                    } else if (msg.optString("action") == "getlog") {
                        send(JSONObject().put("type", "logfile").put("text", Logger.dump()).toString())
                    } else if (msg.optString("action") == "getclip") {
                        Logger.add("CMD", "getclip")
                        app?.let { c -> android.os.Handler(c.mainLooper).post {
                            val text = runCatching {
                                (c.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                                    .primaryClip?.getItemAt(0)?.coerceToText(c)?.toString()
                            }.getOrNull() ?: ""
                            // gửi ở luồng khác vì không được dùng mạng trên luồng chính
                            Thread { runCatching {
                                send(JSONObject().put("type", "clip").put("text", text).toString())
                            } }.start()
                        } }
                    } else {
                        Logger.add("CMD", msg.optString("action") + if (onCommand == null) " (Trợ năng chưa bật)" else "")
                        onCommand?.invoke(msg)
                    }
                } else if (ok && msg.optString("type") == "auth" && checkToken(msg.optString("token"), password)) {
                    viewer = this
                    record(true, ip, device)
                    send("{\"type\":\"ok\"}")
                    send(JSONObject().put("type", "log").put("items", history()).toString())
                    app?.let { c -> Notify.topic(c) }?.let {
                        send(JSONObject().put("type", "topic").put("topic", it).toString())
                    }
                    lastFrame?.let { send(it) }
                } else {
                    record(false, ip, device)
                    close(CloseCode.PolicyViolation, "auth", false)
                }
            } catch (e: Exception) { Logger.add("SERVER", "gói lỗi: $e") }
        }
        override fun onClose(code: CloseCode?, reason: String?, remote: Boolean) {
            if (viewer === this) viewer = null
        }
        override fun onPong(pong: NanoWSD.WebSocketFrame?) {}
        override fun onException(exception: IOException?) {
            if (viewer === this) viewer = null
        }
    }
}
