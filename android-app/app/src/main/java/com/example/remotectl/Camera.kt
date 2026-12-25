package com.example.remotectl

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import java.io.ByteArrayOutputStream

/** Đọc camera qua RTSP, đổi thành JPEG rồi gửi lên trang web. */
object Camera {
    private val main = Handler(Looper.getMainLooper())
    private val worker by lazy { Handler(HandlerThread("camera").apply { start() }.looper) }
    private var player: ExoPlayer? = null
    private var reader: ImageReader? = null
    @Volatile private var last = 0L

    fun start(context: Context, url: String, note: (String) -> Unit) = main.post {
        release()
        val say = { s: String -> worker.post { runCatching { note(s) } }; Unit }
        try {
            val p = ExoPlayer.Builder(context).build()
            player = p
            // vẫn nhận kênh tiếng (tắt đi thì thư viện RTSP bị văng), chỉ tắt âm lượng
            p.volume = 0f
            surface(p, 640, 360)
            p.addListener(object : Player.Listener {
                override fun onVideoSizeChanged(size: VideoSize) {
                    val r = reader ?: return
                    if (size.width > 0 && (size.width != r.width || size.height != r.height))
                        surface(p, size.width, size.height)
                }
                override fun onPlaybackStateChanged(state: Int) = Logger.add("CAMERA", "trạng thái $state")
                override fun onRenderedFirstFrame() {
                    Logger.add("CAMERA", "đã lên hình")
                    say("Đã lên hình camera")
                }
                override fun onPlayerError(error: PlaybackException) {
                    // không ghi địa chỉ vì trong đó có mật khẩu
                    Logger.error("CAMERA", error)
                    say("Lỗi camera: ${error.errorCodeName}. Bấm Camera hai lần để thử lại")
                }
            })
            p.setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true).setSocketFactory(RtspFix)
                .createMediaSource(MediaItem.fromUri(url)))
            p.prepare()
            p.play()
            say("Đang kết nối camera...")
        } catch (e: Exception) {
            say("Không mở được camera, kiểm tra địa chỉ")
        }
    }

    fun stop() { main.post { release() } }

    private fun release() {
        player?.release()
        player = null
        val old = reader
        reader = null
        worker.post { old?.close() }
    }

    private fun surface(p: ExoPlayer, w: Int, h: Int) {
        val r = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 3)
        r.setOnImageAvailableListener({ source ->
            runCatching {
                source.acquireLatestImage()?.use { image ->
                    val now = System.currentTimeMillis()
                    if (now - last >= 125) { // tối đa 8 hình/giây
                        last = now
                        HostServer.sendCamera(jpeg(image))
                    }
                }
            }.onFailure { Logger.error("CAMERA", it) }
        }, worker)
        p.setVideoSurface(r.surface)
        val old = reader
        reader = r
        worker.post { old?.close() }
    }

    private fun jpeg(image: Image): ByteArray {
        val crop = image.cropRect
        val w = crop.width() and 1.inv()
        val h = crop.height() and 1.inv()
        val out = ByteArray(w * h * 3 / 2) // NV21: Y rồi tới V, U xen kẽ
        fun copy(index: Int, pw: Int, ph: Int, x: Int, y: Int, start: Int, step: Int) {
            val plane = image.planes[index]
            val buf = plane.buffer
            var o = start
            for (row in 0 until ph) {
                val base = (row + y) * plane.rowStride + x * plane.pixelStride
                for (col in 0 until pw) {
                    out[o] = buf.get(base + col * plane.pixelStride)
                    o += step
                }
            }
        }
        copy(0, w, h, crop.left, crop.top, 0, 1)
        copy(2, w / 2, h / 2, crop.left / 2, crop.top / 2, w * h, 2)
        copy(1, w / 2, h / 2, crop.left / 2, crop.top / 2, w * h + 1, 2)
        val stream = ByteArrayOutputStream()
        YuvImage(out, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 65, stream)
        return stream.toByteArray()
    }
}
