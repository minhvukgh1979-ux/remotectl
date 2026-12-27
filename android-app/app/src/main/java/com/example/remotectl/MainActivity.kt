package com.example.remotectl

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences

    private val token: String get() {
        return prefs.getString("auto_token", null) ?: run {
            val chars = "abcdefghjkmnpqrstuvwxyz23456789"
            val rnd = java.security.SecureRandom()
            val t = (1..12).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
            prefs.edit().putString("auto_token", t).apply()
            t
        }
    }

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val status = findViewById<TextView>(R.id.textStatus)
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                startForegroundService(Intent(this, CaptureService::class.java).apply {
                    putExtra("resultCode", result.resultCode)
                    putExtra("data", result.data)
                    putExtra("token", token)
                })
                showStatus()
            } else {
                status.text = "Bạn đã từ chối quyền quay màn hình"
            }
        }

    private fun recordDialog() {
        val on = RecordService.on(this)
        val card = Recorder.useCard(this)
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Ghi camera 24/24")
            .setMessage(Recorder.status(this))
            .setPositiveButton(if (on) "Dừng ghi" else "Bật ghi") { _, _ -> RecordService.set(this, !on) }
            .setNeutralButton(if (card) "Lưu vào máy" else "Lưu vào thẻ nhớ") { _, _ ->
                if (!card && Recorder.card(this) == null)
                    android.widget.Toast.makeText(this, "Không thấy thẻ nhớ", android.widget.Toast.LENGTH_LONG).show()
                else Recorder.setCard(this, !card)
            }
            .setNegativeButton("Đóng", null)
            .show()
        val handler = android.os.Handler(mainLooper)
        val refresh = object : Runnable {
            override fun run() {
                if (!dialog.isShowing) return
                dialog.setMessage(Recorder.status(this@MainActivity))
                handler.postDelayed(this, 2000)
            }
        }
        handler.postDelayed(refresh, 2000)
        // mở app mà dịch vụ chưa chạy thì bật luôn
        RecordService.sync(this)
    }

    private fun fullDialog() {
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding(48, 16, 48, 0)
        }
        fun pick(label: String, values: List<Int>, value: Int, unit: String) = android.widget.Spinner(this).apply {
            box.addView(TextView(this@MainActivity).apply { text = label })
            adapter = android.widget.ArrayAdapter(this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item, values.map { "$it $unit" })
            setSelection(values.indexOf(value).coerceAtLeast(0))
            box.addView(this)
        }
        val gb = pick("Bắt đầu xóa khi còn trống dưới", Recorder.GB_CHOICES, Recorder.keepGb(this), "GB")
        val n = pick("Mỗi đợt xóa", Recorder.BATCH_CHOICES, Recorder.batch(this), "đoạn cũ nhất")
        android.app.AlertDialog.Builder(this).setTitle("Khi gần đầy").setView(box)
            .setPositiveButton("Lưu") { _, _ ->
                Recorder.setClean(this, Recorder.GB_CHOICES[gb.selectedItemPosition],
                    Recorder.BATCH_CHOICES[n.selectedItemPosition])
            }
            .setNegativeButton("Hủy", null).show()
    }

    private val ticker = android.os.Handler(android.os.Looper.getMainLooper())
    private val refreshRec = object : Runnable {
        override fun run() {
            findViewById<TextView>(R.id.textRec).text = Recorder.status(this@MainActivity)
            ticker.postDelayed(this, 2000)
        }
    }

    override fun onResume() {
        super.onResume()
        RecordService.sync(this) // mở app mà việc ghi chưa chạy thì bật lại
        ticker.post(refreshRec)
    }

    override fun onPause() {
        ticker.removeCallbacks(refreshRec)
        super.onPause()
    }

    private fun qrDialog() {
        val code = Phrase.code(this)
        android.app.AlertDialog.Builder(this)
            .setTitle("Mã tra link")
            .setMessage(code.chunked(4).joinToString("-") + "\n\nAi có mã hoặc QR này sẽ xem được link, nên đừng chia sẻ.")
            .setPositiveButton("Hiện QR") { _, _ ->
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(Phrase.PAGE + "#qr=" + code)))
            }
            .setNeutralButton("Đổi ám hiệu") { _, _ -> phraseDialog() }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun phraseDialog() {
        val input = android.widget.EditText(this)
        input.hint = "Ít nhất 12 chữ và số, để trống: mã ngẫu nhiên"
        android.app.AlertDialog.Builder(this)
            .setTitle("Ám hiệu mới")
            .setView(input)
            .setPositiveButton("Lưu") { _, _ ->
                val text = input.text.toString().trim()
                var ok = true
                if (text.isEmpty()) Phrase.newCode(this) else ok = Phrase.set(this, text)
                if (ok && Tunnel.status.startsWith("https://")) Phrase.publish(this, Tunnel.status)
                android.widget.Toast.makeText(this, if (ok) "Đã lưu" else "Quá ngắn, chưa đổi", android.widget.Toast.LENGTH_LONG).show()
                qrDialog()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun showStatus() {
        findViewById<TextView>(R.id.textStatus).text =
            "Mở trên trình duyệt:\n${Tunnel.status}\n\nCùng wifi:\n${addresses()}\n\nMật khẩu: $token"
    }

    private fun addresses() = java.net.NetworkInterface.getNetworkInterfaces().toList()
        .flatMap { it.inetAddresses.toList() }
        .filter { it is java.net.Inet4Address && !it.isLoopbackAddress }
        .joinToString("\n") { "http://${it.hostAddress}:${HostServer.PORT}" }

    private fun resumeServer() {
        Logger.add("AUTO", "xin quyền quay màn hình")
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureLauncher.launch(mgr.createScreenCaptureIntent())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("auto", false)) resumeServer()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Fold.tabs((findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup).getChildAt(0) as android.widget.LinearLayout)
        title = "RemoteCtl ${BuildConfig.VERSION_NAME}"
        Logger.init(this)
        prefs = getSharedPreferences("remotectl", MODE_PRIVATE)
        val auto = intent.getBooleanExtra("auto", false)
        if (!auto) Updater.check(this)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        Tunnel.onStatus = { runOnUiThread { showStatus() } }

        findViewById<Button>(R.id.btnGrantCapture).setOnClickListener {
            val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            captureLauncher.launch(mgr.createScreenCaptureIntent())
        }
        findViewById<Button>(R.id.btnOpenAccessibility).setOnClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                .onFailure { android.widget.Toast.makeText(this, "Máy không có trang này, hãy bật bằng ADB", android.widget.Toast.LENGTH_LONG).show() }
        }
        findViewById<Button>(R.id.btnNotif).setOnClickListener {
            startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
        }
        findViewById<Button>(R.id.btnPanel).setOnClickListener { Panel.grant(this) }
        findViewById<Button>(R.id.btnPassword).setOnClickListener {
            val input = android.widget.EditText(this)
            android.app.AlertDialog.Builder(this)
                .setTitle("Mật khẩu mới (ít nhất 8 ký tự)")
                .setView(input)
                .setPositiveButton("Lưu") { _, _ ->
                    val value = input.text.toString().trim()
                    val ok = value.length >= 8
                    if (ok) {
                        prefs.edit().putString("auto_token", value).apply()
                        HostServer.changePassword(value)
                        showStatus()
                    }
                    android.widget.Toast.makeText(this, if (ok) "Đã đổi mật khẩu" else "Quá ngắn, chưa đổi", android.widget.Toast.LENGTH_LONG).show()
                }
                .setNegativeButton("Hủy", null)
                .show()
        }
        findViewById<Button>(R.id.btnCamera).setOnClickListener {
            val input = android.widget.EditText(this)
            input.hint = "rtsp://admin:MATKHAU@192.168.1.105:554/onvif2"
            input.setText(prefs.getString("rtsp", ""))
            android.app.AlertDialog.Builder(this)
                .setTitle("Địa chỉ camera (RTSP)")
                .setView(input)
                .setPositiveButton("Lưu") { _, _ ->
                    prefs.edit().putString("rtsp", input.text.toString().trim()).apply()
                    RecordService.sync(this)
                }
                .setNegativeButton("Hủy", null)
                .show()
        }
        findViewById<Button>(R.id.btnPlayback).setOnClickListener {
            startActivity(Intent(this, PlaybackActivity::class.java))
        }
        findViewById<Button>(R.id.btnFull).setOnClickListener { fullDialog() }
        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            val ids = listOf(R.id.btnScen, R.id.btnFull, R.id.btnCamera)
            android.app.AlertDialog.Builder(this)
                .setItems(ids.map { findViewById<Button>(it).text }.toTypedArray()) { _, i ->
                    findViewById<Button>(ids[i]).performClick()
                }.show()
        }
        findViewById<Button>(R.id.btnReset).setOnClickListener {
            android.app.AlertDialog.Builder(this).setTitle("Khôi phục mặc định?")
                .setMessage("Cài đặt phát hiện, kịch bản, lịch phát tiếng và tự xóa sẽ về ban đầu. Giữ địa chỉ camera, mật khẩu và bản ghi.")
                .setPositiveButton("Khôi phục") { _, _ -> Reset.run(this) }
                .setNegativeButton("Hủy", null).show()
        }
        findViewById<Button>(R.id.btnPassword).let { anchor ->
            val ftp = Button(this).apply { text = "📁 Chép file qua wifi (FTP)"; isAllCaps = false; setOnClickListener { FtpPanel.dialog(this@MainActivity) } }
            val parent = anchor.parent as android.view.ViewGroup
            parent.addView(ftp, parent.indexOfChild(anchor) + 1)
            val web = Button(this).apply { isAllCaps = false }
            fun label() { web.text = "🌐 Tệp trên web: " + if (WebFiles.enabled(this)) "đang BẬT" else "đang tắt" }
            web.setOnClickListener {
                prefs.edit().putBoolean("webfiles", !WebFiles.enabled(this)).apply()
                label()
                // cần cùng quyền truy cập tệp như FTP
                if (WebFiles.enabled(this)) FtpPanel.allowed(this)
            }
            label()
            parent.addView(web, parent.indexOfChild(ftp) + 1)
        }
        findViewById<Button>(R.id.btnScen).setOnClickListener { Scenarios.dialog(this) }
        findViewById<Button>(R.id.btnRecord).setOnClickListener { recordDialog() }
        findViewById<Button>(R.id.btnViewCamera).setOnClickListener {
            startActivity(Intent(this, CameraActivity::class.java))
        }
        findViewById<Button>(R.id.btnNtfy).setOnClickListener {
            val t = Notify.enable(this)
            if (Tunnel.status.startsWith("https://")) Notify.send(this, Tunnel.status)
            android.app.AlertDialog.Builder(this)
                .setTitle("Nhận link mới")
                .setMessage("Trên máy của bạn, mở và lưu trang này:\n\nhttps://ntfy.sh/$t\n\nAi biết địa chỉ này sẽ thấy link (vẫn cần mật khẩu), nên đừng chia sẻ.")
                .setPositiveButton("OK", null)
                .show()
        }
        findViewById<Button>(R.id.btnQr).setOnClickListener { qrDialog() }
        findViewById<Button>(R.id.btnClean).setOnClickListener { Cleaner.open(this) }
        if (auto) resumeServer()
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            stopService(Intent(this, CaptureService::class.java))
            findViewById<TextView>(R.id.textStatus).text = "Đã dừng"
        }
    }
}
