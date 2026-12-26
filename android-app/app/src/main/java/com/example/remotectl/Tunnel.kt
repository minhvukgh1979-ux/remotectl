package com.example.remotectl

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Chạy cloudflared đóng gói sẵn trong APK để có địa chỉ https công khai, hỏng thì tự tạo lại. */
object Tunnel {
    @Volatile var status = "Đang tạo địa chỉ công khai..."
        private set
    @Volatile var onStatus: ((String) -> Unit)? = null
    @Volatile private var process: Process? = null
    @Volatile private var link: String? = null
    @Volatile private var failures = 0 // số lần liền tạo link mà không lần nào vào được

    private fun update(s: String) { status = s; Logger.add("TUNNEL", s); onStatus?.invoke(s) }

    @Synchronized
    fun start(context: Context) {
        stop()
        update("Đang tạo địa chỉ công khai...")
        val bin = File(context.applicationInfo.nativeLibraryDir, "libcloudflared.so")
        if (!bin.exists()) return update("APK này thiếu cloudflared (hãy build bằng GitHub Actions)")
        val p = try {
            ProcessBuilder(bin.path, "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:${HostServer.PORT}")
                .redirectErrorStream(true)
                .apply { environment()["HOME"] = context.filesDir.path }
                .start()
        } catch (e: Exception) { return update("Không chạy được cloudflared: ${e.message}") }
        process = p
        Thread {
            val url = Regex("https://[a-z0-9]+(-[a-z0-9]+)+\\.trycloudflare\\.com")
            var last = ""
            runCatching {
                p.inputStream.bufferedReader().forEachLine { line ->
                    last = line
                    Logger.add("CF", line)
                    val found = url.find(line)?.value
                    if (found != null && process === p && link == null) { link = found; update(found) }
                }
            }
            if (process === p) update("Đường hầm đã dừng: $last")
        }.start()
        Thread { watch(context, p) }.start()
    }

    private fun ok(address: String): Boolean = runCatching {
        val h = URL(address).openConnection() as HttpURLConnection
        h.connectTimeout = 10_000
        h.readTimeout = 10_000
        h.useCaches = false
        val code = h.responseCode
        h.disconnect()
        code == 200
    }.getOrDefault(false)

    private fun announce(context: Context, address: String) {
        Notify.send(context, address)
        Messenger.onLink(context, address)
        Phrase.publish(context, address)
    }

    /** Kiểm tra link: vào được mới gửi đi; hỏng lâu (mà máy vẫn có mạng) thì tạo link khác. */
    private fun watch(context: Context, p: Process) {
        var sent = false
        var bad = 0
        var sentAt = 0L
        while (process === p) {
            // chờ 20 giây cho link mới có hiệu lực, sau khi đã tốt thì mỗi phút xem lại
            Thread.sleep(if (sent && bad == 0) 60_000L else 20_000L)
            if (process !== p) return
            val address = link
            val dead = !p.isAlive
            if (!dead && address != null && ok(address)) {
                bad = 0
                failures = 0
                // ntfy chỉ giữ tin vài giờ, nên gửi nhắc lại mỗi 6 giờ
                val now = System.currentTimeMillis()
                if (!sent) announce(context, address)
                else if (now - sentAt >= 6 * 3600_000L) { Notify.send(context, address); Phrase.publish(context, address) }
                if (!sent || now - sentAt >= 6 * 3600_000L) sentAt = now
                sent = true
                continue
            }
            // mất mạng thì chưa phải lỗi link
            if (!ok("https://www.cloudflare.com/cdn-cgi/trace")) { bad = 0; continue }
            bad++
            Logger.add("TUNNEL", "kiểm tra link không được, lần $bad")
            // link chưa gửi: cho 3 phút; link đã chạy tốt: hỏng 3 lần liền
            if (!dead && bad < (if (sent) 3 else 9)) continue
            failures++
            if (!sent && failures >= 3 && !dead && address != null) {
                // có thể chính máy này không tự kiểm tra được: cứ gửi, không tạo lại mãi
                Logger.add("TUNNEL", "không tự kiểm tra được, vẫn gửi link")
                failures = 0
                announce(context, address)
                sentAt = System.currentTimeMillis()
                sent = true
                bad = 0
                continue
            }
            // lỗi liên tiếp thì giãn dần (tối đa 15 phút) để khỏi bị chặn vì tạo quá nhiều
            val wait = minOf(30_000L shl minOf(failures - 1, 5), 900_000L)
            update("Link lỗi, sẽ tạo link mới sau ${wait / 1000} giây")
            Thread.sleep(wait)
            restart(context, p)
            return
        }
    }

    @Synchronized
    private fun restart(context: Context, old: Process) {
        if (process === old) start(context) // người dùng đã bấm Dừng thì thôi
    }

    @Synchronized
    fun stop() {
        val p = process
        process = null
        link = null
        p?.destroy()
    }
}
