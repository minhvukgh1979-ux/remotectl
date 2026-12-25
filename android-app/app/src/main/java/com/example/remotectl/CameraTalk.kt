package com.example.remotectl

import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64

/**
 * Nói ra loa camera Yoosee: mở kênh bằng lệnh riêng USER_CMD_SET, rồi gửi PCM 16 bit, 8 kHz.
 * Khác chuẩn RTSP: độ dài gói ghi theo thứ tự byte thấp trước.
 */
class CameraTalk(
    private val host: String, private val port: Int,
    private val user: String, private val pass: String, private val path: String,
    private val log: (String) -> Unit
) {
    private var socket: Socket? = null
    private var out: OutputStream? = null
    private var auth = ""
    private var challenge = ""
    private var cseq = 8
    private val rest = ByteArray(CHUNK)
    private var used = 0

    private val url get() = "rtsp://$host$path"

    fun open() {
        var status = connect()
        if (status.contains(" 401") && user.isNotEmpty() && challenge.isNotEmpty()) {
            socket?.close()
            auth = challenge
            status = connect()
        }
        if (!status.contains(" 200")) {
            socket?.close()
            error(status.ifEmpty { "camera không trả lời" })
        }
        socket?.soTimeout = 0
        val input = socket!!.getInputStream()
        // đọc bỏ dữ liệu camera gửi về để không bị nghẽn
        Thread { runCatching { val b = ByteArray(1024); while (input.read(b) >= 0) Unit } }
            .apply { isDaemon = true }.start()
    }

    private fun connect(): String {
        val s = Socket()
        socket = s
        s.connect(InetSocketAddress(host, port), 3000)
        s.soTimeout = 3000
        s.tcpNoDelay = true
        out = s.getOutputStream()
        command("OPEN")
        val reply = header(s.getInputStream())
        val status = reply.substringBefore("\r\n")
        log("mở loa: $status")
        challenge = reply.lines().filter { it.startsWith("WWW-Authenticate:", true) }
            .map { it.substringAfter(':').trim() }
            .sortedBy { if (it.startsWith("Digest", true)) 0 else 1 }.firstOrNull().orEmpty()
        return status
    }

    private fun header(input: InputStream): String {
        val text = StringBuilder()
        while (text.length < 2000 && !text.endsWith("\r\n\r\n")) {
            val c = input.read()
            if (c < 0) break
            text.append(c.toChar())
        }
        return text.toString()
    }

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun authorization(): String {
        if (auth.isEmpty()) return ""
        if (auth.startsWith("Basic", true))
            return "Authorization: Basic ${Base64.getEncoder().encodeToString("$user:$pass".toByteArray())}\r\n"
        fun part(name: String) = Regex("$name=\"([^\"]*)\"").find(auth)?.groupValues?.get(1).orEmpty()
        val realm = part("realm")
        val nonce = part("nonce")
        val answer = md5("${md5("$user:$realm:$pass")}:$nonce:${md5("USER_CMD_SET:$url")}")
        return "Authorization: Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$url\", response=\"$answer\"\r\n"
    }

    private fun command(action: String) {
        // dòng Content-length viết nguyên như vậy là đúng theo phần mềm của camera
        val text = "USER_CMD_SET $url RTSP/1.0\r\nCSeq: ${cseq++}\r\n${authorization()}" +
            "Content-length: strlen(Content-type)\r\nContent-type: AudioCtlCmd:$action\r\n\r\n"
        out!!.write(text.toByteArray())
        out!!.flush()
    }

    /** Nhận PCM dài bao nhiêu cũng được, cắt thành gói 320 byte. */
    fun write(pcm: ByteArray) {
        var at = 0
        while (at < pcm.size) {
            val n = minOf(CHUNK - used, pcm.size - at)
            System.arraycopy(pcm, at, rest, used, n)
            used += n
            at += n
            if (used == CHUNK) packet()
        }
    }

    private fun packet() {
        val length = CHUNK + 12
        val p = ByteArray(4 + length)
        p[0] = '$'.code.toByte()
        p[1] = 2
        p[2] = (length and 0xFF).toByte()
        p[3] = (length shr 8).toByte()
        // 12 byte đầu để trống, sau đó là tiếng; giảm còn 70% cho đỡ rè
        for (i in 0 until CHUNK / 2) {
            val v = ((rest[i * 2].toInt() and 0xFF) or (rest[i * 2 + 1].toInt() shl 8)) * 7 / 10
            p[16 + i * 2] = v.toByte()
            p[17 + i * 2] = (v shr 8).toByte()
        }
        out!!.write(p)
        used = 0
    }

    fun close() {
        runCatching {
            if (used > 0) { rest.fill(0, used); used = CHUNK; packet() }
            Thread.sleep(600) // để camera phát nốt câu
            command("CLOSE")
            Thread.sleep(50)
        }
        runCatching { socket?.close() }
    }

    companion object { const val CHUNK = 320 }
}
