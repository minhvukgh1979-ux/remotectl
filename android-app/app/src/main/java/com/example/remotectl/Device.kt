package com.example.remotectl

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku

/** Tab "Máy" trên trang web: thông tin máy, danh sách ứng dụng, dừng/tắt/bật. */
object Device {
    private val SELF = "moe.shizuku.privileged.api"

    fun handle(c: Context, msg: JSONObject, reply: (String) -> Unit) {
        Thread {
            runCatching {
                val adb = Shizuku.pingBinder() &&
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                val op = msg.optString("op")
                val keep = Cleaner.keep(c)
                var result = ""
                if (op.isNotEmpty() && adb) result = act(c, op, msg.optString("p"), keep)
                reply(JSONObject().put("type", "device")
                    .put("info", result + info(c, adb))
                    .put("apps", apps(c, adb, keep)).toString())
            }.onFailure {
                Logger.error("DEVICE", it)
                reply(JSONObject().put("type", "note").put("text", "Lỗi đọc máy, xem log").toString())
            }
        }.start()
    }

    private fun canStop(c: Context, p: String) = p != c.packageName && p != SELF

    private fun canDisable(p: String, system: Boolean, keep: Set<String>) =
        p !in keep && (!system || p in Cleaner.BLOAT)

    private fun isSystem(a: ApplicationInfo) = a.flags and ApplicationInfo.FLAG_SYSTEM != 0

    /** Kiểm tra lại ở phía máy, không tin dữ liệu trang web gửi lên. */
    private fun act(c: Context, op: String, p: String, keep: Set<String>): String {
        val a = c.packageManager.getInstalledApplications(0).find { it.packageName == p }
            ?: return "Không có ứng dụng này\n"
        val command = when {
            op == "stop" && canStop(c, p) -> "am force-stop $p"
            op == "disable" && canDisable(p, isSystem(a), keep) -> "pm disable-user --user 0 $p"
            op == "enable" -> "pm enable $p"
            else -> return "Không được phép làm việc này\n"
        }
        val (code, out) = Cleaner.sh(command)
        Logger.add("DEVICE", "$command: $out")
        if (code == 0 && op != "stop") {
            val prefs = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
            val off = HashSet(prefs.getStringSet("cleaned", emptySet()).orEmpty())
            if (op == "disable") off.add(p) else off.remove(p)
            prefs.edit().putStringSet("cleaned", off).apply()
        }
        return if (code == 0) "Đã làm: $p\n" else "Lỗi: $out\n"
    }

    private fun info(c: Context, adb: Boolean): String {
        val mem = ActivityManager.MemoryInfo()
        (c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mem)
        val disk = StatFs(Environment.getDataDirectory().path)
        val battery = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val temp = (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val gb = 1_000_000_000.0
        var text = "RAM trống: %.1f / %.1f GB\n".format(mem.availMem / gb, mem.totalMem / gb) +
            "Bộ nhớ trống: %.1f / %.1f GB\n".format(disk.availableBytes / gb, disk.totalBytes / gb) +
            "Pin: $level%, $temp °C\n"
        text += if (adb) "\n" + Cleaner.sh("top -n 1 -b -m 8").second
            else "\nShizuku chưa chạy hoặc chưa cho phép: chỉ xem được, không thao tác được."
        return text
    }

    private fun apps(c: Context, adb: Boolean, keep: Set<String>): JSONArray {
        val pm = c.packageManager
        val list = pm.getInstalledApplications(0)
            .filter { !isSystem(it) || it.packageName in Cleaner.BLOAT || it.packageName in keep }
            .map { it to pm.getApplicationLabel(it).toString() }
            .sortedBy { it.second.lowercase() }
        val out = JSONArray()
        for ((a, name) in list) {
            val p = a.packageName
            out.put(JSONObject().put("p", p).put("n", name).put("on", a.enabled)
                .put("stop", adb && a.enabled && canStop(c, p))
                .put("off", adb && canDisable(p, isSystem(a), keep)))
        }
        return out
    }
}
