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
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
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
        Detector.web(true) // nhận dạng nhả kết nối riêng trước khi mở xem trực tiếp
        val say = { s: String -> worker.post { runCatching { note(s) } }; Unit }
        try {
            val renderers = object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(c: Context, float: Boolean, params: Boolean): AudioSink =
                    DefaultAudioSink.Builder(c).setAudioProcessors(arrayOf<AudioProcessor>(TeeAudioProcessor(tap))).build()
            }
            val p = ExoPlayer.Builder(context, renderers).build()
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

    private val tap = object : TeeAudioProcessor.AudioBufferSink {
        private var rate = 8000
        private var channels = 1
        private var pcm16 = false
        private val out = ByteArrayOutputStream()
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
            rate = sampleRateHz
            channels = channelCount
            pcm16 = encoding == C.ENCODING_PCM_16BIT
            out.reset()
        }
        override fun handleBuffer(buffer: ByteBuffer) {
            if (!pcm16) return
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            out.write(bytes)
            if (out.size() >= rate * channels * 2 / 5) {
                val packet = ByteBuffer.allocate(8 + out.size()).put('A'.code.toByte()).put('U'.code.toByte())
                    .put(channels.toByte()).put(0).putInt(rate).put(out.toByteArray()).array()
                out.reset()
                worker.post { HostServer.sendCamera(packet) }
            }
        }
    }

    fun stop() { main.post { release(); Detector.web(false) } }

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
                    if (now - last >= 80) { // tối đa 12 hình/giây
                        last = now
                        val picture = jpeg(image)
                        Detector.feed(picture)
                        Match.frame(picture)
                        HostServer.sendCamera(picture)
                    }
                }
            }.onFailure { Logger.error("CAMERA", it) }
        }, worker)
        p.setVideoSurface(r.surface)
        val old = reader
        reader = r
        worker.post { old?.close() }
    }

    fun jpeg(image: Image): ByteArray {
        val crop = image.cropRect
        val w = crop.width() and 1.inv()
        val h = crop.height() and 1.inv()
        val out = ByteArray(w * h * 3 / 2) // NV21: Y rồi tới V, U xen kẽ
        fun copy(index: Int, pw: Int, ph: Int, x: Int, y: Int, start: Int, step: Int) {
            val plane = image.planes[index]
            val buf = plane.buffer
            var o = start
            val ps = plane.pixelStride
            val line = ByteArray((pw - 1) * ps + 1) // đọc cả dòng một lần, nhanh hơn từng điểm
            for (row in 0 until ph) {
                buf.position((row + y) * plane.rowStride + x * ps)
                if (ps == 1 && step == 1) { buf.get(out, o, pw); o += pw }
                else {
                    buf.get(line)
                    for (col in 0 until pw) { out[o] = line[col * ps]; o += step }
                }
            }
        }
        copy(0, w, h, crop.left, crop.top, 0, 1)
        copy(2, w / 2, h / 2, crop.left / 2, crop.top / 2, w * h, 2)
        copy(1, w / 2, h / 2, crop.left / 2, crop.top / 2, w * h + 1, 2)
        val stream = ByteArrayOutputStream()
        YuvImage(out, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 80, stream)
        return stream.toByteArray()
    }
}
