package com.example.remotectl

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.*
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import org.json.JSONObject
import java.io.File
import java.util.Calendar

/** Nhận diện người, vật trên hình camera ngay trên máy. */
object Detector {
    private val main = Handler(Looper.getMainLooper())
    private val worker by lazy { Handler(HandlerThread("detect").apply { start() }.looper) }
    private var app: Context? = null
    private var player: ExoPlayer? = null
    private var reader: ImageReader? = null
    private var model: ObjectDetector? = null
    private var running = ""
    private var hot = false
    @Volatile private var last = 0L
    @Volatile private var alive = 0L
    private var told = 0L
    @Volatile var status = "Đang tắt"
    private val names = mapOf("person" to "Người", "cat" to "Mèo", "dog" to "Chó", "car" to "Ô tô", "motorcycle" to "Xe máy")

    private fun prefs(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
    fun config(c: Context): JSONObject {
        val o = JSONObject("""{"on":false,"ms":1000,"person":true,"pet":false,"car":false,"moto":false,"level":1,"from":0,"to":24,"mark":true,"notify":true,"say":false,"text":"Xin chào","cool":60,"hot":true,"temp":42}""")
        val saved = JSONObject(prefs(c).getString("detect", "{}")!!)
        for (k in saved.keys()) o.put(k, saved.get(k))
        return o
    }
    fun save(c: Context, o: JSONObject) {
        prefs(c).edit().putString("detect", o.toString()).commit()
        if (o.optBoolean("notify")) Notify.enable(c)
        RecordService.sync(c)
    }
    fun temp(c: Context) = (c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10

    /** Mỗi dòng: thời điểm (mili giây), tên đối tượng. */
    fun events(c: Context): List<Pair<Long, String>> = synchronized(this) {
        File(c.filesDir, "events.txt").takeIf { it.exists() }?.readLines().orEmpty().mapNotNull {
            val p = it.split(",", limit = 2)
            p[0].toLongOrNull()?.let { t -> t to p.getOrElse(1) { "" } }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            runCatching { check() }.onFailure { Logger.error("DETECT", it) }
            main.postDelayed(this, 15_000)
        }
    }

    fun start(c: Context) {
        app = c.applicationContext
        main.removeCallbacks(tick)
        main.post(tick)
    }

    private fun check() {
        val c = app ?: return
        val s = config(c)
        val url = prefs(c).getString("rtsp", "").orEmpty()
        val t = temp(c)
        hot = s.getBoolean("hot") && (t >= s.getInt("temp") || hot && t > s.getInt("temp") - 2)
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val from = s.getInt("from")
        val to = s.getInt("to")
        val inside = if (from < to) h >= from && h < to else h >= from || h < to
        status = when {
            !s.getBoolean("on") -> "Đang tắt"
            url.isEmpty() -> "Chưa nhập địa chỉ camera"
            !inside -> "Ngoài khung giờ"
            hot -> "Tạm nghỉ vì máy nóng ($t°C)"
            else -> "Đang theo dõi, pin $t°C"
        }
        val want = if (status.startsWith("Đang theo dõi")) s.toString() + url else ""
        val stalled = want.isNotEmpty() && SystemClock.elapsedRealtime() - alive > 60_000
        if (want == running && !stalled) return
        release()
        running = want
        if (want.isNotEmpty()) open(c, s, url)
    }

    private fun open(c: Context, s: JSONObject, url: String) {
        alive = SystemClock.elapsedRealtime()
        val wanted = mutableListOf<String>()
        if (s.getBoolean("person")) wanted.add("person")
        if (s.getBoolean("pet")) wanted.addAll(listOf("cat", "dog"))
        if (s.getBoolean("car")) wanted.add("car")
        if (s.getBoolean("moto")) wanted.add("motorcycle")
        if (wanted.isEmpty()) return
        model = ObjectDetector.createFromOptions(c, ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("efficientdet_lite0.tflite").build())
            .setScoreThreshold(floatArrayOf(0.65f, 0.5f, 0.35f)[s.getInt("level").coerceIn(0, 2)])
            .setCategoryAllowlist(wanted).setMaxResults(5).build())
        val p = ExoPlayer.Builder(c).build()
        player = p
        p.volume = 0f
        fun surface(w: Int, h: Int) {
            val r = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 3)
            r.setOnImageAvailableListener({ source ->
                runCatching {
                    source.acquireLatestImage()?.use { image ->
                        val now = SystemClock.elapsedRealtime()
                        alive = now
                        if (now - last >= s.getInt("ms")) {
                            last = now
                            val jpeg = Camera.jpeg(image)
                            val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                            val seen = model?.detect(BitmapImageBuilder(bitmap).build())?.detections().orEmpty()
                            seen.firstOrNull()?.let { found(c, s, it.categories()[0].categoryName()) }
                        }
                    }
                }.onFailure { Logger.error("DETECT", it) }
            }, worker)
            p.setVideoSurface(r.surface)
            val old = reader
            reader = r
            worker.post { old?.close() }
        }
        surface(640, 360)
        p.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.width != reader?.width) surface(size.width, size.height)
            }
            override fun onPlayerError(error: PlaybackException) {
                Logger.error("DETECT", error)
                running = ""
            }
        })
        p.setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true).setSocketFactory(RtspFix)
            .createMediaSource(MediaItem.fromUri(url)))
        p.prepare()
        p.play()
    }

    private fun release() {
        player?.release()
        player = null
        val r = reader
        val m = model
        reader = null
        worker.post { r?.close(); m?.close(); if (model === m) model = null }
    }

    private fun found(c: Context, s: JSONObject, label: String) {
        val now = System.currentTimeMillis()
        if (now - told < s.getInt("cool") * 1000L) return
        told = now
        val name = names[label] ?: label
        if (s.getBoolean("mark")) synchronized(this) {
            val f = File(c.filesDir, "events.txt")
            val old = if (f.exists()) f.readLines().takeLast(1999) else emptyList()
            f.writeText((old + "$now,$name").joinToString("\n"))
        }
        if (s.getBoolean("notify")) Notify.send(c, "Camera phát hiện: $name")
        if (s.getBoolean("say")) Sounds.play(c, JSONObject().put("say", s.getString("text")))
    }
}
