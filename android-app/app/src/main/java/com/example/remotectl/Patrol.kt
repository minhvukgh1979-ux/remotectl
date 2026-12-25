package com.example.remotectl

import android.content.Context
import android.os.Handler
import android.os.Looper

/** Tự xoay camera theo mẫu của kịch bản đang áp dụng. Bạn xoay tay thì nghỉ 60 giây. */
object Patrol {
    private val main = Handler(Looper.getMainLooper())
    private var task: Runnable? = null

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
                if (move != null && now >= next && now - Ptz.manualAt > 60_000) {
                    val steps = move.getString("steps")
                    if (steps.isNotEmpty()) {
                        val dir = when (steps[step++ % steps.length]) {
                            '←' -> "left"; '→' -> "right"; '↑' -> "up"; else -> "down"
                        }
                        Ptz.move(url, dir, true) {}
                        next = now + move.getInt("wait") * 1000L
                    }
                }
                main.postDelayed(this, 1000)
            }
        }.also { main.post(it) }
    }

    fun stop() { task?.let { main.removeCallbacks(it) }; task = null }
}
