package com.example.remotectl

import java.io.*
import java.net.*
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread

/** Máy chủ FTP tối giản cho mạng nội bộ. */
class FtpServer(
    root: File, private val address: InetAddress, port: Int,
    private val user: String, private val password: String, private val writable: Boolean,
    private val changed: (File) -> Unit = {}
) {
    private val root = root.canonicalFile
    private val server = ServerSocket(port, 8, address)
    private val clients = Collections.synchronizedSet(HashSet<Socket>())
    @Volatile var lastUsed = System.currentTimeMillis()
    @Volatile var running = true
    @Volatile private var failures = 0
    val port get() = server.localPort

    init {
        thread(isDaemon = true) {
            while (running) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                val a = s.inetAddress
                if (clients.size >= 8 || !(a.isSiteLocalAddress || a.isLoopbackAddress)) { s.close(); continue }
                clients.add(s)
                thread(isDaemon = true) { runCatching { serve(s) }; runCatching { s.close() }; clients.remove(s) }
            }
        }
    }

    fun stop() {
        running = false
        runCatching { server.close() }
        synchronized(clients) { clients.forEach { runCatching { it.close() } } }
    }

    private fun serve(s: Socket) {
        s.soTimeout = 300_000
        val input = s.getInputStream().bufferedReader(Charsets.UTF_8)
        fun say(t: String) { s.getOutputStream().write("$t\r\n".toByteArray()) }
        var cwd = root
        var name = ""
        var ok = false
        var data: ServerSocket? = null
        var from: File? = null

        fun find(p: String): File? {
            val f = (if (p.startsWith("/")) File(root, p) else File(cwd, p)).canonicalFile
            return f.takeIf { it == root || it.path.startsWith(root.path + File.separator) }
        }
        fun shown(f: File) = f.path.removePrefix(root.path).replace('\\', '/').ifEmpty { "/" }
        fun transfer(work: (Socket) -> Unit) {
            val d = data ?: return say("425 Use PASV first")
            data = null
            try {
                say("150 OK")
                d.accept().use { c ->
                    if (c.inetAddress != s.inetAddress) throw IOException("sai máy")
                    c.soTimeout = 60_000
                    work(c)
                }
                say("226 Done")
            } catch (e: IOException) { say("426 Failed") } finally { d.close() }
        }
        fun pipe(i: InputStream, o: OutputStream) {
            val b = ByteArray(65536)
            while (running) {
                val n = i.read(b)
                if (n < 0) return
                o.write(b, 0, n)
                lastUsed = System.currentTimeMillis()
            }
            throw IOException("đã tắt")
        }
        fun line(f: File): String {
            val recent = System.currentTimeMillis() - f.lastModified() < 180L * 86_400_000
            val date = SimpleDateFormat(if (recent) "MMM dd HH:mm" else "MMM dd  yyyy", Locale.US).format(Date(f.lastModified()))
            val mode = (if (f.isDirectory) "d" else "-") + if (writable) "rw-rw-rw-" else "r--r--r--"
            return "$mode 1 ftp ftp ${f.length()} $date ${f.name}\r\n"
        }

        say("220 RemoteCtl FTP")
        try {
            while (running) {
                val text = input.readLine() ?: break
                if (text.length > 2048) break
                lastUsed = System.currentTimeMillis()
                val cmd = text.substringBefore(' ').uppercase(Locale.US)
                val arg = if (' ' in text) text.substringAfter(' ') else ""
                if (cmd == "USER") { name = arg; ok = false; say("331 Password"); continue }
                if (cmd == "PASS") {
                    ok = name == user && arg == password
                    if (ok) { failures = 0; say("230 OK") } else {
                        Thread.sleep(2000)
                        say("530 Wrong password")
                        if (++failures >= 10) stop()
                    }
                    continue
                }
                if (cmd == "QUIT") { say("221 Bye"); break }
                if (!ok) { say("530 Login first"); continue }
                if (!writable && cmd in setOf("STOR", "DELE", "MKD", "XMKD", "RMD", "XRMD", "RNFR", "RNTO")) {
                    say("550 Read only"); continue
                }
                val target = find(arg)
                when (cmd) {
                    "SYST" -> say("215 UNIX Type: L8")
                    "FEAT" -> say("211-Features\r\n UTF8\r\n SIZE\r\n MDTM\r\n EPSV\r\n211 End")
                    "OPTS", "TYPE", "NOOP" -> say("200 OK")
                    "PWD", "XPWD" -> say("257 \"${shown(cwd)}\"")
                    "CWD", "CDUP" -> {
                        val d = if (cmd == "CDUP") find("..") ?: root else target
                        if (d != null && d.isDirectory) { cwd = d; say("250 OK") } else say("550 No folder")
                    }
                    "PASV", "EPSV" -> {
                        data?.close()
                        val d = ServerSocket(0, 1, address).apply { soTimeout = 20_000 }
                        data = d
                        val p = d.localPort
                        if (cmd == "EPSV") say("229 Extended passive (|||$p|)")
                        else say("227 Passive (${s.localAddress.hostAddress!!.replace('.', ',')},${p / 256},${p % 256})")
                    }
                    "LIST", "NLST" -> {
                        val d = find(if (arg.startsWith("-")) arg.substringAfter(' ', "") else arg)
                        if (d == null || !d.exists()) say("550 Not found") else transfer { c ->
                            val files = if (d.isDirectory) d.listFiles().orEmpty().sortedBy { it.name } else listOf(d)
                            c.getOutputStream().write(files.joinToString("") {
                                if (cmd == "LIST") line(it) else it.name + "\r\n" }.toByteArray())
                        }
                    }
                    "RETR" -> if (target?.isFile != true) say("550 No file") else
                        transfer { c -> target.inputStream().use { pipe(it, c.getOutputStream()) } }
                    "STOR" -> if (target == null || target.isDirectory || target.parentFile?.isDirectory != true) say("550 Bad path") else
                        transfer { c ->
                            val part = File(target.path + ".part")
                            try {
                                part.outputStream().use { pipe(c.getInputStream(), it) }
                                if (!part.renameTo(target)) throw IOException("không đổi tên được")
                                changed(target)
                            } finally { part.delete() }
                        }
                    "SIZE" -> if (target?.isFile == true) say("213 ${target.length()}") else say("550 No file")
                    "MDTM" -> if (target?.exists() == true) say("213 " + SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
                        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(target.lastModified()))) else say("550 No file")
                    "DELE" -> if (target?.isFile == true && target.delete()) { changed(target); say("250 OK") } else say("550 Failed")
                    "RMD", "XRMD" -> if (target != null && target != root && target.isDirectory && target.delete()) say("250 OK") else say("550 Failed")
                    "MKD", "XMKD" -> if (target != null && target.mkdir()) say("257 \"${shown(target)}\"") else say("550 Failed")
                    "RNFR" -> { from = target?.takeIf { it != root && it.exists() }; say(if (from != null) "350 Next" else "550 Not found") }
                    "RNTO" -> {
                        val f = from
                        from = null
                        if (f != null && target != null && !target.exists() && f.renameTo(target)) { changed(f); changed(target); say("250 OK") }
                        else say("550 Failed")
                    }
                    else -> say("502 Not supported")
                }
            }
        } finally { data?.close() }
    }
}
