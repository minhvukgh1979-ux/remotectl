package com.example.remotectl

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder

/** Dịch vụ ghi camera chạy ngầm, không phụ thuộc server hay trang điều khiển. */
class RecordService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "toggle") prefs(this).edit().putBoolean("rec_on", !on(this)).commit()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("rec", "Ghi camera", NotificationManager.IMPORTANCE_LOW))
        val toggle = PendingIntent.getService(this, 2, Intent(this, RecordService::class.java).setAction("toggle"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(2, Notification.Builder(this, "rec")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(if (on(this)) "Đang ghi camera" else "Đã dừng ghi camera")
            .addAction(Notification.Action.Builder(null, if (on(this)) "Dừng" else "Lưu tiếp", toggle).build())
            .build())
        val url = prefs(this).getString("rtsp", "").orEmpty()
        if (on(this) && url.isNotEmpty()) Recorder.start(this, url) else Recorder.stop()
        Flow.start(this) // lịch tiếng cũ đã gộp vào Kịch bản
        Detector.start(this)
        return START_STICKY
    }

    override fun onDestroy() { Recorder.stop() }

    companion object {
        private fun prefs(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
        fun on(c: Context) = prefs(c).getBoolean("rec_on", true)

        fun sync(c: Context) {
            if (prefs(c).getString("rtsp", "").orEmpty().isEmpty()) return
            runCatching { c.startForegroundService(Intent(c, RecordService::class.java)) }
                .onFailure { Logger.error("REC", it) }
        }

        fun set(c: Context, value: Boolean) {
            prefs(c).edit().putBoolean("rec_on", value).commit()
            sync(c)
        }
    }
}

/** Tự ghi lại sau khi khởi động máy hoặc cập nhật app. */
class RecordBoot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Logger.add("REC", "tự khởi động")
        RecordService.sync(context)
    }
}
