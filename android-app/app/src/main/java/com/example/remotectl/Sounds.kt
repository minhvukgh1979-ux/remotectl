package com.example.remotectl

import android.content.Context
import android.media.*
import android.os.*
import android.speech.tts.TextToSpeech
import android.util.Base64
import org.json.*
import java.io.File
import java.util.*
import java.util.concurrent.Executors

/** Lịch phát tiếng ra loa: đọc chữ hoặc phát tệp nhạc, lặp mỗi N phút trong khung giờ. */
object Sounds {
    private val main = Handler(Looper.getMainLooper())
    private val last = HashMap<String, Long>()
    private var tts: TextToSpeech? = null
    private var app: Context? = null

    fun dir(c: Context) = File(c.filesDir, "sounds").apply { mkdirs() }
    private fun prefs(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
    fun load(c: Context) = JSONArray(prefs(c).getString("sounds", "[]"))
    fun save(c: Context, a: JSONArray) { prefs(c).edit().putString("sounds", a.toString()).apply() }

    private val tick = object : Runnable {
        override fun run() {
            val c = app ?: return
            runCatching {
                val a = load(c)
                val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                for (i in 0 until a.length()) {
                    val s = a.getJSONObject(i)
                    val from = s.optInt("from", 0)
                    val to = s.optInt("to", 24)
                    val inside = if (from < to) h >= from && h < to else h >= from || h < to
                    val key = s.optString("name") + s.optString("say") + s.optString("file")
                    val now = SystemClock.elapsedRealtime()
                    val before = last[key]
                    if (s.optBoolean("on", true) && inside && !busy &&
                        (before == null || now - before >= (s.optDouble("every", 60.0) * 60_000).toLong().coerceAtLeast(10_000L))) {
                        last[key] = now
                        play(c, s)
                        break
                    }
                }
            }.onFailure { Logger.error("SOUND", it) }
            main.postDelayed(this, 10_000)
        }
    }

    fun start(c: Context) {
        app = c.applicationContext
        main.removeCallbacks(tick)
        main.post(tick)
    }

    const val MUSIC = "[nhạc]"

    /** Điệu nhạc 4 giây tự tạo: 8 nốt, mỗi nốt nửa giây (PCM 16 bit, 8 kHz). */
    private fun melody(): ByteArray {
        val notes = doubleArrayOf(523.25, 659.25, 783.99, 1046.5, 880.0, 783.99, 659.25, 523.25)
        val size = 4000
        val out = java.nio.ByteBuffer.allocate(notes.size * size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (f in notes) for (i in 0 until size) {
            // vào và tắt êm để không bị lụp bụp giữa các nốt
            val fade = minOf(1.0, i / 80.0, (size - i) / 800.0)
            out.putShort((Math.sin(2 * Math.PI * f * i / 8000) * fade * 14000).toInt().toShort())
        }
        return out.array()
    }

    /** Câu cảnh báo soạn sẵn. */
    val scripts = listOf(
        "Nhạc 4 giây" to MUSIC,
        "Cảnh báo" to "Cảnh báo, khu vực này có camera giám sát. Mời bạn rời đi.",
        "Đang ghi hình" to "Chú ý, bạn đang bị ghi hình. Không được chạm vào đồ đạc.",
        "Khu riêng tư" to "Đây là khu vực riêng tư, không phận sự miễn vào.",
        "Hỏi khách" to "Xin chào, bạn cần gặp ai? Vui lòng đợi một chút.",
        "Giữ trật tự" to "Đã khuya rồi, vui lòng giữ trật tự.")

    private val loud = Executors.newSingleThreadExecutor()
    private val turn = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var busy = false
    val playing get() = busy

    /** Người dùng giữ nút nói thì ngắt tiếng đang phát theo lịch. */
    fun hush() { turn.incrementAndGet(); busy = false }

    /** Phát ra loa camera. */
    fun play(c: Context, s: JSONObject) {
        val app = c.applicationContext
        val mine = turn.incrementAndGet()
        busy = true
        loud.execute {
            runCatching {
                if (mine != turn.get()) return@runCatching
                val file = s.optString("file")
                val pcm = if (s.optString("say") == MUSIC) melody()
                    else if (file.startsWith("ghi_")) File(dir(app), File(file).name).readBytes()
                    else if (file.isNotEmpty()) decode(File(dir(app), File(file).name))
                    else speech(app, s.optString("say"))
                if (pcm.isEmpty() || mine != turn.get()) return@runCatching
                Talk.start(prefs(app).getString("rtsp", "").orEmpty(), true) {}
                var at = 0
                while (at < pcm.size && mine == turn.get()) {
                    val end = minOf(pcm.size, at + 1600) // 0,1 giây
                    Talk.send(pcm.copyOfRange(at, end))
                    at = end
                    Thread.sleep(100)
                }
                if (mine == turn.get()) Talk.stop()
            }.onFailure { Logger.error("SOUND", it) }
            if (mine == turn.get()) busy = false
        }
    }

    private fun speech(c: Context, say: String): ByteArray {
        val ready = java.util.concurrent.CountDownLatch(1)
        if (tts == null) {
            main.post { tts = TextToSpeech(c) { ready.countDown() } }
            ready.await(10, java.util.concurrent.TimeUnit.SECONDS)
        }
        val t = tts ?: return ByteArray(0)
        t.language = Locale("vi", "VN")
        val out = File(c.cacheDir, "say.wav").apply { delete() }
        val done = java.util.concurrent.CountDownLatch(1)
        t.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) = done.countDown()
            @Deprecated("") override fun onError(id: String?) = done.countDown()
        })
        t.synthesizeToFile(say, null, out, "f")
        done.await(30, java.util.concurrent.TimeUnit.SECONDS)
        return if (out.length() > 44) decode(out) else ByteArray(0)
    }

    /** Giải mã tệp âm thanh thành PCM 16 bit, 8 kHz, một kênh; tối đa 60 giây. */
    private fun decode(f: File): ByteArray {
        val ex = MediaExtractor()
        ex.setDataSource(f.path)
        val format = ex.getTrackFormat(0)
        ex.selectTrack(0)
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        val raw = java.io.ByteArrayOutputStream()
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var fed = false
            var idle = 0
            while (idle < 200 && raw.size() < rate * channels * 2 * 60) {
                if (!fed) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        fed = n < 0
                        codec.queueInputBuffer(i, 0, maxOf(n, 0), maxOf(ex.sampleTime, 0),
                            if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        ex.advance()
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (o >= 0) {
                    val b = ByteArray(info.size)
                    codec.getOutputBuffer(o)!!.apply { position(info.offset); get(b) }
                    raw.write(b)
                    codec.releaseOutputBuffer(o, false)
                    idle = 0
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else idle++
            }
        } finally { codec.release(); ex.release() }
        val src = java.nio.ByteBuffer.wrap(raw.toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frames = src.limit() / channels
        val n = (frames.toLong() * 8000 / rate).toInt()
        val out = java.nio.ByteBuffer.allocate(n * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        // lấy trung bình các mẫu trong mỗi khoảng cho đỡ rè khi hạ tần số
        for (i in 0 until n) {
            val a = (i.toLong() * rate / 8000).toInt()
            val z = minOf(frames, maxOf(a + 1, ((i + 1L) * rate / 8000).toInt()))
            var sum = 0
            for (k in a until z) sum += src.get(k * channels)
            out.putShort((sum / (z - a)).toShort())
        }
        return out.array()
    }

    private val speaker = Executors.newSingleThreadExecutor()
    private var track: AudioTrack? = null

    /** Tiếng nói gửi từ web: PCM 16 bit, 8 kHz, một kênh. */
    fun talk(data: String) {
        speaker.execute {
            runCatching {
                val pcm = Base64.decode(data, Base64.DEFAULT)
                val t = track ?: AudioTrack(AudioManager.STREAM_MUSIC, 8000, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, 16000, AudioTrack.MODE_STREAM).also { track = it; it.play() }
                t.write(pcm, 0, pcm.size)
            }.onFailure { Logger.error("SOUND", it) }
        }
    }
}
