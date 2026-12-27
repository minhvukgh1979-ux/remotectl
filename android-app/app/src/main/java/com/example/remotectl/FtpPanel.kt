package com.example.remotectl

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.concurrent.thread

object FtpPanel {
    private var server: FtpServer? = null
    private var lock: PowerManager.WakeLock? = null

    private fun wifi() = NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && (it.name.startsWith("wlan") || it.name.startsWith("ap") || it.name.startsWith("swlan")) }
        .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }

    fun allowed(a: Activity): Boolean {
        if (Build.VERSION.SDK_INT >= 30) {
            if (Environment.isExternalStorageManager()) return true
            a.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + a.packageName)))
        } else {
            val p = android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            if (a.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED) return true
            a.requestPermissions(arrayOf(p), 7)
        }
        return false
    }

    fun dialog(a: Activity) {
        val prefs = a.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
        val pass = prefs.getString("ftppass", null)
            ?: (1..8).map { "abcdefghjkmnpqrstuvwxyz23456789"[java.security.SecureRandom().nextInt(31)] }
                .joinToString("").also { prefs.edit().putString("ftppass", it).apply() }
        val running = server?.takeIf { it.running }
        val box = AlertDialog.Builder(a).setTitle("Chép file qua wifi (FTP)")
        if (running != null) box.setMessage("Đang bật. Trên máy tính cùng wifi, gõ vào File Explorer:\n\n" +
            "ftp://${wifi()?.hostAddress}:${running.port}\n\nTên: admin\nMật khẩu: $pass\n\nTự tắt sau 15 phút không dùng.")
            .setPositiveButton("Tắt FTP") { _, _ -> stop() }.setNegativeButton("Đóng", null)
        else box.setMessage("Chỉ dùng trong wifi nhà. FTP không mã hóa, đừng bật ở wifi công cộng.")
            .setPositiveButton("Bật (thêm, sửa, xóa)") { _, _ -> start(a, pass, true) }
            .setNeutralButton("Bật (chỉ tải về)") { _, _ -> start(a, pass, false) }
            .setNegativeButton("Hủy", null)
        box.show()
    }

    private fun start(a: Activity, pass: String, writable: Boolean) {
        if (!allowed(a)) return toast(a, "Cấp quyền truy cập tệp rồi bấm FTP lần nữa")
        val app = a.applicationContext
        // mở cổng ở luồng phụ vì không được dùng mạng trên luồng chính
        thread {
            val result = runCatching {
                stop()
                val ip = wifi() ?: error("Điện thoại chưa nối wifi")
                val s = FtpServer(Environment.getExternalStorageDirectory(), ip, 2121, "admin", pass, writable) {
                    MediaScannerConnection.scanFile(app, arrayOf(it.path), null, null)
                }
                server = s
                lock = (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "remotectl:ftp").apply { acquire(3_600_000L) }
                thread(isDaemon = true) {
                    while (s.running && System.currentTimeMillis() - s.lastUsed < 900_000) Thread.sleep(10_000)
                    if (server === s) stop()
                }
            }
            a.runOnUiThread { result.onSuccess { dialog(a) }.onFailure { toast(a, "Không bật được FTP: ${it.message}") } }
        }
    }

    @Synchronized fun stop() {
        server?.stop()
        server = null
        lock?.let { if (it.isHeld) it.release() }
        lock = null
    }

    private fun toast(a: Activity, t: String) = android.widget.Toast.makeText(a, t, android.widget.Toast.LENGTH_LONG).show()
}
