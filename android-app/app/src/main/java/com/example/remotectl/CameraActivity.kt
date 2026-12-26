package com.example.remotectl

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.SurfaceView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource

/** Xem và xoay camera ngay trên máy tính bảng. */
class CameraActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null
    private var filled = false

    /** Vừa khung, hoặc lấp kín màn hình khi đang tràn màn. */
    private fun fit() {
        val size = player?.videoSize ?: return
        if (size.width == 0 || frame.width == 0) return
        val a = frame.width.toFloat() / size.width
        val b = frame.height.toFloat() / size.height
        val k = if (filled) maxOf(a, b) else minOf(a, b)
        video.layoutParams = FrameLayout.LayoutParams((size.width * k).toInt(), (size.height * k).toInt(), Gravity.CENTER)
    }
    private var listening = false
    private var loudness = 1f
    private fun sound() { player?.volume = if (listening) loudness else 0f }
    private lateinit var video: SurfaceView
    private lateinit var frame: FrameLayout
    private lateinit var status: TextView
    private val url get() = getSharedPreferences("remotectl", MODE_PRIVATE).getString("rtsp", "").orEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Logger.init(this)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { textSize = 16f; setPadding(16, 8, 16, 8) }
        video = SurfaceView(this)
        frame = FrameLayout(this)
        frame.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        root.addView(status)
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        // hình ở trên, các khối điều khiển cuộn ở dưới
        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(android.widget.ScrollView(this).apply { addView(controls) }, LinearLayout.LayoutParams(-1, 0, 1f))
        Fold.flows(Fold.section(controls, "🎬 Kịch bản", "flow", true))
        var box = Fold.section(controls, "Xoay camera", "ptz", true)
        fun row(vararg items: Pair<String, () -> Unit>) {
            val line = LinearLayout(this)
            for ((label, action) in items) line.addView(Button(this).apply {
                text = label
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(line)
        }
        fun move(dir: String) {
            Logger.add("PTZ", "bấm $dir")
            Ptz.move(url, dir) { s -> runOnUiThread { status.text = s } }
        }
        row("◀" to { move("left") }, "▲" to { move("up") }, "▼" to { move("down") }, "▶" to { move("right") })
        fun full(on: Boolean) {
            filled = on
            for (i in 0 until root.childCount) root.getChildAt(i).let {
                if (it !== frame) it.visibility = if (on) android.view.View.GONE else android.view.View.VISIBLE
            }
            frame.post { fit() }
        }
        video.setOnClickListener { if (filled) full(false) }
        row("⛶ Tràn màn (chạm hình để thoát)" to { full(true) })
        box = Fold.section(controls, "Công cụ", "tools")
        row("Kết nối lại" to { play() }, "Gửi log" to { share() })
        row("🧠 Phát hiện" to { detectDialog() })
        Fold.section(controls, "Vị trí", "spots").addView(SpotsPanel(this) { url })
        box = Fold.section(controls, "Âm thanh và phóng to", "audio")
        val hear = Button(this).apply { text = "🔇 Đang tắt tiếng camera" }
        hear.setOnClickListener {
            listening = !listening
            hear.text = if (listening) "🔊 Đang nghe camera" else "🔇 Đang tắt tiếng camera"
            sound()
        }
        val bar = android.widget.SeekBar(this).apply { max = 100; progress = 100 }
        bar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: android.widget.SeekBar?, value: Int, user: Boolean) {
                loudness = value / 100f
                sound()
            }
            override fun onStartTrackingTouch(s: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(s: android.widget.SeekBar?) {}
        })
        box.addView(LinearLayout(this).apply {
            addView(hear)
            addView(bar, LinearLayout.LayoutParams(0, -2, 1f))
        })
        val talk = Button(this).apply { text = "🎙 Giữ để nói ra loa camera" }
        talk.setOnTouchListener { v, e ->
            when (e.action) {
                android.view.MotionEvent.ACTION_DOWN -> { v.parent.requestDisallowInterceptTouchEvent(true); startTalk() }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> stopTalk()
            }
            true
        }
        box.addView(talk, LinearLayout.LayoutParams(-1, -2))
        Zoom.row(box, video, frame)
        setContentView(root)
    }

    override fun onStart() { super.onStart(); Detector.phone(true); play() }

    override fun onStop() { stopTalk(); Patrol.stopTest(); player?.release(); player = null; Detector.phone(false); super.onStop() }

    @Volatile private var talking: java.util.concurrent.atomic.AtomicBoolean? = null

    private fun startTalk() {
        val mic = android.Manifest.permission.RECORD_AUDIO
        if (checkSelfPermission(mic) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            return requestPermissions(arrayOf(mic), 1)
        stopTalk()
        val held = java.util.concurrent.atomic.AtomicBoolean(true)
        talking = held
        player?.volume = 0f // tắt tiếng xem để khỏi vọng
        status.text = "Đang mở loa camera..."
        Talk.start(url) { s -> runOnUiThread { status.text = s } }
        Thread {
            runCatching {
                val r = android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    8000, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, 6400)
                try {
                    r.startRecording()
                    val data = ByteArray(640)
                    while (held.get()) {
                        val n = r.read(data, 0, data.size)
                        if (n <= 0) break
                        Talk.send(data.copyOf(n))
                    }
                } finally { r.release() }
            }.onFailure { Logger.error("TALK", it) }
            // bấm lại ngay thì lượt mới đang dùng kênh, không đóng
            if (talking === held || talking == null) Talk.stop()
        }.start()
    }

    private fun stopTalk() {
        sound()
        val held = talking ?: return
        talking = null
        held.set(false)
        status.text = "Đã nhả nút"
    }

    private fun record() {
        val mic = android.Manifest.permission.RECORD_AUDIO
        if (checkSelfPermission(mic) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            return requestPermissions(arrayOf(mic), 1)
        val on = java.util.concurrent.atomic.AtomicBoolean(true)
        val file = "ghi_" + System.currentTimeMillis()
        val worker = Thread {
            runCatching {
                val r = android.media.AudioRecord(1, 8000, 16, 2, 6400)
                try {
                    java.io.File(Sounds.dir(this), file).outputStream().use { out ->
                        r.startRecording()
                        val data = ByteArray(640)
                        var total = 0
                        while (on.get() && total < 16000 * 30) {
                            val n = r.read(data, 0, data.size)
                            if (n <= 0) break
                            out.write(data, 0, n); total += n
                        }
                    }
                } finally { r.release() }
            }.onFailure { Logger.error("SOUND", it) }
        }.apply { start() }
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Đang ghi âm, tối đa 30 giây")
            .setPositiveButton("Xong") { _, _ ->
                on.set(false); worker.join(1000)
                edit(-1, org.json.JSONObject().put("name", "Ghi âm").put("file", file).put("on", false))
            }
            .setOnCancelListener { on.set(false) }.show()
    }

    private fun addScript() {
        val names = Sounds.scripts.map { it.first }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Kịch bản nói").setItems(names) { _, i ->
            val (name, say) = Sounds.scripts[i]
            edit(-1, org.json.JSONObject().put("name", name).put("say", say).put("on", false))
        }.show()
    }

    private fun soundList() {
        val a = Sounds.load(this)
        val names = (0 until a.length()).map { a.getJSONObject(it).optString("name") +
            if (a.getJSONObject(it).optBoolean("on", true)) "" else " (tắt)" }
        ListManager.show(this, "Lịch phát tiếng", names, { i -> edit(i, a.getJSONObject(i)) }, { order ->
            val next = org.json.JSONArray()
            order.forEach { next.put(a.getJSONObject(it)) }
            Sounds.save(this, next)
            RecordService.sync(this)
            soundList()
        }, listOf(
            "+ Thêm lời đọc" to { edit(-1, org.json.JSONObject().put("name", "Lời nhắc").put("say", "Xin chào")) },
            "+ Thêm nhạc" to { startActivityForResult(android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).setType("audio/*"), 2) },
            "+ Kịch bản cảnh báo" to { addScript() },
            "● Ghi âm lời nói" to { record() }))
    }

    private fun edit(i: Int, s: org.json.JSONObject) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 0, 40, 0) }
        fun field(label: String, value: String) = android.widget.EditText(this).also {
            box.addView(TextView(this).apply { text = label })
            it.setText(value)
            box.addView(it)
        }
        val name = field("Tên", s.optString("name"))
        val say = if (s.optString("file").isEmpty()) field("Chữ cần đọc", s.optString("say")) else null
        box.addView(android.widget.TextView(this).apply { text = "Lặp mỗi" })
        val every = Duration(this, Math.round(s.optDouble("every", 60.0) * 60).toInt(), 10, 86400)
        box.addView(every)
        val from = field("Từ giờ (0-23)", s.optInt("from", 6).toString())
        val to = field("Đến giờ (1-24)", s.optInt("to", 22).toString())
        val on = android.widget.CheckBox(this).apply { text = "Bật"; isChecked = s.optBoolean("on", true) }
        box.addView(on)
        fun read() = s.put("name", name.text.toString()).put("every", every.value() / 60.0)
            .put("from", from.text.toString().toIntOrNull() ?: 6).put("to", to.text.toString().toIntOrNull() ?: 22)
            .put("on", on.isChecked).also { o -> say?.let { o.put("say", it.text.toString()) } }
        fun store(delete: Boolean) {
            val a = Sounds.load(this)
            if (delete) { if (i >= 0) a.remove(i) } else if (i >= 0) a.put(i, read()) else a.put(read())
            Sounds.save(this, a)
            RecordService.sync(this)
        }
        androidx.appcompat.app.AlertDialog.Builder(this).setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("Lưu") { _, _ -> store(false) }
            .setNegativeButton("Xóa") { _, _ -> store(true) }
            .setNeutralButton("Lưu và nghe thử") { _, _ -> store(false); Sounds.play(this, read()) }.show()
    }

    override fun onActivityResult(code: Int, result: Int, data: android.content.Intent?) {
        super.onActivityResult(code, result, data)
        val uri = data?.data ?: return
        if (code != 2 || result != RESULT_OK) return
        runCatching {
            val file = "nhac_" + System.currentTimeMillis()
            contentResolver.openInputStream(uri)!!.use { input ->
                java.io.File(Sounds.dir(this), file).outputStream().use { input.copyTo(it) }
            }
            edit(-1, org.json.JSONObject().put("name", "Nhạc").put("file", file))
        }.onFailure { Logger.error("SOUND", it) }
    }

    private fun detectDialog() {
        val s = Detector.config(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 0, 40, 0) }
        val read = mutableListOf<() -> Unit>()
        fun note(t: String) = box.addView(TextView(this).apply { text = t })
        fun check(key: String, label: String) {
            val v = android.widget.CheckBox(this).apply { text = label; isChecked = s.getBoolean(key) }
            box.addView(v)
            read.add { s.put(key, v.isChecked) }
        }
        fun pick(key: String, label: String, values: List<Int>, names: List<String>) {
            note(label)
            val v = android.widget.Spinner(this)
            v.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
            v.setSelection(values.indexOf(s.getInt(key)).coerceAtLeast(0))
            box.addView(v)
            read.add { s.put(key, values[v.selectedItemPosition]) }
        }
        note(Detector.status + "\nKênh ntfy: " + (Notify.topic(this) ?: "bật thông báo rồi lưu để tạo"))
        check("on", "Bật phát hiện")
        pick("ms", "Tốc độ", listOf(2000, 1000, 333), listOf("1 hình / 2 giây", "1 hình / giây", "3 hình / giây"))
        check("motion", "Dễ nhất: có gì chuyển động là báo"); check("person", "Người"); check("pet", "Chó mèo"); check("car", "Ô tô"); check("moto", "Xe máy")
        pick("level", "Độ nhạy", listOf(0, 1, 2), listOf("Thấp", "Vừa", "Cao"))
        pick("from", "Từ giờ", (0..23).toList(), (0..23).map { "$it giờ" })
        pick("to", "Đến giờ", (1..24).toList(), (1..24).map { "$it giờ" })
        check("follow", "Xoay camera bám theo"); check("flip", "Đảo chiều bám (nếu xoay ngược)")
        check("mark", "Đánh dấu dòng thời gian"); check("notify", "Gửi thông báo"); check("say", "Phát lời nhắc")
        val words = android.widget.EditText(this).apply { setText(s.getString("text")) }
        box.addView(words)
        note("Nghỉ giữa hai lần báo")
        val cool = Duration(this, s.getInt("cool"), 5, 86400)
        box.addView(cool)
        read.add { s.put("cool", cool.value()) }
        check("hot", "Tạm nghỉ khi máy nóng")
        pick("temp", "Nhiệt độ pin giới hạn", listOf(38, 40, 42, 45), listOf("38°C", "40°C", "42°C", "45°C"))
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Phát hiện đối tượng")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("Lưu") { _, _ -> read.forEach { it() }; Detector.save(this, s.put("text", words.text.toString())) }
            .setNegativeButton("Đóng", null).show()
    }

    private fun tryPattern() {
        val moves = Scenarios.load(this).getJSONArray("moves")
        val names = Array(moves.length()) { moves.getJSONObject(it).getString("name") }
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Chạy thử mẫu xoay").setItems(names) { _, i ->
            Patrol.test(url, moves.getJSONObject(i).getString("steps")) { s -> status.text = s }
        }.setNegativeButton("Đóng", null).show()
    }

    private fun play() {
        player?.release()
        player = null
        if (url.isEmpty()) { status.text = "Chưa nhập địa chỉ camera (Cài đặt camera)"; return }
        status.text = "Đang kết nối..."
        try {
            val p = ExoPlayer.Builder(this).build()
            player = p
            sound()
            p.setVideoSurfaceView(video)
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) = Logger.add("VIEW", "trạng thái $state")
                override fun onVideoSizeChanged(size: VideoSize) {
                    Logger.add("VIEW", "cỡ hình ${size.width}x${size.height}")
                    fit()
                }
                override fun onRenderedFirstFrame() {
                    Logger.add("VIEW", "đã lên hình")
                    status.text = "Đã lên hình"
                }
                override fun onPlayerError(error: PlaybackException) {
                    Logger.error("VIEW", error)
                    status.text = "Lỗi: ${error.errorCodeName}"
                }
            })
            p.setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true)
                .setSocketFactory(RtspFix).createMediaSource(MediaItem.fromUri(url)))
            p.prepare()
            p.play()
        } catch (e: Exception) {
            Logger.error("VIEW", e)
            status.text = "Không mở được, kiểm tra địa chỉ"
        }
    }

    private fun share() {
        Thread {
            val text = Logger.dump().takeLast(100_000)
            runOnUiThread {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                    .setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Gửi log"))
            }
        }.start()
    }
}
