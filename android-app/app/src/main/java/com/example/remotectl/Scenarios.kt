package com.example.remotectl

import android.app.AlertDialog
import android.content.Context
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** Kịch bản ghi theo giờ. sel = -1 là tự động theo giờ, còn lại là ép dùng một kịch bản. */
object Scenarios {
    val MINUTES = listOf(2, 5, 10, 30)
    val WAITS = listOf(10, 30, 60, 120, 300, 600)
    private fun pattern(name: String, wait: Int, steps: String) =
        JSONObject().put("name", name).put("wait", wait).put("steps", steps)
    const val MAX_STEPS = 400

    /**
     * Quét zíc zắc cả vùng. across: số nấc từ hết trái sang hết phải, down: số nấc từ hết trên xuống hết dưới.
     * Đầu mỗi lượt đẩy về góc trên bên trái; camera tự chặn ở cuối hành trình nên lỡ dư nấc cũng không sao.
     */
    fun sweep(across: Int, down: Int): String {
        val w = across.coerceIn(1, 40)
        val h = down.coerceIn(0, 18)
        val s = StringBuilder("←".repeat(w)).append("↑".repeat(h))
        var moved = 0
        var right = true
        while (true) {
            s.append((if (right) "→" else "←").repeat(w))
            if (moved >= h) break
            val n = minOf(3, h - moved) // mỗi tầng cách nhau 3 nấc
            s.append("↓".repeat(n))
            moved += n
            right = !right
        }
        return s.toString()
    }

    private fun samples() = JSONArray().put(pattern("Quét ngang", 30, "←←→→→→←←"))
        .put(pattern("Quét dọc", 60, "↑↓↓↑"))
    /** Kho mẫu để tạo mẫu xoay mới. Mẫu nào đi hết một lượt cũng trở về hướng ban đầu. */
    fun templates() = samples()
        .put(pattern("Quét toàn vùng", 10, sweep(16, 6)))
        .put(pattern("Quét bốn phía", 30, "←←↑→→→→↓←←"))
        .put(pattern("Nhìn hai bên", 120, "←←←→→→→→→←←←"))
        .put(pattern("Mẫu trống", 30, ""))

