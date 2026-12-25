package com.example.remotectl

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ghi camera RTSP 24/24 thành các file MP4 10 phút, chép thẳng dữ liệu nên nhẹ máy. */
object Recorder {
    val GB_CHOICES = listOf(1, 2, 5, 10, 20)
    val BATCH_CHOICES = listOf(1, 2, 5, 10)
    private fun prefs(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
    fun keepGb(c: Context) = prefs(c).getInt("keep_gb", 5)
    fun batch(c: Context) = prefs(c).getInt("del_n", 1)
    fun setClean(c: Context, gb: Int, n: Int) {
        prefs(c).edit().putInt("keep_gb", if (gb in GB_CHOICES) gb else 5)
            .putInt("del_n", if (n in BATCH_CHOICES) n else 1).apply()
    }

    private val main = Handler(Looper.getMainLooper())
    private var context: Context? = null
    private var url = ""
    private var player: ExoPlayer? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    private var muxer: MediaMuxer? = null
    private var file: File? = null
    private var track = 0
    private var started = 0L
    private var plan = ""
    private var firstUs = 0L
    private var lastUs = -1L
    @Volatile private var alive = 0L

    /** File đang ghi dở, chưa xem được. */
    val current get() = if (muxer != null) file?.name else null

    /** Thư mục của app trên bộ nhớ trong, và trên thẻ nhớ nếu có. */
    private fun internal(c: Context) = File(c.getExternalFilesDir(null), "rec")
    fun card(c: Context): File? = c.getExternalFilesDirs(null).drop(1).firstOrNull { it != null }?.let { File(it, "rec") }
    fun useCard(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE).getBoolean("rec_sd", false)
    fun dirs(c: Context) = listOfNotNull(internal(c), card(c))
    fun target(c: Context) = (if (useCard(c)) card(c) else null) ?: internal(c)

    /** Các đoạn đã ghi xong, cũ trước mới sau. */
    fun files(c: Context) = dirs(c).flatMap { it.listFiles()?.toList().orEmpty() }
        .filter { it.name.length == 23 && it.name.endsWith(".mp4") && it.name != current }
        .sortedBy { it.name }

    /** Số giây của một đoạn, tính từ giờ bắt đầu (tên file) đến lần ghi cuối. */
    fun length(f: File): Long = runCatching {
        val start = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).parse(f.name.take(19))!!.time
        ((f.lastModified() - start) / 1000).coerceIn(1, 1800)
    }.getOrDefault(1)

    fun setCard(c: Context, value: Boolean) {
        c.getSharedPreferences("remotectl", Context.MODE_PRIVATE).edit().putBoolean("rec_sd", value).commit()
        close() // khung hình chính kế tiếp sẽ mở file mới ở nơi mới
    }

    fun status(c: Context): String {
        val running = current != null && SystemClock.elapsedRealtime() - alive < 10_000
        val state = when {
            c.getSharedPreferences("remotectl", Context.MODE_PRIVATE).getString("rtsp", "").isNullOrEmpty() ->
                "Chưa nhập địa chỉ camera"
            !RecordService.on(c) -> "Đã dừng"
            running -> "Đang ghi: $current (${Scenarios.active(c)?.optString("name")})"
            Scenarios.active(c)?.optBoolean("rec") != true -> "Đang nghỉ theo kịch bản"
            context != null -> "Đang kết nối camera..."
            else -> "Chưa chạy"
        }
        val dir = target(c).apply { mkdirs() }
        val place = if (dir == internal(c)) "bộ nhớ máy" else "thẻ nhớ"
        val missing = if (useCard(c) && card(c) == null) " (không thấy thẻ nhớ)" else ""
        return "$state\nLưu vào: $place$missing\nCòn trống: ${dir.usableSpace / (1L shl 30)} GB"
    }

    fun start(c: Context, address: String) {
        main.post {
            if (context != null && address == url) return@post
            halt()
            if (address.isEmpty()) return@post
            val app = c.applicationContext
            context = app
            url = address
            wake = (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "remotectl:rec").apply { acquire() }
            @Suppress("DEPRECATION")
            val lock = (app.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "remotectl:rec")
            wifi = lock.apply { acquire() }
            connect()
            Patrol.start(app, address)
            main.postDelayed(watchdog, 30_000)
        }
    }

    fun stop() { main.post { halt() } }

    private fun halt() {
        main.removeCallbacks(watchdog)
        Patrol.stop()
        disconnect()
        wake?.release(); wake = null
        wifi?.release(); wifi = null
        context = null
    }

