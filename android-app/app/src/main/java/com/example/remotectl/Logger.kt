package com.example.remotectl

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Nhật ký ghi ra file. Không ghi mật khẩu và không ghi nội dung gõ. */
object Logger {
    private var file: File? = null
    private var hooked = false

    @Synchronized fun init(context: Context) {
        if (file == null) file = File(context.applicationContext.filesDir, "remotectl.log")
        if (hooked) return
        hooked = true
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            add("CRASH", Log.getStackTraceString(e))
            // bị văng thì tự tắt nhận dạng để mở lại không văng tiếp
            runCatching {
                val prefs = context.applicationContext.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
                prefs.getString("detect", null)?.let {
                    prefs.edit().putString("detect", org.json.JSONObject(it).put("on", false).toString()).commit()
                }
            }
            old?.uncaughtException(t, e)
        }
        add("APP", "bản ${BuildConfig.VERSION_CODE}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
    }

    @Synchronized fun add(tag: String, msg: String) {
        val f = file ?: return
        runCatching {
            if (f.length() > 1_000_000) {
                val prev = File(f.path + ".1")
                prev.delete()
                f.renameTo(prev)
            }
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            f.appendText(hide("$time [$tag] $msg\n"))
        }
    }

    /** Ghi cả chuỗi nguyên nhân của lỗi. */
    fun error(tag: String, e: Throwable) = add(tag, Log.getStackTraceString(e))

    private fun hide(s: String) = s.replace(Regex("rtsp://[^/\\s]*@"), "rtsp://***@")

    @Synchronized fun dump(): String {
        val f = file ?: return ""
        val prev = File(f.path + ".1")
        val saved = (if (prev.exists()) prev.readText() else "") + (if (f.exists()) f.readText() else "")
        val system = runCatching {
            Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "2000")).inputStream.bufferedReader().readText()
        }.getOrDefault("")
        return hide(saved + "\n===== LOGCAT =====\n" + system)
    }
}
