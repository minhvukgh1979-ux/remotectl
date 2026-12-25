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
    private var player: MediaPlayer? = null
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
                    if (s.optBoolean("on", true) && inside && player?.isPlaying != true && tts?.isSpeaking != true &&
                        (before == null || now - before >= s.optInt("every", 60).coerceAtLeast(1) * 60_000L)) {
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

    fun play(c: Context, s: JSONObject) {
        main.post {
            runCatching {
                val file = s.optString("file")
                if (file.isNotEmpty()) {
                    player?.release()
                    player = MediaPlayer().apply {
                        setDataSource(File(dir(c), File(file).name).path)
                        prepare()
                        start()
                    }
                } else {
                    val say = s.optString("say")
                    val t = tts
                    if (t != null) t.speak(say, TextToSpeech.QUEUE_FLUSH, null, "s")
                    else tts = TextToSpeech(c.applicationContext) { status ->
                        if (status == TextToSpeech.SUCCESS) {
                            tts?.language = Locale("vi", "VN")
                            tts?.speak(say, TextToSpeech.QUEUE_FLUSH, null, "s")
                        } else { tts = null; Logger.add("SOUND", "máy không đọc được chữ") }
                    }
                }
            }.onFailure { Logger.error("SOUND", it) }
        }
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
