package com.example.remotectl

import java.io.*
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.*
import java.security.interfaces.RSAPublicKey
import java.security.spec.*
import java.util.concurrent.Executors

/** Tivi đã bật gỡ lỗi qua mạng: app tự nối vào cổng ADB của chính máy để gửi phím, chạm. */
object LocalAdb {
    private const val CNXN = 0x4e584e43
    private const val AUTH = 0x48545541
    private const val OPEN = 0x4e45504f
    private const val OKAY = 0x59414b4f
    private const val CLSE = 0x45534c43
    private const val WRTE = 0x45545257

    private val worker = Executors.newSingleThreadExecutor()
    private var socket: Socket? = null
    private var id = 0
    private var retryAt = 0L
    var port = 5555

    private class Msg(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    /** args chỉ gồm lệnh cố định và số, không nhận chữ tự do từ web. */
    fun input(dir: File, args: String, note: (String) -> Unit, fallback: () -> Unit) = worker.execute {
        try {
            if (socket == null && System.currentTimeMillis() < retryAt) return@execute fallback()
            try { shell(dir, "input $args") } catch (e: IOException) { close(); shell(dir, "input $args") }
        } catch (e: Exception) {
            close()
            retryAt = System.currentTimeMillis() + 30_000
            note("ADB trong máy lỗi: $e")
            fallback()
        }
    }

    private fun close() { runCatching { socket?.close() }; socket = null }

    private fun shell(dir: File, command: String) {
        val s = socket ?: connect(dir)
        val me = ++id
        send(s, OPEN, me, 0, "shell:$command\u0000".toByteArray())
        while (true) {
            val m = read(s)
            if (m.arg1 != me) continue
            if (m.cmd == WRTE) send(s, OKAY, me, m.arg0, ByteArray(0))
            if (m.cmd == CLSE) return
        }
    }

    private fun connect(dir: File): Socket {
        val keys = keys(dir)
        val s = Socket()
        try {
            s.connect(InetSocketAddress("127.0.0.1", port), 3000)
            s.soTimeout = 10_000
            send(s, CNXN, 0x01000000, 4096, "host::remotectl\u0000".toByteArray())
            var m = read(s)
            var signed = false
            while (m.cmd == AUTH) {
                if (!signed) {
                    val sig = Signature.getInstance("NONEwithRSA")
                    sig.initSign(keys.private)
                    sig.update(byteArrayOf(0x30, 0x21, 0x30, 9, 6, 5, 0x2b, 0x0e, 3, 2, 0x1a, 5, 0, 4, 0x14))
                    sig.update(m.data)
                    send(s, AUTH, 2, 0, sig.sign())
                    signed = true
                } else {
                    // khóa mới: tivi hiện hộp "Cho phép gỡ lỗi", chờ người bấm
                    s.soTimeout = 60_000
                    send(s, AUTH, 3, 0, (publicKey(keys.public as RSAPublicKey) + " remotectl@tv\u0000").toByteArray())
                }
                m = read(s)
            }
            if (m.cmd != CNXN) throw IOException("tivi từ chối kết nối ADB")
            s.soTimeout = 10_000
        } catch (e: Exception) { s.close(); throw e }
        socket = s
        return s
    }

    private fun keys(dir: File): KeyPair {
        val a = File(dir, "adbkey")
        val b = File(dir, "adbkey.pub")
        val f = KeyFactory.getInstance("RSA")
        if (a.exists() && b.exists()) return KeyPair(
            f.generatePublic(X509EncodedKeySpec(b.readBytes())), f.generatePrivate(PKCS8EncodedKeySpec(a.readBytes())))
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        a.writeBytes(pair.private.encoded)
        b.writeBytes(pair.public.encoded)
        return pair
    }

    /** Định dạng khóa công khai riêng của Android. */
    private fun publicKey(key: RSAPublicKey): String {
        val n = key.modulus
        val r32 = BigInteger.ONE.shiftLeft(32)
        val out = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(64)
        out.putInt(r32.subtract(n.mod(r32).modInverse(r32)).toInt())
        fun words(v: BigInteger) { for (i in 0 until 64) out.putInt(v.shiftRight(32 * i).toInt()) }
        words(n)
        words(BigInteger.ONE.shiftLeft(4096).mod(n))
        out.putInt(key.publicExponent.toInt())
        return java.util.Base64.getEncoder().encodeToString(out.array())
    }

    private fun send(s: Socket, cmd: Int, arg0: Int, arg1: Int, data: ByteArray) {
        val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.size)
        b.putInt(data.sumOf { it.toInt() and 0xff }).putInt(cmd.inv()).put(data)
        s.getOutputStream().write(b.array())
    }

    private fun read(s: Socket): Msg {
        val i = DataInputStream(s.getInputStream())
        val h = ByteArray(24).also { i.readFully(it) }
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int; val a0 = b.int; val a1 = b.int; val len = b.int
        if (len < 0 || len > 1 shl 20) throw IOException("gói ADB sai")
        return Msg(cmd, a0, a1, ByteArray(len).also { i.readFully(it) })
    }
}
