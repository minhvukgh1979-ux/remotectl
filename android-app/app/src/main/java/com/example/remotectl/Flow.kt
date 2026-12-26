package com.example.remotectl

import android.content.Context
import org.json.*
import java.util.Calendar

/** Kịch bản duy nhất: danh sách bước chạy lần lượt. Mỗi lúc chỉ một kịch bản được kích hoạt. */
object Flow {
    @Volatile private var app: Context? = null
    @Volatile private var run = 0 // tăng lên là bỏ lượt đang chạy
    @Volatile private var status = "Đang dừng"
    private var worker: Thread? = null

    private fun prefs() = app!!.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
    private fun url() = prefs().getString("rtsp", "").orEmpty()
    private fun list() = JSONArray(prefs().getString("flows", "[]"))
    private fun active() = prefs().getInt("flowOn", -1)

    @Synchronized fun start(c: Context) {
        app = c.applicationContext
        if (worker != null) return
        worker = Thread {
            while (true) {
                runCatching { cycle() }.onFailure { Logger.error("FLOW", it); status = "Lỗi: ${it.message}" }
                Thread.sleep(1000)
            }
        }.apply { isDaemon = true; start() }
    }

    private fun halt() {
        run++
        Sounds.hush(); Talk.stop(); Spots.stop()
    }

    @Synchronized fun action(c: Context, m: JSONObject): JSONObject {
        start(c)
        m.optJSONArray("save")?.let { halt(); prefs().edit().putString("flows", it.toString()).putInt("flowOn", -1).apply(); status = "Đã lưu, đang dừng" }
        if (m.has("run")) { halt(); prefs().edit().putInt("flowOn", m.optInt("run")).apply(); status = "Đang chuẩn bị" }
        if (m.optBoolean("stop")) { halt(); prefs().edit().putInt("flowOn", -1).apply(); status = "Đang dừng" }
        return JSONObject().put("type", "flow").put("list", list()).put("on", active()).put("status", status)
    }

    private fun inside(from: String, to: String): Boolean {
        if (from.isEmpty() || to.isEmpty() || from == to) return true
        val now = Calendar.getInstance().let { "%02d:%02d".format(it[Calendar.HOUR_OF_DAY], it[Calendar.MINUTE]) }
        return if (from < to) now >= from && now < to else now >= from || now < to
    }

    private fun pause(ms: Long, mine: Int) {
        var left = ms
        while (left > 0 && mine == run) { Thread.sleep(minOf(left, 200)); left -= 200 }
    }

    private fun cycle() {
        val mine = run
        val s = list().optJSONObject(active()) ?: return
        val name = s.optString("name")
        if (!inside(s.optString("from"), s.optString("to"))) { status = "$name: chờ đến ${s.optString("from")}"; return }
        val steps = s.optJSONArray("steps") ?: return
        for (i in 0 until steps.length()) {
            if (mine != run || !inside(s.optString("from"), s.optString("to"))) return
            val step = steps.getJSONObject(i)
            val type = step.optString("t")
            val v = step.optString("v")
            status = "▶ $name: bước ${i + 1}/${steps.length()}"
            when (type) {
                "left", "right", "up", "down" -> repeat((v.toIntOrNull() ?: 1).coerceIn(1, 40)) {
                    if (mine == run) { Ptz.move(url(), type, true) { e -> Logger.add("FLOW", e) }; pause(Ptz.stepMs + 800, mine) }
                }
                "spot" -> {
                    val spots = Spots.action(app!!, url(), JSONObject().put("op", "get")).getJSONArray("list")
                    val at = (0 until spots.length()).firstOrNull { spots.getJSONObject(it).optString("name") == v }
                    if (at == null) Logger.add("FLOW", "không có vị trí $v") else {
                        Spots.action(app!!, url(), JSONObject().put("op", "go").put("i", at))
                        var n = 0
                        do { pause(500, mine) } while (mine == run && ++n < 240 &&
                            Spots.action(app!!, url(), JSONObject().put("op", "get")).optInt("next", -1) >= 0)
                    }
                }
                "wait" -> pause((v.toLongOrNull() ?: 5).coerceIn(1, 3600) * 1000, mine)
                "say", "music", "file" -> {
                    Sounds.play(app!!, if (type == "file") JSONObject().put("file", v)
                        else JSONObject().put("say", if (type == "music") Sounds.MUSIC else v))
                    do { pause(300, mine) } while (mine == run && Sounds.playing)
                }
            }
        }
        if (mine != run) return
        if (s.optBoolean("loop", true)) pause(1000, mine) else {
            prefs().edit().putInt("flowOn", -1).apply()
            status = "✔ $name: đã chạy xong"
        }
    }
}
