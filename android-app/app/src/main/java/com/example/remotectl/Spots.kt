package com.example.remotectl

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

/** Vị trí đặt tên và đi tuần. Camera không báo góc xoay nên app tự đếm nấc tính từ góc trên trái. */
object Spots {
    private val main = Handler(Looper.getMainLooper())
    private var w = 32
    private var h = 14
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

    private var file: java.io.File? = null
    private var cx = 0 // đếm nấc thật, không bị chặn theo tầm quay đã đặt
    private var cy = 0
    private var gap = 200 // nghỉ giữa hai nấc liên tiếp (ms)
    private var doneAt = 0L

    /** Nhật ký di chuyển riêng, quá 400 KB thì bỏ nửa cũ. */
    @Synchronized fun log(line: String) {
        Logger.add("SPOT", line) // để cùng hiện trong "Tải log" trên web, dễ dò lỗi
        val f = file ?: return
        runCatching {
            if (f.length() > 400_000) f.writeText(f.readText().takeLast(200_000))
            val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
            f.appendText("$time $line\n")
        }
    }

    private fun load(c: Context) {
        file = java.io.File(c.filesDir, "moves.log")
        val p = prefs(c)
        spots = JSONArray(p.getString("spots", "[]"))
        gap = p.getInt("gapMs", 200)
        Ptz.stepMs = p.getInt("stepMs", 400).toLong()
        w = maxOf(32, p.getInt("spotW", 32)); h = maxOf(14, p.getInt("spotH", 14)); wait = p.getInt("spotWait", 20)
    }

    private fun save(c: Context) = prefs(c).edit().putString("spots", spots.toString())
        .putInt("spotW", w).putInt("spotH", h).putInt("spotWait", wait).apply()

    /** Lộ trình: các chỗ có số thứ tự; chưa đặt số nào thì đi hết theo thứ tự đã lưu. */
    private fun route(): List<JSONObject> {
        val all = (0 until spots.length()).map { spots.getJSONObject(it) }
        val chosen = all.filter { it.optInt("ord") > 0 }.sortedBy { it.optInt("ord") }
        return chosen.ifEmpty { all }
    }

