package com.example.remotectl

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import java.io.ByteArrayOutputStream

/**
 * Captures the screen at a modest resolution/frame-rate (this is a text-chat
 * remote control, not a game-streaming tool) and pushes JPEG frames to the PC
 * relay server through WsManager. Runs as a foreground service so Android
 * does not kill it while the screen is off or the app is backgrounded.
 */
class CaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    @Volatile private var running = true

    // Keep this conservative: text chat does not need 120fps / full-res.
    private val targetWidth = 1080
    private var targetHeight = 1040 // recalculated from real aspect ratio
    private val frameIntervalMs = 200L // ~5 fps

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channelId = "remotectl_capture"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "Remote control", NotificationManager.IMPORTANCE_LOW
            )
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
        val notification = Notification.Builder(this, channelId)
            .setContentTitle("RemoteCtl đang chạy")
            .setContentText("Điện thoại có thể được điều khiển từ xa")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notification)
        }

        val resultCode = intent?.getIntExtra("resultCode", Activity_RESULT_CANCELED) ?: return START_NOT_STICKY
        val data = intent.getParcelableExtra<Intent>("data") ?: return START_NOT_STICKY
        val token = intent.getStringExtra("token") ?: return START_NOT_STICKY
        if (mediaProjection != null) return START_NOT_STICKY
        HostServer.start(this, token)
        Tunnel.start(this)

        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mgr.getMediaProjection(resultCode, data)
        // Android 14+ bắt buộc đăng ký callback trước khi quay
        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, android.os.Handler(mainLooper))
        startCapture()
        Logger.add("CAPTURE", "bắt đầu quay màn hình")
        Auto.disarm(this)

        return START_NOT_STICKY
    }

    private fun startCapture() {
        val metrics = DisplayMetrics()
        (getSystemService(WINDOW_SERVICE) as android.view.WindowManager)
            .defaultDisplay.getRealMetrics(metrics)

        val aspect = metrics.heightPixels.toFloat() / metrics.widthPixels.toFloat()
        targetHeight = (targetWidth * aspect).toInt()

        imageReader = ImageReader.newInstance(
            targetWidth, targetHeight, PixelFormat.RGBA_8888, 2
        )

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "RemoteCtlCapture",
            targetWidth, targetHeight, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface, null, null
        )

        Thread {
            var last: Bitmap? = null
            var sentWidth = 0
            while (running) {
                try {
                    val image = imageReader?.acquireLatestImage()
                    if (image != null) {
                        last = imageToBitmap(image)
                        image.close()
                    }
                    val frame = last
                    val width = HostServer.width
                    // gửi khi có hình mới hoặc khi người xem đổi độ phân giải
                    if (!HostServer.wantsScreen) {
                        sentWidth = 0 // gửi lại ngay khi có người xem
                    } else if (frame != null && (image != null || width != sentWidth)) {
                        sentWidth = width
                        val scaled = if (width >= frame.width) frame else
                            Bitmap.createScaledBitmap(frame, width, frame.height * width / frame.width, true)
                        HostServer.sendFrame(bitmapToJpeg(scaled))
                    }
                } catch (e: Exception) {
                    Logger.add("CAPTURE", "khung hình lỗi: $e")
                }
                Thread.sleep(frameIntervalMs)
            }
        }.start()
    }

    private fun imageToBitmap(image: android.media.Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width

        val bitmap = Bitmap.createBitmap(
            image.width + rowPadding / pixelStride, image.height, Bitmap.Config.ARGB_8888
        )
        bitmap.copyPixelsFromBuffer(buffer)
        return if (rowPadding == 0) bitmap else Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height)
    }

    private fun bitmapToJpeg(bitmap: Bitmap): ByteArray {
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 75, stream)
        return stream.toByteArray()
    }

    override fun onDestroy() {
        super.onDestroy()
        running = false
        Logger.add("CAPTURE", "dừng")
        virtualDisplay?.release()
        mediaProjection?.stop()
        Tunnel.stop()
        HostServer.stop()
    }

    companion object {
        const val Activity_RESULT_CANCELED = 0
    }
}
