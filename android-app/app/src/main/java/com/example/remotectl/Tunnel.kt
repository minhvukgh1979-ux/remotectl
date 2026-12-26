package com.example.remotectl

import android.content.Context
import java.io.File

/** Chạy cloudflared đóng gói sẵn trong APK để có địa chỉ https công khai. */
object Tunnel {
    @Volatile var status = "Đang tạo địa chỉ công khai..."
        private set
    @Volatile var onStatus: ((String) -> Unit)? = null
    private var process: Process? = null

    private fun update(s: String) { status = s; Logger.add("TUNNEL", s); onStatus?.invoke(s) }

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
                    url.find(line)?.let { if (process === p) { update(it.value); Notify.send(context, it.value); Messenger.onLink(context, it.value); Phrase.publish(context, it.value); resend(context, it.value) } }
                }
            }
            if (process === p) update("Đường hầm đã dừng: $last")
        }.start()
    }

    // ntfy chỉ giữ tin vài giờ, nên gửi nhắc lại link đang dùng
    private fun resend(context: Context, link: String) {
        Thread {
            while (true) {
                Thread.sleep(6 * 3600_000L)
                if (status != link) break
                Notify.send(context, link)
                Phrase.publish(context, link)
            }
        }.start()
    }

    fun stop() {
        val p = process
        process = null
        p?.destroy()
    }
}
