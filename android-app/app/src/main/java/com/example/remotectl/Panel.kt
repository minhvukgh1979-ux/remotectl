package com.example.remotectl

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import org.json.JSONObject

/** Chỉnh màn hình và đọc vị trí theo yêu cầu từ trang web. */
object Panel {
    fun grant(a: Activity) {
        val list = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        // Android 10: xin "Cho phép mọi lúc" để đọc được khi app chạy ngầm
        if (android.os.Build.VERSION.SDK_INT == 29) list.add(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        a.requestPermissions(list.toTypedArray(), 2)
        if (!Settings.System.canWrite(a)) a.startActivity(
            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${a.packageName}")))
    }

    fun screen(c: Context, msg: JSONObject): String {
        val r = c.contentResolver
        var note = ""
        if (msg.optBoolean("wake")) {
            @Suppress("DEPRECATION")
            (c.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "remotectl:wake"
            ).acquire(10_000)
        }
        if (msg.has("brightness") || msg.has("timeout")) {
            if (!Settings.System.canWrite(c)) note = "Trên máy, bấm \"Cấp quyền màn hình và vị trí\" trước"
            else {
                if (msg.has("brightness")) {
                    Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
                    Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS, msg.optInt("brightness").coerceIn(1, 255))
                }
                if (msg.has("timeout")) // 0 = không bao giờ
                    Settings.System.putInt(r, Settings.System.SCREEN_OFF_TIMEOUT,
                        msg.optInt("timeout").let { if (it <= 0) Int.MAX_VALUE else it })
                note = "Đã chỉnh màn hình"
            }
        }
        return JSONObject().put("type", "screen").put("note", note)
            .put("brightness", Settings.System.getInt(r, Settings.System.SCREEN_BRIGHTNESS, 100))
            .put("timeout", Settings.System.getInt(r, Settings.System.SCREEN_OFF_TIMEOUT, 60000)).toString()
    }

    @SuppressLint("MissingPermission")
    fun location(c: Context, reply: (String) -> Unit) {
        // gửi ở luồng riêng vì không được dùng mạng trên luồng chính
        fun send(l: Location?, note: String) {
            val o = JSONObject().put("type", "loc").put("note", note)
            if (l != null) o.put("lat", l.latitude).put("lon", l.longitude)
                .put("acc", l.accuracy.toInt()).put("time", l.time)
            Thread { runCatching { reply(o.toString()) } }.start()
        }
        if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            return send(null, "Trên máy, bấm \"Cấp quyền màn hình và vị trí\" trước")
        val m = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val on = m.getProviders(true).filter { it != LocationManager.PASSIVE_PROVIDER }
        val last = on.mapNotNull { m.getLastKnownLocation(it) }.maxByOrNull { it.time }
        send(last, if (on.isEmpty()) "Máy đang tắt Vị trí" else if (last == null) "Đang tìm vị trí..." else "Vị trí gần nhất")
        Handler(Looper.getMainLooper()).post {
            val provider = if (LocationManager.NETWORK_PROVIDER in on) LocationManager.NETWORK_PROVIDER else on.firstOrNull()
            if (provider != null) runCatching {
                @Suppress("DEPRECATION")
                // Android 10 cần đủ các hàm này, thiếu là văng app
                m.requestSingleUpdate(provider, object : android.location.LocationListener {
                    override fun onLocationChanged(l: Location) = send(l, "Vừa cập nhật")
                    @Deprecated("Android cũ vẫn gọi")
                    override fun onStatusChanged(p: String?, s: Int, e: android.os.Bundle?) {}
                    override fun onProviderEnabled(p: String) {}
                    override fun onProviderDisabled(p: String) {}
                }, Looper.getMainLooper())
            }.onFailure { Logger.add("LOC", it.toString()) }
        }
    }
}
