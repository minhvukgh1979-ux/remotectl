package com.example.remotectl

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

/** Vị trí đặt tên và đi tuần. Camera không báo góc xoay nên app tự đếm nấc tính từ góc trên trái. */
object Spots {
    private val main = Handler(Looper.getMainLooper())
    private var w = 16
    private var h = 6
    private var x = 0
    private var y = 0
    private var known = false
    private var homing = 0
    private var target: JSONObject? = null
    private var tour = false
    private var turn = 0
    private var until = 0L
    private var busy = false
    private var url = ""
    private var msg = ""
    private var spots = JSONArray()
    private var wait = 20

    private fun prefs(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)

    private fun load(c: Context) {
        val p = prefs(c)
        spots = JSONArray(p.getString("spots", "[]"))
        w = p.getInt("spotW", 16); h = p.getInt("spotH", 6); wait = p.getInt("spotWait", 20)
    }

    private fun save(c: Context) = prefs(c).edit().putString("spots", spots.toString())
        .putInt("spotW", w).putInt("spotH", h).putInt("spotWait", wait).apply()

    /** Dùng chung cho app và web: op = get, home, add, del, go, tour, range, stop. */
    @Synchronized fun action(c: Context, address: String, m: JSONObject): JSONObject {
        load(c)
        url = address
        val i = m.optInt("i", -1)
        when (m.optString("op")) {
            "home" -> { stop(); home(); run() }
            "add" -> {
                val name = m.optString("name").trim().take(20)
                if (!known || homing > 0) msg = "Bấm Về gốc và chờ xong rồi mới lưu"
                else if (name.isNotEmpty() && spots.length() < 10) {
                    spots.put(JSONObject().put("name", name).put("x", x).put("y", y)); save(c); msg = "Đã lưu $name"
                }
            }
            "del" -> if (i in 0 until spots.length()) { stop(); spots.remove(i); save(c) }
            "go" -> spots.optJSONObject(i)?.let {
                stop(); target = it
                if (!known) home()
                msg = "Đang tới " + it.getString("name"); run()
            }
            "tour" -> if (spots.length() < 2) msg = "Cần lưu ít nhất 2 vị trí" else {
                stop(); wait = m.optInt("wait", wait).coerceIn(5, 600); save(c)
                tour = true; turn = 0; home(); target = spots.getJSONObject(0); msg = "Đang đi tuần"; run()
            }
            "range" -> { stop(); w = m.optInt("w", w).coerceIn(1, 40); h = m.optInt("h", h).coerceIn(1, 18); known = false; save(c) }
            "stop" -> stop()
        }
        return state()
    }

    private fun state(): JSONObject {
        fun find(t: JSONObject?) = (0 until spots.length()).firstOrNull {
            val s = spots.getJSONObject(it)
            t != null && s.getInt("x") == t.getInt("x") && s.getInt("y") == t.getInt("y") && s.getString("name") == t.getString("name")
        } ?: -1
        val at = (0 until spots.length()).firstOrNull {
            known && homing == 0 && spots.getJSONObject(it).getInt("x") == x && spots.getJSONObject(it).getInt("y") == y
        } ?: -1
        var next = find(target)
        if (next < 0 && tour && spots.length() > 0) next = (turn + 1) % spots.length()
        return JSONObject().put("type", "spots").put("list", spots).put("w", w).put("h", h).put("x", x).put("y", y)
            .put("known", known).put("at", at).put("next", next).put("tour", tour).put("wait", wait).put("msg", msg)
    }

    private fun home() { known = false; homing = w + h + 4 }

    @Synchronized fun stop() {
        if (tour || target != null || homing > 0) msg = "Đã dừng"
        tour = false; target = null; homing = 0; busy = false
        main.removeCallbacks(tick)
    }

    private fun run() { main.removeCallbacks(tick); main.post(tick) }

    /** Ptz gọi sau mỗi nấc camera đã nhận, kể cả bấm tay và mẫu xoay. */
    @Synchronized fun moved(dir: String) {
        busy = false
        if (!known) return
        when (dir) {
            "left" -> x = maxOf(0, x - 1)
            "right" -> x = minOf(w, x + 1)
            "up" -> y = maxOf(0, y - 1)
            "down" -> y = minOf(h, y + 1)
        }
    }

    private fun step(dir: String) {
        busy = true
        Ptz.move(url, dir, true) { error -> synchronized(this) { stop(); known = false; msg = error } }
    }

    private val tick = object : Runnable {
        override fun run() = synchronized(Spots) {
            if (!tour && target == null && homing == 0) return@synchronized
            Ptz.manualAt = System.currentTimeMillis() // mẫu xoay và xoay theo người tạm nghỉ
            val t = target
            if (!busy) {
                if (homing > 0) {
                    step(if (homing > h + 2) "left" else "up")
                    if (--homing == 0) { x = 0; y = 0; known = true }
                } else if (t != null) {
                    val tx = minOf(w, t.getInt("x"))
                    val ty = minOf(h, t.getInt("y"))
                    if (x != tx) step(if (tx > x) "right" else "left")
                    else if (y != ty) step(if (ty > y) "down" else "up")
                    else {
                        msg = "Đang xem " + t.getString("name")
                        target = null
                        until = System.currentTimeMillis() + wait * 1000L
                    }
                } else if (tour && System.currentTimeMillis() >= until) {
                    turn = (turn + 1) % spots.length()
                    if (turn == 0) home() // mỗi vòng chỉnh lại gốc cho khỏi lệch dần
                    target = spots.getJSONObject(turn)
                    msg = "Đang tới " + spots.getJSONObject(turn).getString("name")
                }
            }
            main.postDelayed(this, 1500)
            Unit
        }
    }
}
