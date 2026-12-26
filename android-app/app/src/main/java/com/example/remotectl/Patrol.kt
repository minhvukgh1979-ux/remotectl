package com.example.remotectl

import android.content.Context
import android.os.Handler
import android.os.Looper

/** Tự xoay camera theo mẫu của kịch bản đang áp dụng. Bạn xoay tay thì nghỉ 60 giây. */
object Patrol {
    private val main = Handler(Looper.getMainLooper())
    private var task: Runnable? = null

    private var trial: Runnable? = null
    private var trialNote: ((String) -> Unit)? = null

    private fun dir(arrow: Char) = when (arrow) {
        '←' -> "left"; '→' -> "right"; '↑' -> "up"; else -> "down"
    }

    /** Chạy thử một lượt, mỗi bước cách 1,2 giây. Được gọi cả khi đang tắt ghi. */
    fun test(url: String, steps: String, note: (String) -> Unit) {
        Spots.stop()
        main.post {
            cancel()
            if (url.isEmpty()) return@post note("Chưa nhập địa chỉ camera")
            if (steps.isEmpty()) return@post note("Mẫu chưa có bước nào")
            var i = 0
            val run = object : Runnable {
                override fun run() {
                    val self = this
                    if (i >= steps.length) {
                        trial = null
                        Ptz.manualAt = System.currentTimeMillis() // tự xoay nghỉ 60 giây sau khi thử
                        note("Chạy thử xong")
                        return
                    }
                    val arrow = steps[i++]
                    note("Chạy thử bước $i/${steps.length}: $arrow")
                    Ptz.move(url, dir(arrow), true) { error ->
                        main.post { if (trial === self) { trial = null; note(error) } }
                    }
                    main.postDelayed(self, 1200)
                }
            }
            trial = run
            trialNote = note
            run.run()
        }
    }

    fun stopTest() {
        main.post { if (trial != null) { cancel(); trialNote?.invoke("Đã dừng chạy thử") } }
    }

    private fun cancel() { trial?.let { main.removeCallbacks(it) }; trial = null }

    fun start(c: Context, url: String) {
        stop()
        var last = ""
        var step = 0
        var next = 0L
        task = object : Runnable {
            override fun run() {
                val now = System.currentTimeMillis()
                val move = Scenarios.move(c)
                val key = move?.toString().orEmpty()
                if (key != last) { last = key; step = 0; next = now }
                if (trial == null && move != null && now >= next && now - Ptz.manualAt > 60_000 &&
                    (Detector.followedAt == 0L || android.os.SystemClock.elapsedRealtime() - Detector.followedAt > 20_000)) {
                    val steps = move.getString("steps")
                    if (steps.isNotEmpty()) {
                        Ptz.move(url, dir(steps[step++ % steps.length]), true) {}
                        next = now + move.getInt("wait") * 1000L
                    }
                }
                main.postDelayed(this, 1000)
            }
        }.also { main.post(it) }
    }

    fun stop() { task?.let { main.removeCallbacks(it) }; task = null }
}
