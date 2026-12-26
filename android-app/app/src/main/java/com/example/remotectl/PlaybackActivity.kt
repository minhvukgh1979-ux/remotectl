package com.example.remotectl

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/** Xem lại bản ghi trên điện thoại: chọn ngày, chạm dòng thời gian, xem dung lượng. */
class PlaybackActivity : AppCompatActivity() {
    private lateinit var player: ExoPlayer
    private lateinit var line: Timeline
    private lateinit var now: TextView
    private var all = listOf<File>()
    private var day = listOf<File>()

    private fun gb(n: Long) = String.format(Locale.US, "%.2f GB", n / 1073741824.0)
    private fun date(d: String) = SimpleDateFormat("EEEE, dd/MM/yyyy", Locale("vi"))
        .format(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(d)!!)
    private fun time(f: File) = f.name.substring(11, 19).replace('-', ':')

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        title = "Xem lại camera"
        all = Recorder.files(this)
        player = ExoPlayer.Builder(this).build()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 16, 24, 16) }
        fun text(s: String) = TextView(this).apply { text = s; textSize = 15f; setPadding(0, 8, 0, 8); root.addView(this) }

        val dir = Recorder.target(this)
        text("Bản ghi: ${gb(all.sumOf { it.length() })}  ·  Còn trống: ${gb(dir.usableSpace)} / ${gb(dir.totalSpace)}")
        root.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = (1000 - dir.usableSpace * 1000 / maxOf(1L, dir.totalSpace)).toInt()
        })
        val days = all.map { it.name.take(10) }.distinct().reversed()
        val pick = Spinner(this)
        pick.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            days.map { d -> "${date(d)} (${gb(all.filter { it.name.startsWith(d) }.sumOf { it.length() })})" })
        root.addView(pick)
        val pv = PlayerView(this).also { it.player = player }
        Zoom.row(root, pv.videoSurfaceView!!, pv)
        root.addView(pv,
            LinearLayout.LayoutParams(-1, resources.displayMetrics.widthPixels * 9 / 16))
        now = text(if (all.isEmpty()) "Chưa có đoạn ghi nào" else "Chạm vào dòng thời gian hoặc danh sách để xem")
        line = Timeline(this)
        root.addView(line, LinearLayout.LayoutParams(-1, 90))
        text("0h                 6h                 12h                 18h                 24h")
        root.addView(android.widget.Button(this).apply {
            text = "☑ Chọn video để xóa"
            setOnClickListener {
                val shown = day
                ListManager.show(this@PlaybackActivity, "Video trong ngày",
                    shown.map { "${time(it)}   ·   ${it.length() / (1 shl 20)} MB" }, { i -> play(i) },
                    { keep ->
                        player.stop()
                        shown.forEachIndexed { i, f -> if (i !in keep) f.delete() }
                        recreate()
                    }, sortable = false)
            }
        })
        val list = ListView(this)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        pick.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, i: Int, id: Long) {
                day = all.filter { it.name.startsWith(days[i]) }
                list.adapter = ArrayAdapter(this@PlaybackActivity, android.R.layout.simple_list_item_1,
                    day.map { "${time(it)}   ·   ${it.length() / (1 shl 20)} MB" })
                player.setMediaItems(day.map { MediaItem.fromUri(android.net.Uri.fromFile(it)) })
                line.invalidate()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        list.setOnItemClickListener { _, _, i, _ -> play(i) }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) = show()
            // đoạn hỏng (mất điện giữa chừng) thì nhảy sang đoạn sau
            override fun onPlayerError(error: PlaybackException) {
                val next = player.currentMediaItemIndex + 1
                if (next < day.size) play(next)
            }
        })
    }

    private fun play(i: Int, at: Long = 0) { player.seekTo(i, at * 1000); player.prepare(); player.play(); show() }

    private fun show() {
        val f = day.getOrNull(player.currentMediaItemIndex) ?: return
        now.text = "${date(f.name.take(10))}, lúc ${time(f)}"
        line.invalidate()
    }

    override fun onStop() { player.pause(); super.onStop() }
    override fun onDestroy() { player.release(); super.onDestroy() }

    private inner class Timeline(c: Context) : View(c) {
        private val paint = Paint()
        private fun sec(f: File) = f.name.substring(11, 13).toInt() * 3600 +
            f.name.substring(14, 16).toInt() * 60 + f.name.substring(17, 19).toInt()

        override fun onDraw(canvas: Canvas) {
            drawBars(canvas)
            drawMarks(canvas)
        }

        private fun drawBars(canvas: Canvas) {
            canvas.drawColor(Color.rgb(40, 48, 60))
            day.forEachIndexed { i, f ->
                val x = sec(f) * width / 86400f
                val len = Recorder.length(f)
                paint.color = if (i == player.currentMediaItemIndex) Color.WHITE else Color.rgb(240, 180, 41)
                canvas.drawRect(x, 0f, x + maxOf(2f, len * width / 86400f - 1), height.toFloat(), paint)
            }
        }

        private fun drawMarks(canvas: Canvas) {
            val date = day.firstOrNull()?.name?.take(10) ?: return
            val format = SimpleDateFormat("yyyy-MM-dd HHmmss", Locale.US)
            val red = android.graphics.Paint().apply { color = android.graphics.Color.RED }
            for ((time, _) in Detector.events(context)) {
                val at = format.format(java.util.Date(time))
                if (!at.startsWith(date)) continue
                val t = at.substring(11)
                val x = (t.take(2).toInt() * 3600 + t.substring(2, 4).toInt() * 60 + t.takeLast(2).toInt()) * width / 86400f
                canvas.drawRect(x, 0f, x + 3f, height / 2f, red)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.action == MotionEvent.ACTION_UP) {
                var at = e.x / width * 86400
                // chạm gần vạch đỏ thì lùi 8 giây trước lúc phát hiện
                val f = SimpleDateFormat("yyyy-MM-dd HHmmss", Locale.US)
                val date = day.firstOrNull()?.name?.take(10).orEmpty()
                Detector.events(context).map { f.format(java.util.Date(it.first)) }.filter { it.startsWith(date) }
                    .map { it.substring(11).let { t -> t.take(2).toInt() * 3600 + t.substring(2, 4).toInt() * 60 + t.takeLast(2).toInt() } }
                    .minByOrNull { kotlin.math.abs(it - at) }
                    ?.let { if (kotlin.math.abs(it - at) < 900) at = it - 8f }
                val i = day.indexOfLast { sec(it) <= at }
                if (i >= 0) play(i, (at - sec(day[i])).toLong().coerceIn(0L, maxOf(0L, Recorder.length(day[i]) - 1L)))
            }
            return true
        }
    }
}
