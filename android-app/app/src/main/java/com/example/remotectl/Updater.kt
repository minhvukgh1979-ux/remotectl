package com.example.remotectl

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.net.URL

/** Tải bản mới từ GitHub Releases (tag v<số build>) rồi cài đè. */
object Updater {
    @Volatile private var busy = false

    private fun latest(): Pair<Int, String> {
        val c = URL("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest").openConnection()
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        val r = JSONObject(c.getInputStream().bufferedReader().use { it.readText() })
        val build = r.getString("tag_name").removePrefix("v").toInt()
        return build to r.getJSONArray("assets").getJSONObject(0).getString("browser_download_url")
    }

    fun check(activity: Activity) {
        if (BuildConfig.REPO.isEmpty()) return
        Thread {
            runCatching {
                val build = latest().first
                if (build <= BuildConfig.VERSION_CODE) return@runCatching
                activity.runOnUiThread {
                    if (!activity.isFinishing) AlertDialog.Builder(activity)
                        .setTitle("Có bản mới $build (đang dùng ${BuildConfig.VERSION_CODE})")
                        .setPositiveButton("Cập nhật") { _, _ -> install(activity.applicationContext) }
                        .setNegativeButton("Để sau", null)
                        .show()
                }
            }.onFailure { Logger.add("UPDATE", "kiểm tra lỗi: $it") }
        }.start()
    }

    fun install(context: Context, report: (String) -> Unit = {}) {
        val say = { s: String -> Logger.add("UPDATE", s); report(s) }
        if (busy) return say("Đang cập nhật rồi")
        if (!context.packageManager.canRequestPackageInstalls()) {
            say("Chưa cho phép cài ứng dụng: bật quyền cho RemoteCtl trên máy rồi bấm lại")
            runCatching {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return
        }
        busy = true
        Thread {
            try {
                val (build, url) = latest()
                if (build <= BuildConfig.VERSION_CODE) {
                    say("Đang là bản mới nhất (${BuildConfig.VERSION_CODE})")
                } else {
                    say("Đang tải bản $build")
                    val installer = context.packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    params.setAppPackageName(context.packageName)
                    if (Build.VERSION.SDK_INT >= 31)
                        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                    val id = installer.createSession(params)
                    installer.openSession(id).use { s ->
                        val c = URL(url).openConnection()
                        c.connectTimeout = 15_000
                        c.readTimeout = 60_000
                        c.getInputStream().use { input ->
                            s.openWrite("app.apk", 0, -1).use { out ->
                                input.copyTo(out)
                                s.fsync(out)
                            }
                        }
                        say("Tải xong, đang cài. Kết nối sẽ ngắt, chờ link mới")
                        Auto.arm(context, resume = true)
                        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                        val done = PendingIntent.getBroadcast(context, id,
                            Intent(context, InstallReceiver::class.java), flags)
                        s.commit(done.intentSender)
                    }
                }
            } catch (e: Exception) {
                say("Cập nhật lỗi: $e")
                Auto.disarm(context)
            } finally {
                busy = false
            }
        }.start()
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Logger.init(context)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Logger.add("UPDATE", "đã cài bản ${BuildConfig.VERSION_CODE}")
            return
        }
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)
        Logger.add("UPDATE", "trạng thái cài $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val ask = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { (ControlAccessibilityService.instance ?: context).startActivity(ask) }
                .onFailure { Logger.add("UPDATE", "không mở được màn cài: $it") }
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            Auto.disarm(context)
        }
    }
}
