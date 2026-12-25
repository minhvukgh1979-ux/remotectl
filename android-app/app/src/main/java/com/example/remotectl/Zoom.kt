package com.example.remotectl

import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout

/** Nút phóng to, thu nhỏ; khi đang phóng to thì kéo để xem chỗ khác. */
object Zoom {
    fun row(root: LinearLayout, video: View, touch: View) {
        var k = 1f
        var x = 0f
        var y = 0f
        fun apply() {
            val mx = video.width * (k - 1) / 2
            val my = video.height * (k - 1) / 2
            video.scaleX = k
            video.scaleY = k
            video.translationX = video.translationX.coerceIn(-mx, mx)
            video.translationY = video.translationY.coerceIn(-my, my)
        }
        touch.setOnTouchListener { _, e ->
            if (k > 1f) {
                if (e.action == MotionEvent.ACTION_MOVE) {
                    video.translationX += e.rawX - x
                    video.translationY += e.rawY - y
                    apply()
                }
                x = e.rawX
                y = e.rawY
            }
            k > 1f
        }
        val line = LinearLayout(root.context)
        fun button(label: String, next: () -> Float) = line.addView(Button(root.context).apply {
            text = label
            setOnClickListener { k = next().coerceIn(1f, 5f); apply() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        button("➖ Thu nhỏ") { k - 0.5f }
        button("➕ Phóng to") { k + 0.5f }
        button("⤢ Toàn cảnh") { 1f }
        root.addView(line)
    }
}
