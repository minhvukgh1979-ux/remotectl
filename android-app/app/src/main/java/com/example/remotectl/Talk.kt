package com.example.remotectl

import android.net.Uri
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Giữ nút để nói ra loa camera, dùng chung cho app và web. */
object Talk {
    private val queue = Executors.newSingleThreadScheduledExecutor()
    private var camera: CameraTalk? = null
    private var idle: ScheduledFuture<*>? = null

    fun start(rtsp: String, auto: Boolean = false, note: (String) -> Unit) {
        if (!auto) Sounds.hush()
        queue.execute {
            end()
            try {
                val uri = Uri.parse(rtsp)
                val info = uri.userInfo.orEmpty()
                val host = uri.host ?: error("chưa nhập địa chỉ camera")
                val c = CameraTalk(host, if (uri.port > 0) uri.port else 554,
                    info.substringBefore(':'), info.substringAfter(':', ""),
                    uri.path?.takeIf { it.length > 1 } ?: "/onvif1") { Logger.add("TALK", it) }
                c.open()
                camera = c
                watch()
                runCatching { note("Đang nói ra loa camera") }
            } catch (e: Exception) {
                Logger.add("TALK", "không mở được: ${e.message}")
                runCatching { note("Không nói được ra loa camera: ${e.message}") }
            }
        }
    }

    fun send(pcm: ByteArray) {
        queue.execute {
            val c = camera ?: return@execute
            try { c.write(pcm); watch() }
            catch (e: Exception) { Logger.add("TALK", "đứt: ${e.message}"); end() }
        }
    }

    fun stop() { queue.execute { end() } }

    // quá 5 giây không có tiếng (rớt mạng, không nhả được nút) thì tự đóng
    private fun watch() {
        idle?.cancel(false)
        idle = queue.schedule(Runnable { end() }, 5, TimeUnit.SECONDS)
    }

    private fun end() {
        idle?.cancel(false)
        camera?.close()
        camera = null
    }
}
