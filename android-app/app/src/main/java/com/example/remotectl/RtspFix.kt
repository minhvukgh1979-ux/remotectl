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
        private var output: java.io.OutputStream? = null
        @Volatile var cseq = "0" // số thứ tự của yêu cầu vừa gửi
        fun connected(address: java.net.InetSocketAddress): Socket { connect(address, 8000); return this }
        @Synchronized override fun getInputStream(): InputStream =
            input ?: Filter(super.getInputStream(), this).also { input = it }
        @Synchronized override fun getOutputStream(): java.io.OutputStream =
            output ?: object : java.io.FilterOutputStream(super.getOutputStream()) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    Regex("CSeq: *(\\d+)").find(String(b, off, len, Charsets.ISO_8859_1))?.let { cseq = it.groupValues[1] }
                    out.write(b, off, len)
                }
            }.also { output = it }
    }

    private class Filter(source: InputStream, private val owner: Fixed) : FilterInputStream(source) {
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

        // Camera báo lỗi 5xx mà không kèm CSeq thì thư viện làm văng app, nên chèn thêm vào
        private val line = StringBuilder()
        private var pending = ByteArray(0)
        private var at = 0

        private fun needsCseq(b: Int): Boolean {
            val c = (b and 0xFF).toChar()
            if (c != '\n') { if (line.length < 16) line.append(c); return false }
            val bad = line.startsWith("RTSP/1.0 5")
            line.setLength(0)
            return bad
        }

        private fun inserted() = "CSeq: ${owner.cseq}\r\n".toByteArray()

        override fun read(): Int {
            if (at < pending.size) return pending[at++].toInt() and 0xFF
            val raw = super.read()
            if (raw < 0) return raw
            val b = check(raw)
            if (needsCseq(b)) { pending = inserted(); at = 0 }
            return b
        }

        override fun read(buffer: ByteArray, off: Int, len: Int): Int {
            if (at < pending.size) {
                val count = minOf(len, pending.size - at)
                System.arraycopy(pending, at, buffer, off, count)
                at += count
                return count
            }
            val n = super.read(buffer, off, len)
            for (i in off until off + n) {
                buffer[i] = check(buffer[i].toInt()).toByte()
                if (needsCseq(buffer[i].toInt())) {
                    val rest = ByteArray(off + n - i - 1) { check(buffer[i + 1 + it].toInt()).toByte() }
                    pending = inserted() + rest
                    at = 0
                    return i + 1 - off
                }
            }
            return n
        }
    }
}
