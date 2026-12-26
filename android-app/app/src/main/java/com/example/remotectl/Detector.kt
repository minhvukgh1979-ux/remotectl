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
    // camera chỉ chịu 2 kết nối (ghi hình + 1), nên lúc đang xem thì không mở thêm
    @Volatile private var webLive = false
    private var phoneLive = false
    private var active: Pair<JSONObject, String>? = null

    fun web(on: Boolean) { webLive = on; if (on) runCatching { check() } }
    fun phone(on: Boolean) { phoneLive = on; if (on) runCatching { check() } }

    /** Hình lấy từ phần xem trực tiếp trên web. */
    fun feed(jpeg: ByteArray) {
        if (!webLive) return
        worker.post { runCatching { analyse(jpeg) }.onFailure { Logger.error("DETECT", it) } }
    }

    private fun gap(s: JSONObject) = if (s.getBoolean("follow")) minOf(s.getInt("ms"), 500) else s.getInt("ms")

    private fun analyse(jpeg: ByteArray) {
        val c = app ?: return
        val (s, url) = active ?: return
        val motion = s.getBoolean("motion")
        val m = model
        if (!motion && m == null) return
        val now = SystemClock.elapsedRealtime()
        alive = now
        if (now - last < gap(s)) return
        last = now
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        if (motion) { if (moving(bitmap, s.getInt("level"))) found(c, s, "motion"); return }
        val seen = m!!.detect(BitmapImageBuilder(bitmap).build()).detections()
        if (s.getBoolean("follow")) follow(s, url, seen.map { d -> d.boundingBox().let {
            Triple(it.centerX() / bitmap.width, it.centerY() / bitmap.height, it.width() * it.height())
        } })
        seen.firstOrNull()?.let { found(c, s, it.categories()[0].categoryName()) }
    }
    private var before: IntArray? = null

    /** So hai hình thu nhỏ; bỏ qua khi camera đang xoay hoặc cả khung đổi (bật đèn, hồng ngoại). */
    private fun moving(picture: android.graphics.Bitmap, level: Int): Boolean {
        if (System.currentTimeMillis() - Ptz.movedAt < 4000) { before = null; return false }
        val small = android.graphics.Bitmap.createScaledBitmap(picture, 64, 36, true)
        val px = IntArray(64 * 36)
        small.getPixels(px, 0, 64, 0, 0, 64, 36)
        for (i in px.indices) px[i] = ((px[i] shr 16 and 255) + (px[i] shr 8 and 255) + (px[i] and 255)) / 3
        val old = before
        before = px
        if (old == null) return false
        val shift = (px.sum() - old.sum()) / px.size
        val part = px.indices.count { Math.abs(px[it] - old[it] - shift) > 25 }.toFloat() / px.size
        return part > floatArrayOf(0.04f, 0.015f, 0.006f)[level.coerceIn(0, 2)] && part < 0.7f
    }

    @Volatile var followedAt = 0L
    private var target: Pair<Float, Float>? = null // tâm đối tượng đang bám, tính theo tỉ lệ khung
    private var streak = 0
    private var missedAt = 0L
    @Volatile var status = "Đang tắt"
    private val names = mapOf("person" to "Người", "cat" to "Mèo", "dog" to "Chó", "car" to "Ô tô", "motorcycle" to "Xe máy", "motion" to "Chuyển động")

    private fun prefs(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
    fun config(c: Context): JSONObject {
        val o = JSONObject("""{"on":false,"motion":false,"ms":1000,"person":true,"pet":false,"car":false,"moto":false,"level":1,"from":0,"to":24,"follow":false,"flip":false,"mark":true,"notify":true,"say":false,"text":"Xin chào","cool":60,"hot":true,"temp":42}""")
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
    /** Chỉ trả những lần phát hiện còn video: xóa video thì dòng và vạch đỏ cũng mất theo. */
    fun events(c: Context): List<Pair<Long, String>> {
        val format = java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.US)
        // tên tệp là giờ bắt đầu, lần sửa cuối là giờ kết thúc; tính cả đoạn đang ghi
        val spans = Recorder.dirs(c).flatMap { it.listFiles()?.toList().orEmpty() }
            .filter { it.name.length == 23 && it.name.endsWith(".mp4") }
            .mapNotNull { f -> runCatching { format.parse(f.name.take(19))!!.time - 1000 to f.lastModified() + 5000 }.getOrNull() }
        return allEvents(c).filter { e -> spans.any { e.first >= it.first && e.first <= it.second } }
    }

    private fun allEvents(c: Context): List<Pair<Long, String>> = synchronized(this) {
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
            phoneLive -> "Tạm nghỉ khi đang xem camera trên điện thoại"
            else -> "Đang theo dõi, pin $t°C"
        }
        val want = if (status.startsWith("Đang theo dõi")) s.toString() + url + webLive else ""
        val stalled = !webLive && want.isNotEmpty() && SystemClock.elapsedRealtime() - alive > 60_000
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
        before = null
        val motion = s.getBoolean("motion")
        if (!motion && wanted.isEmpty()) return
        if (!motion) model = ObjectDetector.createFromOptions(c, ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("efficientdet_lite0.tflite").build())
            .setScoreThreshold(floatArrayOf(0.65f, 0.5f, 0.35f)[s.getInt("level").coerceIn(0, 2)])
            .setCategoryAllowlist(wanted).setMaxResults(5).build())
        active = s to url
        if (webLive) return // dùng hình của phần xem trực tiếp
        val p = ExoPlayer.Builder(c).build()
        player = p
        p.volume = 0f
        fun surface(w: Int, h: Int) {
            val r = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 3)
            r.setOnImageAvailableListener({ source ->
                runCatching {
                    source.acquireLatestImage()?.use { image ->
                        alive = SystemClock.elapsedRealtime()
                        if (alive - last >= gap(s)) analyse(Camera.jpeg(image).also { Match.frame(it) })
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

    /** Giữ một đối tượng ở giữa khung: lệch nhiều thì xoay một nấc về phía đó. */
    private fun follow(s: JSONObject, url: String, points: List<Triple<Float, Float, Float>>) {
        val now = SystemClock.elapsedRealtime()
        val old = target
        // ưu tiên đối tượng gần vị trí cũ, mất dấu quá 3 giây thì chọn cái lớn nhất
        val pick = if (old != null && now - missedAt < 3000)
            points.minByOrNull { Math.hypot((it.first - old.first).toDouble(), (it.second - old.second).toDouble()) }
        else points.maxByOrNull { it.third }
        if (pick == null) { streak = 0; return }
        missedAt = now
        target = pick.first to pick.second
        if (++streak < 2) return // thấy hai lần liền mới xoay, đỡ xoay vì nhận nhầm
        if (System.currentTimeMillis() - Ptz.manualAt < 30_000 || now - followedAt < 800) return
        val x = pick.first - 0.5f
        val y = pick.second - 0.5f
        var dir = when {
            x < -0.2f -> "left"
            x > 0.2f -> "right"
            y < -0.25f -> "up"
            y > 0.25f -> "down"
            else -> return
        }
        if (s.getBoolean("flip"))
            dir = mapOf("left" to "right", "right" to "left", "up" to "down", "down" to "up").getValue(dir)
        followedAt = now
        streak = 0
        target = 0.5f to 0.5f
        Ptz.move(url, dir, true) { error -> Logger.add("FOLLOW", error) }
    }

    private fun release() {
        player?.release()
        player = null
        val r = reader
        val m = model
        reader = null
        worker.post { r?.close(); m?.close(); if (model === m) model = null }
    }

    private var marked = 0L

    private fun mark(c: Context, now: Long, label: String) = synchronized(this) {
        val f = File(c.filesDir, "events.txt")
        val old = if (f.exists()) f.readLines().takeLast(1999) else emptyList()
        f.writeText((old + "$now,${names[label] ?: label}").joinToString("\n"))
    }

    private fun found(c: Context, s: JSONObject, label: String) {
        val now = System.currentTimeMillis()
        if (now - marked >= 30_000L && s.getBoolean("mark")) { marked = now; mark(c, now, label) }
        if (now - told < s.getInt("cool") * 1000L) return
        told = now
        val name = names[label] ?: label
        if (s.getBoolean("notify")) Notify.send(c, "Camera phát hiện: $name")
        if (s.getBoolean("say")) Sounds.play(c, JSONObject().put("say", s.getString("text")))
    }
}