    // mất mạng hoặc camera khởi động lại thì tự nối lại
    private val watchdog = object : Runnable {
        override fun run() {
            if (SystemClock.elapsedRealtime() - alive > 30_000) {
                Logger.add("REC", "không nhận được hình, nối lại")
                disconnect()
                connect()
            }
            main.postDelayed(this, 30_000)
        }
    }

    private fun connect() {
        val c = context ?: return
        alive = SystemClock.elapsedRealtime()
        try {
            val renderers = RenderersFactory { _, _, _, _, _ ->
                arrayOf(Sink(C.TRACK_TYPE_VIDEO), Sink(C.TRACK_TYPE_AUDIO))
            }
            val p = ExoPlayer.Builder(c, renderers).build()
            player = p
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) = Logger.error("REC", error)
            })
            p.setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true).setSocketFactory(RtspFix)
                .createMediaSource(MediaItem.fromUri(url)))
            p.prepare()
            p.play()
        } catch (e: Exception) {
            Logger.error("REC", e)
        }
    }

    private fun disconnect() {
        player?.release()
        player = null
        close()
    }

    @Synchronized private fun write(format: Format, buffer: DecoderInputBuffer) {
        val data = buffer.data ?: return
        val now = SystemClock.elapsedRealtime()
        alive = now
        try {
            // chỉ mở file mới ở khung hình chính để file nào cũng xem được từ đầu
            val s = context?.let { Scenarios.active(it) }
            if (s == null || !s.getBoolean("rec")) { close(); return }
            if (buffer.isKeyFrame && (muxer == null || plan != s.toString() ||
                    now - started >= s.getInt("min") * 60_000L)) {
                close()
                plan = s.toString()
                open(format)
                started = now
                firstUs = buffer.timeUs
            }
            val m = muxer ?: return
            val us = buffer.timeUs - firstUs
            if (us <= lastUs) return
            lastUs = us
            buffer.flip()
            val info = MediaCodec.BufferInfo()
            info.set(0, data.limit(), us, if (buffer.isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            m.writeSampleData(track, data, info)
        } catch (e: Exception) {
            Logger.error("REC", e)
            close()
        }
    }

    private fun open(format: Format) {
        val dir = target(context ?: return).apply { mkdirs() }
        clean(dir)
        val mime = format.sampleMimeType ?: return
        if (mime != MimeTypes.VIDEO_H264 && mime != MimeTypes.VIDEO_H265) return
        val video = MediaFormat.createVideoFormat(mime,
            if (format.width > 0) format.width else 1280, if (format.height > 0) format.height else 720)
        format.initializationData.forEachIndexed { i, bytes ->
            video.setByteBuffer("csd-$i", java.nio.ByteBuffer.wrap(bytes))
        }
        val f = File(dir, SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date()) + ".mp4")
        val m = MediaMuxer(f.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        track = m.addTrack(video)
        m.start()
        muxer = m
        file = f
        lastUs = -1
        Logger.add("REC", "ghi ${f.name}")
    }

    @Synchronized private fun close() {
        val m = muxer ?: return
        muxer = null
        runCatching { m.stop() }.onFailure { file?.delete() }
        runCatching { m.release() }
    }

    /** Gần đầy thì xóa từng đợt bản cũ nhất cho đến khi đủ chỗ. */
    private fun clean(dir: File) {
        val c = context ?: return
        val old = dir.listFiles()?.filter { it.name.endsWith(".mp4") }?.sortedBy { it.name }
            ?.toMutableList() ?: return
        // không đòi quá nửa dung lượng, phòng thẻ nhớ nhỏ
        val keep = minOf(keepGb(c) * (1L shl 30), dir.totalSpace / 2)
        while (dir.usableSpace < keep && old.isNotEmpty())
            repeat(minOf(batch(c), old.size)) {
                val f = old.removeAt(0)
                if (f.delete()) Logger.add("REC", "đầy, xóa ${f.name}")
            }
    }

    /** Nhận dữ liệu nén từ camera, không giải mã. Kênh tiếng được đọc rồi bỏ. */
    private class Sink(private val type: Int) : BaseRenderer(type) {
        private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        private var format: Format? = null

        override fun getName() = "sink"
        override fun supportsFormat(format: Format) = RendererCapabilities.create(C.FORMAT_HANDLED)
        override fun isReady() = true
        override fun isEnded() = false

        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            while (true) {
                buffer.clear()
                val holder = formatHolder
                holder.clear()
                when (readSource(holder, buffer, 0)) {
                    C.RESULT_FORMAT_READ -> format = holder.format
                    C.RESULT_BUFFER_READ -> {
                        if (buffer.isEndOfStream) return
                        if (type == C.TRACK_TYPE_VIDEO) format?.let { write(it, buffer) }
                    }
                    else -> return
                }
            }
        }
    }
}
