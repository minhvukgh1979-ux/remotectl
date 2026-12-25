package com.example.remotectl

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.net.URL

/** Hỏi GitHub Releases xem có bản mới không. Tag có dạng v<số build>. */
object Updater {
    fun check(activity: Activity) {
        if (BuildConfig.REPO.isEmpty()) return
        Thread {
            runCatching {
                val c = URL("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest").openConnection()
                c.connectTimeout = 10_000
                c.readTimeout = 10_000
                val r = JSONObject(c.getInputStream().bufferedReader().use { it.readText() })
                val build = r.getString("tag_name").removePrefix("v").toInt()
                if (build <= BuildConfig.VERSION_CODE) return@runCatching
                val url = r.getJSONArray("assets").getJSONObject(0).getString("browser_download_url")
                activity.runOnUiThread {
                    if (!activity.isFinishing) AlertDialog.Builder(activity)
                        .setTitle("Có bản mới $build (đang dùng ${BuildConfig.VERSION_CODE})")
                        .setMessage(r.optString("body"))
                        .setPositiveButton("Tải về") { _, _ ->
                            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                        .setNegativeButton("Để sau", null)
                        .show()
                }
            }
        }.start()
    }
}
