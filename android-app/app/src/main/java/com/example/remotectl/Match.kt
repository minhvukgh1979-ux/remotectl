package com.example.remotectl

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Base64

/** So hình hiện tại với ảnh mẫu của vị trí đã lưu, chạy ngay trên máy. */
object Match {
    private const val W = 64
    private const val H = 36
    class Result(val dx: Int, val dy: Int, val error: Double)

    @Volatile private var jpeg: ByteArray? = null
    @Volatile private var at = 0L

    fun frame(picture: ByteArray) { jpeg = picture; at = System.currentTimeMillis() }

    /** Ảnh xám thu nhỏ của khung hình chụp sau thời điểm `after`, chưa có thì null. */
    fun thumb(after: Long): ByteArray? {
        if (at < after) return null
        val data = jpeg ?: return null
        val full = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return null
        val small = Bitmap.createScaledBitmap(full, W, H, true)
        return ByteArray(W * H) { i ->
            val c = small.getPixel(i % W, i / W)
            ((Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 10).toByte()
        }
    }

    fun encode(t: ByteArray): String = Base64.encodeToString(t, Base64.NO_WRAP)
    fun decode(s: String): ByteArray = Base64.decode(s, Base64.NO_WRAP)

    /** Tìm độ lệch khớp nhất. dx > 0: camera đang lệch sang phải so với mẫu; dy > 0: lệch xuống. */
    fun compare(now: ByteArray, ref: ByteArray): Result {
        // trừ độ sáng trung bình để đổi ánh sáng ít ảnh hưởng
        fun normal(t: ByteArray): IntArray {
            val mean = t.sumOf { it.toInt() and 255 } / t.size
            return IntArray(t.size) { (t[it].toInt() and 255) - mean }
        }
        val a = normal(now)
        val b = normal(ref)
        var best = Result(0, 0, Double.MAX_VALUE)
        for (dy in -12..12) for (dx in -28..28) {
            var sum = 0
            var n = 0
            for (y in maxOf(0, -dy) until minOf(H, H - dy)) for (x in maxOf(0, -dx) until minOf(W, W - dx)) {
                sum += Math.abs(a[y * W + x] - b[(y + dy) * W + x + dx]); n++
            }
            val error = sum.toDouble() / n
            if (error < best.error) best = Result(dx, dy, error)
        }
        return best
    }
}
