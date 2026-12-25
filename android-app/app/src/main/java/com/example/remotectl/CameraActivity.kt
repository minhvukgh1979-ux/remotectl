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
        fun row(vararg items: Pair<String, () -> Unit>) {
            val line = LinearLayout(this)
            for ((label, action) in items) line.addView(Button(this).apply {
                text = label
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            root.addView(line)
        }
        fun move(dir: String) {
            Logger.add("PTZ", "bấm $dir")
            Ptz.move(url, dir) { s -> runOnUiThread { status.text = s } }
        }
        row("◀" to { move("left") }, "▲" to { move("up") }, "▼" to { move("down") }, "▶" to { move("right") })
        row("Kết nối lại" to { play() }, "Gửi log" to { share() })
        setContentView(root)
    }

    override fun onStart() { super.onStart(); play() }

    override fun onStop() { player?.release(); player = null; super.onStop() }

    private fun play() {
        player?.release()
        player = null
        if (url.isEmpty()) { status.text = "Chưa nhập địa chỉ camera (Cài đặt camera)"; return }
        status.text = "Đang kết nối..."
        try {
            val p = ExoPlayer.Builder(this).build()
            player = p
            p.volume = 0f
            p.setVideoSurfaceView(video)
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) = Logger.add("VIEW", "trạng thái $state")
                override fun onVideoSizeChanged(size: VideoSize) {
                    Logger.add("VIEW", "cỡ hình ${size.width}x${size.height}")
                    if (size.width == 0 || frame.width == 0) return
                    val k = minOf(frame.width.toFloat() / size.width, frame.height.toFloat() / size.height)
                    video.layoutParams = FrameLayout.LayoutParams(
                        (size.width * k).toInt(), (size.height * k).toInt(), Gravity.CENTER)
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