    fun move(c: Context): JSONObject? {
        val i = active(c)?.optInt("move", -1) ?: -1
        return load(c).getJSONArray("moves").optJSONObject(i)
    }
    private fun prefs(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
    private fun item(name: String, from: String, to: String, min: Int = 10, rec: Boolean = true, move: Int = -1) =
        JSONObject().put("name", name).put("from", from).put("to", to).put("min", min).put("rec", rec).put("move", move)

    fun load(c: Context): JSONObject = prefs(c).getString("scen", null)
        ?.let { runCatching { JSONObject(it) }.getOrNull() }
        ?.also { if (!it.has("moves")) it.put("moves", samples()) }
        ?: JSONObject().put("sel", -1).put("moves", samples()).put("list", JSONArray()
            .put(item("Ban ngày", "06:00", "18:00", 10)).put(item("Ban đêm", "18:00", "06:00", 5)))

    private fun time(s: String) = Regex("([01]?\\d|2[0-3]):([0-5]\\d)").matchEntire(s.trim())
        ?.destructured?.let { (h, m) -> "%02d:%02d".format(h.toInt(), m.toInt()) }

    /** Lọc dữ liệu sai rồi mới lưu. */
    fun save(c: Context, o: JSONObject) {
        val input = o.optJSONArray("list") ?: return
        val moves = JSONArray()
        val source = o.optJSONArray("moves") ?: samples()
        for (i in 0 until minOf(source.length(), 10)) {
            val m = source.optJSONObject(i) ?: continue
            val wait = m.optInt("wait", 30)
            moves.put(pattern(m.optString("name").take(30).ifBlank { "Mẫu ${i + 1}" },
                if (wait in WAITS) wait else 30, m.optString("steps").filter { it in "←→↑↓" }.take(MAX_STEPS)))
        }
        val list = JSONArray()
        for (i in 0 until minOf(input.length(), 10)) {
            val s = input.optJSONObject(i) ?: continue
            val min = s.optInt("min", 10)
            list.put(item(s.optString("name").take(30).ifBlank { "Kịch bản ${i + 1}" },
                time(s.optString("from")) ?: "00:00", time(s.optString("to")) ?: "00:00",
                if (min in MINUTES) min else 10, s.optBoolean("rec", true), s.optInt("move", -1).let { if (it in 0 until moves.length()) it else -1 }))
        }
        val sel = o.optInt("sel", -1).let { if (it in 0 until list.length()) it else -1 }
        prefs(c).edit().putString("scen", JSONObject().put("sel", sel).put("list", list).put("moves", moves).toString()).commit()
        cached = 0
    }

    private var cached = 0L
    private var value: JSONObject? = null

    /** Kịch bản đang áp dụng, null nếu giờ này không có kịch bản nào. */
    @Synchronized fun active(c: Context): JSONObject? {
        if (System.currentTimeMillis() - cached < 1000) return value
        cached = System.currentTimeMillis()
        val o = load(c)
        val list = o.getJSONArray("list")
        val now = Calendar.getInstance().let { "%02d:%02d".format(it[Calendar.HOUR_OF_DAY], it[Calendar.MINUTE]) }
        value = if (o.optInt("sel", -1) >= 0) list.optJSONObject(o.optInt("sel"))
        else (0 until list.length()).map { list.getJSONObject(it) }.firstOrNull {
            val a = it.getString("from")
            val b = it.getString("to")
            if (a < b) now >= a && now < b else now >= a || now < b // qua nửa đêm
        }
        return value
    }

    private fun describe(s: JSONObject) = "${s.getString("name")}: ${s.getString("from")}–${s.getString("to")}, " +
        if (s.getBoolean("rec")) "đoạn ${s.getInt("min")} phút" else "không ghi"

    private fun removeMove(c: Context, index: Int) {
        val o = load(c)
        o.getJSONArray("moves").remove(index)
        val list = o.getJSONArray("list")
        for (i in 0 until list.length()) list.getJSONObject(i).also {
            val move = it.optInt("move", -1)
            if (move == index) it.put("move", -1) else if (move > index) it.put("move", move - 1)
        }
        save(c, o)
    }

    private fun addMove(c: Context) {
        val all = templates()
        val names = Array(all.length()) { all.getJSONObject(it).getString("name") } + "Quét toàn vùng (tự nhập số nấc)"
        AlertDialog.Builder(c).setTitle("Lấy mẫu xoay").setItems(names) { _, i ->
            if (i == all.length()) askSweep(c)
            else editMove(c, load(c).getJSONArray("moves").length(), all.getJSONObject(i))
        }.setNegativeButton("Hủy", null).show()
    }

    private fun askSweep(c: Context) {
        val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 16, 48, 0) }
        fun field(label: String, value: String) = EditText(c).apply {
            box.addView(TextView(c).apply { text = label })
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(value)
            box.addView(this)
        }
        val across = field("Số nấc từ hết trái sang hết phải", "16")
        val down = field("Số nấc từ hết trên xuống hết dưới", "6")
        AlertDialog.Builder(c).setTitle("Quét toàn vùng").setView(box)
            .setPositiveButton("Tạo") { _, _ ->
                editMove(c, load(c).getJSONArray("moves").length(), pattern("Quét toàn vùng", 10,
                    sweep(across.text.toString().toIntOrNull() ?: 16, down.text.toString().toIntOrNull() ?: 6)))
            }
            .setNegativeButton("Hủy", null).show()
    }

    fun dialog(c: Context) {
        AlertDialog.Builder(c).setTitle("Kịch bản").setItems(arrayOf("Kịch bản ghi theo giờ", "Mẫu tự xoay camera")) { _, i ->
            if (i == 0) scenList(c) else moveList(c)
        }.setNegativeButton("Đóng", null).show()
    }

    private fun scenList(c: Context) {
        val o = load(c)
        val list = o.getJSONArray("list")
        val sel = o.optInt("sel", -1)
        val names = (0 until list.length()).map { (if (sel == it) "✔ " else "") + describe(list.getJSONObject(it)) }
        ListManager.show(c, "Kịch bản ghi", names, { i -> edit(c, i, list.getJSONObject(i)) }, { order ->
            val next = JSONArray()
            order.forEach { next.put(list.getJSONObject(it)) }
            save(c, o.put("list", next).put("sel", order.indexOf(sel)))
            scenList(c)
        }, listOf(
            "+ Thêm kịch bản" to { edit(c, list.length(), item("Kịch bản mới", "00:00", "00:00")) },
            (if (sel < 0) "✔ " else "") + "Tự động theo giờ" to { save(c, o.put("sel", -1)); scenList(c) }))
    }

    private fun moveList(c: Context) {
        val o = load(c)
        val moves = o.getJSONArray("moves")
        val names = (0 until moves.length()).map { moves.getJSONObject(it).getString("name") }
        ListManager.show(c, "Mẫu tự xoay", names, { i -> editMove(c, i, moves.getJSONObject(i)) }, { order ->
            val next = JSONArray()
            order.forEach { next.put(moves.getJSONObject(it)) }
            val list = o.getJSONArray("list")
            for (i in 0 until list.length()) list.getJSONObject(i).let { it.put("move", order.indexOf(it.optInt("move", -1))) }
            save(c, o.put("moves", next))
            moveList(c)
        }, listOf("+ Thêm mẫu xoay" to { addMove(c) }))
    }

    private fun edit(c: Context, index: Int, s: JSONObject) {
        val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 16, 48, 0) }
        fun field(label: String, value: String) = EditText(c).apply {
            box.addView(TextView(c).apply { text = label })
            setText(value)
            box.addView(this)
        }
        val name = field("Tên", s.getString("name"))
        val from = field("Từ giờ (ví dụ 06:00)", s.getString("from"))
        val to = field("Đến giờ (trùng giờ đầu là cả ngày)", s.getString("to"))
        val min = Spinner(c)
        min.adapter = ArrayAdapter(c, android.R.layout.simple_spinner_dropdown_item, MINUTES.map { "Mỗi đoạn $it phút" })
        min.setSelection(MINUTES.indexOf(s.getInt("min")).coerceAtLeast(0))
        box.addView(min)
        val rec = CheckBox(c).apply { text = "Ghi trong khung giờ này"; isChecked = s.getBoolean("rec") }
        box.addView(rec)
        val moves = load(c).getJSONArray("moves")
        val turn = Spinner(c)
        turn.adapter = ArrayAdapter(c, android.R.layout.simple_spinner_dropdown_item, listOf("Không tự xoay") +
            (0 until moves.length()).map { "Xoay: " + moves.getJSONObject(it).getString("name") })
        turn.setSelection(s.optInt("move", -1) + 1)
        box.addView(turn)
        fun store(select: Boolean, delete: Boolean) {
            val o = load(c)
            val list = o.getJSONArray("list")
            if (delete) { list.remove(index); o.put("sel", -1) }
            else list.put(index, item(name.text.toString(), from.text.toString(), to.text.toString(),
                MINUTES[min.selectedItemPosition], rec.isChecked, turn.selectedItemPosition - 1))
            if (select) o.put("sel", index)
            save(c, o)
            scenList(c)
        }
        AlertDialog.Builder(c).setTitle("Sửa kịch bản").setView(ScrollView(c).apply { addView(box) })
            .setPositiveButton("Lưu") { _, _ -> store(false, false) }
            .setNeutralButton("Lưu và dùng") { _, _ -> store(true, false) }
            .setNegativeButton("Xóa") { _, _ -> if (index < load(c).getJSONArray("list").length()) store(false, true) }
            .show()
    }

    private fun editMove(c: Context, index: Int, m: JSONObject) {
        val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 16, 48, 0) }
        val name = EditText(c).apply { setText(m.getString("name")); box.addView(this) }
        val wait = Spinner(c)
        wait.adapter = ArrayAdapter(c, android.R.layout.simple_spinner_dropdown_item, WAITS.map { "Mỗi bước cách $it giây" })
        wait.setSelection(WAITS.indexOf(m.getInt("wait")).coerceAtLeast(0))
        box.addView(wait)
        val steps = TextView(c).apply { text = m.getString("steps"); textSize = 24f; box.addView(this) }
        val row = LinearLayout(c)
        for (a in listOf("←", "↑", "↓", "→", "⌫")) row.addView(Button(c).apply {
            text = a
            setOnClickListener { steps.text = if (a == "⌫") steps.text.dropLast(1) else "${steps.text}$a" }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(row)
        val trial = LinearLayout(c)
        val note = { s: String -> Toast.makeText(c, s, Toast.LENGTH_SHORT).show() }
        val url = prefs(c).getString("rtsp", "").orEmpty()
        for ((label, action) in listOf<Pair<String, () -> Unit>>(
            "▶ Chạy thử" to { Patrol.test(url, steps.text.toString(), note) },
            "⏹ Dừng thử" to { Patrol.stopTest() }
        )) trial.addView(Button(c).apply { text = label; setOnClickListener { action() } },
            LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(trial)
        AlertDialog.Builder(c).setTitle("Mẫu tự xoay").setView(ScrollView(c).apply { addView(box) })
            .setPositiveButton("Lưu") { _, _ ->
                val o = load(c)
                o.getJSONArray("moves").put(index, pattern(name.text.toString(),
                    WAITS[wait.selectedItemPosition], steps.text.toString()))
                save(c, o)
                moveList(c)
            }
            .setNeutralButton("Xóa mẫu") { _, _ ->
                if (index < load(c).getJSONArray("moves").length()) removeMove(c, index)
                moveList(c)
            }
            .setNegativeButton("Hủy", null)
            .setOnDismissListener { Patrol.stopTest() }
            .show()
    }
}
