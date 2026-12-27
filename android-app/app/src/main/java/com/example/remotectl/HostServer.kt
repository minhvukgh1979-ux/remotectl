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
        key = java.util.UUID.randomUUID().toString()
        app = context.applicationContext
        Logger.add("SERVER", "bật server")
        prefs = context.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
        val page = context.assets.open("index.html").bufferedReader().use { it.readText() }
        server = object : NanoWSD(PORT) {
            override fun serveHttp(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response =
                if (allowed(session.remoteIpAddress) && session.uri.startsWith("/rec/")) video(session)
                else if (allowed(session.remoteIpAddress) && session.uri == "/files") WebFiles.serve(context.applicationContext, session, key)
                else if (allowed(session.remoteIpAddress))
                    newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "text/html; charset=utf-8", page)
                else newFixedLengthResponse(NanoHTTPD.Response.Status.FORBIDDEN, "text/plain", "forbidden")

            override fun openWebSocket(handshake: NanoHTTPD.IHTTPSession): NanoWSD.WebSocket =
                Client(handshake)
        }.also { it.start(0) } // 0 = không ngắt kết nối khi rảnh
        RecordService.sync(context)
    }

    // khóa riêng để thẻ video tải file, chỉ gửi cho người đã đăng nhập
    private var key = java.util.UUID.randomUUID().toString()

    private fun recordings() = app?.let { Recorder.dirs(it) }.orEmpty()
        .flatMap { it.listFiles()?.toList().orEmpty() }

    private fun video(s: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val name = s.uri.removePrefix("/rec/")
        val file = recordings().firstOrNull { it.name == name }
        if (s.parameters["k"]?.firstOrNull() != key || !name.matches(Regex("[0-9_-]+\\.mp4")) || file == null)
            return newError(NanoHTTPD.Response.Status.NOT_FOUND)
        val size = file.length()
        val range = Regex("bytes=(\\d+)-(\\d*)").find(s.headers["range"].orEmpty())
        val from = range?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val to = minOf(range?.groupValues?.get(2)?.toLongOrNull() ?: (size - 1), size - 1)
        if (from > to) return newError(NanoHTTPD.Response.Status.RANGE_NOT_SATISFIABLE)
        val input = java.io.FileInputStream(file)
        input.channel.position(from)
        val status = if (range == null) NanoHTTPD.Response.Status.OK else NanoHTTPD.Response.Status.PARTIAL_CONTENT
        return NanoHTTPD.newFixedLengthResponse(status, "video/mp4", input, to - from + 1).apply {
            addHeader("Accept-Ranges", "bytes")
            if (range != null) addHeader("Content-Range", "bytes $from-$to/$size")
        }
    }

    private fun newError(status: NanoHTTPD.Response.Status) =
        NanoHTTPD.newFixedLengthResponse(status, "text/plain", "")

    private fun recordState(c: Context) = JSONObject().put("type", "rec").put("on", RecordService.on(c)).put("key", key)
        .put("info", Recorder.status(c)).put("card", Recorder.useCard(c)).put("hasCard", Recorder.card(c) != null)
        .also { o ->
            val list = Recorder.files(c).asReversed()
            val dir = Recorder.target(c)
            o.put("files", org.json.JSONArray(list.map { it.name }))
                .put("sizes", org.json.JSONArray(list.map { it.length() }))
                .put("lens", org.json.JSONArray(list.map { Recorder.length(it) }))
                .put("scen", Scenarios.load(c)).put("templates", Scenarios.templates())
                .put("keepGb", Recorder.keepGb(c)).put("batch", Recorder.batch(c))
                .put("events", org.json.JSONArray(Detector.events(c).takeLast(300).map { org.json.JSONArray().put(it.first).put(it.second) }))
                .put("free", dir.usableSpace).put("total", dir.totalSpace)
        }.toString()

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
        cameraOn = false
        Camera.stop()
        Thread { runCatching { v.close(CloseCode.NormalClosure, "password", false) } }.start()
    }

    val wantsScreen get() = viewer != null && !cameraOn

    fun sendFrame(jpeg: ByteArray) {
        lastFrame = jpeg
        if (!cameraOn) send(jpeg)
    }

    @Volatile private var cameraOn = false

    fun sendCamera(jpeg: ByteArray) { if (cameraOn) send(jpeg) }

    private fun camera(on: Boolean, note: (String) -> Unit) {
        cameraOn = false
        Camera.stop()
        val c = app ?: return
        if (!on) { lastFrame?.let { send(it) }; return }
        val url = prefs?.getString("rtsp", "").orEmpty()
        if (url.isEmpty()) return note("Chưa nhập địa chỉ camera trên điện thoại")
        cameraOn = true
        Camera.start(c, url, note)
    }

    @Synchronized private fun send(jpeg: ByteArray) {
        val v = viewer ?: return
        try { v.send(jpeg) } catch (e: IOException) { if (viewer === v) viewer = null }
    }

    fun stop() {
        Talk.stop()
        cameraOn = false
        Camera.stop()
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
                    else if (msg.optString("action") == "camera") camera(msg.optBoolean("on")) { s ->
                        send(JSONObject().put("type", "note").put("text", s).toString())
                    }
                    else if (msg.optString("action") == "ptz") {
                        if (cameraOn) Ptz.move(prefs?.getString("rtsp", "").orEmpty(), msg.optString("dir")) { s ->
                            send(JSONObject().put("type", "note").put("text", s).toString())
                        }
                    }
                    else if (msg.optString("action") == "spots") {
                        app?.let { send(Spots.action(it, prefs?.getString("rtsp", "").orEmpty(), msg).toString()) }
                    }
                    else if (msg.optString("action") == "ptztest") {
                        if (msg.optBoolean("stop")) Patrol.stopTest()
                        else Patrol.test(prefs?.getString("rtsp", "").orEmpty(),
                            msg.optString("steps").filter { it in "←→↑↓" }.take(Scenarios.MAX_STEPS)) { s ->
                            // không được gửi mạng trên luồng chính
                            Thread { runCatching {
                                send(JSONObject().put("type", "note").put("text", s).toString())
                            } }.start()
                        }
                    }
                    else if (msg.optString("action") == "reset") app?.let { c -> Reset.run(c) }
                    else if (msg.optString("action") == "detect") app?.let { c ->
                        msg.optJSONObject("set")?.let { Detector.save(c, it) }
                        send(JSONObject().put("type", "detect").put("cfg", Detector.config(c))
                            .put("status", Detector.status).put("topic", Notify.topic(c) ?: "").toString())
                    }
                    else if (msg.optString("action") == "notifs") app?.let { send(Notifications.action(it, msg).toString()) }
                    else if (msg.optString("action") == "flow") app?.let { send(Flow.action(it, msg).toString()) }
                    else if (msg.optString("action") == "talk") Sounds.talk(msg.optString("d"))
                    else if (msg.optString("action") == "camtalk") {
                        if (msg.has("d")) Talk.send(android.util.Base64.decode(msg.optString("d"), android.util.Base64.DEFAULT))
                        else if (msg.optBoolean("on")) Talk.start(prefs?.getString("rtsp", "").orEmpty()) { s ->
                            send(JSONObject().put("type", "note").put("text", s).toString())
                        }
                        else Talk.stop()
                    }
                    else if (msg.optString("action") == "sounds") app?.let { c ->
                        msg.optJSONArray("save")?.let { Sounds.save(c, it) }
                        if (msg.has("rec")) {
                            val file = "ghi_" + System.currentTimeMillis()
                            java.io.File(Sounds.dir(c), file).writeBytes(android.util.Base64.decode(msg.optString("rec"), android.util.Base64.DEFAULT))
                            Sounds.save(c, Sounds.load(c).put(JSONObject().put("name", "Ghi âm").put("file", file)
                                .put("every", 60).put("from", 6).put("to", 22).put("on", false)))
                        }
                        msg.optJSONObject("test")?.let { Sounds.play(c, it) }
                        send(JSONObject().put("type", "sounds").put("items", Sounds.load(c)).toString())
                    }
                    else if (msg.optString("action") == "msg") app?.let { c ->
                        Messenger.handle(c, msg) { s -> send(s) }
                    }
                    else if (msg.optString("action") == "device") {
                        app?.let { c -> Device.handle(c, msg) { s -> runCatching { send(s) } } }
                    }
                    else if (msg.optString("action") == "screen") app?.let { c -> send(Panel.screen(c, msg)) }
                    else if (msg.optString("action") == "loc") app?.let { c -> Panel.location(c) { s -> send(s) } }
                    else if (msg.optString("action") == "rec") app?.let { c ->
                        msg.optJSONArray("del")?.let { names ->
                            val wanted = (0 until names.length()).map { names.optString(it) }.toSet()
                            // chỉ xóa file nằm trong danh sách đã ghi xong
                            val gone = Recorder.files(c).filter { it.name in wanted }.count { it.delete() }
                            Logger.add("REC", "xóa $gone video theo yêu cầu từ web")
                        }
                        if (msg.has("on")) RecordService.set(c, msg.optBoolean("on"))
                        if (msg.has("card") && (!msg.optBoolean("card") || Recorder.card(c) != null))
                            Recorder.setCard(c, msg.optBoolean("card"))
                        if (msg.has("keepGb")) Recorder.setClean(c, msg.optInt("keepGb"), msg.optInt("batch"))
                        msg.optJSONObject("scen")?.let { Scenarios.save(c, it) }
                        send(recordState(c))
                    }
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
                        if (msg.optString("action") != "cursor") Logger.add("CMD", msg.optString("action") + if (onCommand == null) " (Trợ năng chưa bật)" else "")
                        if (!cameraOn) onCommand?.invoke(msg)
                        else if (msg.optString("action") == "swipe") {
                            val dx = msg.optDouble("x2") - msg.optDouble("x1")
                            val dy = msg.optDouble("y2") - msg.optDouble("y1")
                            val dir = if (Math.abs(dx) > Math.abs(dy)) { if (dx > 0) "right" else "left" }
                                else { if (dy > 0) "down" else "up" }
                            Logger.add("PTZ", "vuốt $dir")
                            Ptz.move(prefs?.getString("rtsp", "").orEmpty(), dir) { s ->
                                send(JSONObject().put("type", "note").put("text", s).toString())
                            }
                        }
                    }
                } else if (ok && msg.optString("type") == "auth" && checkToken(msg.optString("token"), password)) {
                    cameraOn = false
                    Camera.stop()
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
            if (viewer === this) { viewer = null; cameraOn = false; Camera.stop(); Talk.stop() }
        }
        override fun onPong(pong: NanoWSD.WebSocketFrame?) {}
        override fun onException(exception: IOException?) {
            if (viewer === this) viewer = null
        }
    }
}
