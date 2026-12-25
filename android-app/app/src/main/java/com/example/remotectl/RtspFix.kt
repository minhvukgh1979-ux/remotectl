package com.example.remotectl

import java.io.FilterInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * Camera Yoosee trả dòng RTP-Info mà ExoPlayer không khớp được nên app bị văng.
 * Đổi tên dòng đó thành RTP-Infx để thư viện bỏ qua.
 */
object RtspFix : SocketFactory() {
    override fun createSocket(host: String, port: Int): Socket = Fixed().connected(java.net.InetSocketAddress(host, port))
    override fun createSocket(host: InetAddress, port: Int): Socket = Fixed().connected(java.net.InetSocketAddress(host, port))
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int) = createSocket(host, port)
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int) = createSocket(host, port)

    private class Fixed : Socket() {
        private var input: InputStream? = null
        fun connected(address: java.net.InetSocketAddress): Socket { connect(address, 8000); return this }
        @Synchronized override fun getInputStream(): InputStream =
            input ?: Filter(super.getInputStream()).also { input = it }
    }

    private class Filter(source: InputStream) : FilterInputStream(source) {
        private val word = "rtp-info"
        private var matched = 0
        private val text = StringBuilder()
        private var left = 4000 // ghi phần trả lời đầu tiên của camera (không có mật khẩu)

        private fun record(c: Char) {
            if (left <= 0) return
            left--
            if (c == '\n') { Logger.add("RTSP", text.toString().trim()); text.setLength(0) }
            else if (c >= ' ' && c < 127.toChar()) text.append(c)
        }

        // so từng byte nên vẫn đúng khi chữ bị cắt giữa hai lần đọc
        private fun check(b: Int): Int {
            record((b and 0xFF).toChar())
            val c = (b and 0xFF).toChar().lowercaseChar()
            matched = if (c == word[matched]) matched + 1 else if (c == word[0]) 1 else 0
            if (matched < word.length) return b
            matched = 0
            return 'x'.code
        }

        override fun read(): Int {
            val b = super.read()
            return if (b < 0) b else check(b)
        }

        override fun read(buffer: ByteArray, off: Int, len: Int): Int {
            val n = super.read(buffer, off, len)
            for (i in off until off + n) buffer[i] = check(buffer[i].toInt()).toByte()
            return n
        }
    }
}
