package com.example.remotectl

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.provider.Telephony
import android.widget.Toast
import rikka.shizuku.Shizuku

/** Tắt ứng dụng thừa bằng quyền ADB của Shizuku. Chỉ tắt, không xóa, nên bật lại được. */
object Cleaner {
    val KEEP = setOf("com.zing.zalo", "com.facebook.orca", "moe.shizuku.privileged.api")

    // ứng dụng hệ thống được phép tắt, cái nào không có trong danh sách thì không đụng tới
    val BLOAT = """
        com.facebook.katana com.facebook.appmanager com.facebook.services com.facebook.system
        com.google.android.youtube com.google.android.gm com.google.android.apps.maps
        com.google.android.apps.docs com.google.android.apps.photos com.google.android.apps.tachyon
        com.google.android.music com.google.android.videos com.google.android.googlequicksearchbox
        com.google.android.apps.wellbeing com.google.ar.core com.google.ar.lens
        com.miui.msa.global com.miui.analytics com.miui.android.fashiongallery
        com.mi.android.globalminusscreen com.mi.global.bbs com.miui.enbbs com.miui.fm
        com.miui.player com.miui.videoplayer com.miui.gallery com.miui.notes com.miui.calculator
        com.miui.compass com.miui.weather2 com.miui.screenrecorder com.miui.yellowpage
        com.miui.hybrid com.miui.bugreport com.mi.globalbrowser com.xiaomi.midrop
        com.xiaomi.scanner com.xiaomi.payment com.xiaomi.discover cn.wps.xiaomi.abroad.lite
        com.alibaba.aliexpresshd com.amazon.aa com.amazon.appmanager
    """.trim().split(Regex("\\s+")).toSet()

    fun open(a: Activity) {
        if (!Shizuku.pingBinder()) return message(a, "Chưa có Shizuku",
            "Cài app Shizuku, rồi kích hoạt bằng lệnh ADB mà Shizuku hiển thị. Sau đó quay lại bấm Dọn máy.")
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(1)
            Toast.makeText(a, "Chọn Cho phép, rồi bấm Dọn máy lại", Toast.LENGTH_LONG).show()
            return
        }
        background(a) {
            val keep = keep(a)
            val user = packages("-3")
            val found = (user + packages("-s").filter { it in BLOAT }).filter { it !in keep }.sorted()
            a.runOnUiThread { choose(a, found, user.toSet()) }
        }
    }

    /** Giữ thêm bàn phím, màn hình chính, tin nhắn và dịch vụ trợ năng đang dùng. */
    fun keep(a: Context): Set<String> {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val ime = Settings.Secure.getString(a.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val access = Settings.Secure.getString(a.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
        return KEEP + a.packageName + listOfNotNull(
            ime?.substringBefore('/'),
            a.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName,
            a.packageManager.resolveActivity(web, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName,
            Telephony.Sms.getDefaultSmsPackage(a)
        ) + access.orEmpty().split(':').map { it.substringBefore('/') }
    }

    private fun choose(a: Activity, found: List<String>, user: Set<String>) {
        val on = BooleanArray(found.size) { true }
        val names = found.map { if (it in user) "$it (bạn tự cài)" else it }.toTypedArray()
        val dialog = AlertDialog.Builder(a)
            .setTitle("Tắt ${found.size} ứng dụng? Bỏ chọn cái muốn giữ")
            .setMultiChoiceItems(names, on) { _, i, checked -> on[i] = checked }
            .setPositiveButton("Tắt") { _, _ -> apply(a, found.filterIndexed { i, _ -> on[i] }, false) }
            .setNeutralButton("Bật lại đã tắt") { _, _ -> apply(a, saved(a).toList(), true) }
            .setNegativeButton("Hủy", null)
        dialog.show()
    }

    private fun apply(a: Activity, list: List<String>, enable: Boolean) = background(a) {
        val done = saved(a).toMutableSet()
        var failed = 0
        for (p in list) {
            val (code, out) = sh(if (enable) "pm enable $p" else "pm disable-user --user 0 $p")
            if (code == 0) { if (enable) done.remove(p) else done.add(p) } else failed++
            Logger.add("CLEAN", "$p: $out")
            // lưu từng bước để lỡ app bị tắt giữa chừng vẫn bật lại được
            prefs(a).edit().putStringSet("cleaned", HashSet(done)).commit()
        }
        if (!enable) sh("dumpsys deviceidle whitelist +${a.packageName}")
        a.runOnUiThread { message(a, "Xong",
            "${if (enable) "Đã bật lại" else "Đã tắt"} ${list.size - failed} ứng dụng, lỗi $failed (xem log).") }
    }

    private fun prefs(a: Activity) = a.getSharedPreferences("remotectl", Activity.MODE_PRIVATE)
    private fun saved(a: Activity): Set<String> = prefs(a).getStringSet("cleaned", emptySet()).orEmpty()

    private fun packages(kind: String) = sh("pm list packages -e $kind").second.lines()
        .map { it.removePrefix("package:").trim() }
        .filter { it.matches(Regex("[A-Za-z0-9_.]+")) }

    fun sh(command: String): Pair<Int, String> {
        // newProcess bị ẩn trong thư viện Shizuku 13 nên phải gọi qua reflection
        val m = Shizuku::class.java.getDeclaredMethod("newProcess",
            Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        val p = m.invoke(null, arrayOf("sh", "-c", "$command 2>&1"), null, null) as Process
        val out = p.inputStream.bufferedReader().readText().trim()
        return p.waitFor() to out
    }

    private fun background(a: Activity, work: () -> Unit) {
        Thread {
            runCatching(work).onFailure { e ->
                Logger.error("CLEAN", e)
                a.runOnUiThread { message(a, "Lỗi dọn máy", e.toString()) }
            }
        }.start()
    }

    private fun message(a: Activity, title: String, text: String) {
        if (!a.isFinishing) AlertDialog.Builder(a).setTitle(title).setMessage(text).setPositiveButton("OK", null).show()
    }
}