    /** Dùng chung cho app và web: op = get, home, add, del, go, tour, range, stop. */
    @Synchronized fun action(c: Context, address: String, m: JSONObject): JSONObject {
        app = c.applicationContext
        load(c)
        url = address
        val i = m.optInt("i", -1)
        val op = m.optString("op")
        if (op != "get" && op != "log") log("LỆNH $op ${m.optString("name")} i=$i vị trí ($x,$y) đã biết gốc=$known")
        when (op) {
            "step" -> {
                stop()
                Ptz.stepMs = m.optInt("ms", 400).coerceIn(200, 1500).toLong()
                prefs(c).edit().putInt("stepMs", Ptz.stepMs.toInt()).apply()
                known = false
                msg = "Đã đổi độ dài nấc: đo lại tầm quay và lưu lại các vị trí"
            }
            "gap" -> {
                gap = m.optInt("ms", 200).coerceIn(0, 2000)
                prefs(c).edit().putInt("gapMs", gap).apply()
                msg = "Nghỉ giữa hai nấc: $gap ms"
            }
            "arrange" -> m.optJSONArray("order")?.let { order ->
                stop()
                val next = JSONArray()
                var n = 0
                for (k in 0 until order.length()) spots.optJSONObject(order.optInt(k))?.let {
                    if (it.optInt("ord") > 0) it.put("ord", ++n) // lộ trình đánh số lại theo thứ tự mới
                    next.put(it)
                }
                spots = next; save(c); msg = "Đã sắp xếp lại"
            }
            "count0" -> { stop(); cx = 0; cy = 0; msg = "Bắt đầu đếm: bấm mũi tên tới hết tầm" }
            "probe" -> { Ptz.probe(url) { log(it) }; msg = "Đang hỏi camera, chờ 5 giây rồi tải nhật ký" }
            "home" -> { stop(); home(); run() }
            "add" -> {
                val name = m.optString("name").trim().take(20)
                if (!known || homing > 0) msg = "Bấm Về gốc và chờ xong rồi mới lưu"
                else if (name.isNotEmpty() && spots.length() < 10) {
                    spots.put(JSONObject().put("name", name).put("x", x).put("y", y)); save(c)
                    val picture = Match.thumb(System.currentTimeMillis() - 3000)
                    val edit = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE).edit()
                    if (picture == null) edit.remove("spotImg:$name") else edit.putString("spotImg:$name", Match.encode(picture))
                    edit.apply()
                    msg = if (picture == null) "Đã lưu $name (chưa có ảnh mẫu: mở tab Camera rồi lưu lại)" else "Đã lưu $name kèm ảnh mẫu"
                }
            }
            "del" -> if (i in 0 until spots.length()) {
                stop(); spots.remove(i); save(c)
                msg = if (spots.length() == 0) "Danh sách trống" else "Đã xóa"
            }
            "go" -> spots.optJSONObject(i)?.let {
                stop(); target = it
                if (!known) home()
                msg = "Đang tới " + it.getString("name"); run()
            }
            "set" -> spots.optJSONObject(i)?.let {
                stop()
                it.put("ord", m.optInt("ord", it.optInt("ord")).coerceIn(0, 10))
                it.put("sec", m.optInt("sec", it.optInt("sec", wait)).coerceIn(5, 86400))
                save(c); msg = "Đã lưu lộ trình"
            }
            "setdef" -> if (!known || homing > 0) msg = "Bấm Về gốc và chờ xong rồi mới đặt" else {
                prefs(c).edit().putString("spotDef", JSONObject().put("name", "vị trí mặc định")
                    .put("x", x).put("y", y).toString()).apply()
                msg = "Đã đặt chỗ này làm mặc định"
            }
            "def" -> {
                val d = prefs(c).getString("spotDef", null)
                if (d == null) msg = "Chưa đặt vị trí mặc định" else {
                    stop(); target = JSONObject(d)
                    if (!known) home()
                    msg = "Đang về vị trí mặc định"; run()
                }
            }
            "tour" -> if (route().size < 2) msg = "Lộ trình cần ít nhất 2 vị trí" else {
                stop(); wait = m.optInt("wait", wait).coerceIn(5, 86400); save(c)
                tour = true; turn = 0; home(); target = route()[0]; msg = "Đang đi tuần"; run()
            }
            "range" -> { stop(); w = m.optInt("w", w).coerceIn(1, 40); h = m.optInt("h", h).coerceIn(1, 18); known = false; save(c) }
            "stop" -> stop()
        }
        val out = state()
        if (op == "log") out.put("log", runCatching { file?.readText() }.getOrNull().orEmpty())
        return out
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
        if (next < 0 && tour && spots.length() > 0) route().let { r -> next = find(r[(turn + 1) % r.size]) }
        return JSONObject().put("type", "spots").put("list", spots).put("w", w).put("h", h).put("x", x).put("y", y)
            .put("ms", Ptz.stepMs).put("gap", gap).put("cx", cx).put("cy", cy).put("known", known).put("at", at).put("next", next).put("tour", tour).put("wait", wait).put("msg", msg)
    }

    private fun home() {
        known = false; homing = w + h + 4
        log("VỀ GỐC: ${w + 2} nấc trái rồi ${h + 2} nấc lên")
    }

    @Synchronized fun stop() {
        resetAlign()
        if (tour || target != null || homing > 0) msg = "Đã dừng"
        tour = false; target = null; homing = 0; busy = false
        main.removeCallbacks(tick)
    }

    private var app: Context? = null
    private var nudges = 0
    private var waitFrom = 0L
    private var previous: Match.Result? = null
    private var lastAxis = ""
    private var flipX = 1
    private var flipY = 1

    private fun resetAlign() { nudges = 0; misses = 0; waitFrom = 0; previous = null; lastAxis = "" }

    /** Đếm nấc đã tới gần đúng; so với ảnh mẫu và nhích thêm. Trả true khi xong. */
    private var misses = 0

    private fun align(t: JSONObject): Boolean {
        val saved = app?.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
            ?.getString("spotImg:" + t.optString("name"), null) ?: return true
        val now = System.currentTimeMillis()
        if (waitFrom == 0L) waitFrom = now
        // luồng RTSP có thể trễ vài giây so với lúc camera thật đã đứng yên: chờ lâu hơn ở lần đầu,
        // sau mỗi lần so sai thì chờ thêm rồi thử lại, để không dùng nhầm hình còn cũ
        val margin = 2000L + misses * 1500L
        val picture = Match.thumb(maxOf(doneAt, waitFrom) + margin)
        if (picture == null) {
            if (now - waitFrom < 9000) return false
            log("SO HÌNH: không có hình camera, giữ theo số nấc (mở tab Camera hoặc bật phát hiện)")
            return true
        }
        val r = Match.compare(picture, Match.decode(saved))
        log("SO HÌNH: lệch ngang ${r.dx}, dọc ${r.dy}, sai số ${r.error.toInt()}, lần $nudges, thử $misses")
        if (r.error > 24) {
            // có thể hình vừa lấy còn cũ (camera thật đã tới nhưng luồng video chưa kịp); thử thêm vài lần
            // trước khi bỏ cuộc, mỗi lần chờ thêm để chắc hình đã mới
            if (++misses <= 3) { waitFrom = now; return false }
            msg = "Hình không khớp mẫu, giữ theo số nấc"; return true
        }
        misses = 0
        // nhích xong mà lệch nhiều hơn nghĩa là chiều bị ngược
        previous?.let {
            if (lastAxis == "x" && Math.abs(r.dx) > Math.abs(it.dx) + 2) flipX = -flipX
            if (lastAxis == "y" && Math.abs(r.dy) > Math.abs(it.dy) + 2) flipY = -flipY
        }
        val dir = when {
            Math.abs(r.dx) > 6 -> if (r.dx * flipX > 0) "left" else "right"
            Math.abs(r.dy) > 5 -> if (r.dy * flipY > 0) "up" else "down"
            else -> return true
        }
        if (++nudges > 8) return true
        previous = r
        lastAxis = if (dir == "left" || dir == "right") "x" else "y"
        waitFrom = 0
        step(dir)
        return false
    }

    private fun run() { main.removeCallbacks(tick); main.post(tick) }

    /** Ptz gọi sau mỗi nấc camera đã nhận, kể cả bấm tay và mẫu xoay. */
    @Synchronized fun moved(dir: String, info: String) {
        busy = false
        doneAt = System.currentTimeMillis()
        when (dir) { "left" -> cx--; "right" -> cx++; "up" -> cy--; "down" -> cy++ }
        log("NẤC $dir $info trước ($x,$y) gốc=$known, đếm ngang $cx dọc $cy")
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
            if (!busy && System.currentTimeMillis() - doneAt >= gap) {
                if (homing > 0) {
                    step(if (homing > h + 2) "left" else "up")
                    if (--homing == 0) { x = 0; y = 0; known = true }
                } else if (t != null) {
                    val tx = minOf(w, t.getInt("x"))
                    val ty = minOf(h, t.getInt("y"))
                    if (x != tx) step(if (tx > x) "right" else "left")
                    else if (y != ty) step(if (ty > y) "down" else "up")
                    else if (align(t)) {
                        x = tx; y = ty // đã khớp hình: chỗ này là mốc đúng
                        resetAlign()
                        msg = "Đang xem " + t.getString("name")
                        target = null
                        until = System.currentTimeMillis() + t.optInt("sec", wait) * 1000L
                    }
                } else if (tour && System.currentTimeMillis() >= until) {
                    val r = route()
                    turn = (turn + 1) % r.size
                    if (turn == 0) home() // mỗi vòng chỉnh lại gốc cho khỏi lệch dần
                    target = r[turn]
                    msg = "Đang tới " + r[turn].getString("name")
                }
            }
            main.postDelayed(this, 50)
            Unit
        }
    }
}
