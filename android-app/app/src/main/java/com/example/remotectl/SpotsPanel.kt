package com.example.remotectl

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import org.json.JSONObject

/** Bản đồ nhỏ và hàng nút vị trí trên màn hình Xem camera. */
class SpotsPanel(private val a: Activity, private val url: () -> String) : LinearLayout(a) {
    private var s = JSONObject()
    private var shown = ""
    private val chips = LinearLayout(a)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val map = object : View(a) {
        override fun onDraw(c: Canvas) {
            val list = s.optJSONArray("list") ?: return
            val d = resources.displayMetrics.density
            fun px(v: Int) = 24 * d + (width - 48 * d) * v / maxOf(1, s.optInt("w"))
            fun py(v: Int) = 14 * d + (height - 32 * d) * v / maxOf(1, s.optInt("h"))
            c.drawColor(Color.rgb(32, 36, 42))
            paint.textSize = 11 * d; paint.textAlign = Paint.Align.CENTER
            val blink = System.currentTimeMillis() / 500 % 2 == 0L
            for (i in 0 until list.length()) {
                val p = list.getJSONObject(i)
                val at = i == s.optInt("at")
                paint.color = if (at) Color.GREEN else if (i == s.optInt("next")) Color.YELLOW else Color.GRAY
                c.drawCircle(px(p.getInt("x")), py(p.getInt("y")), (if (at && blink) 9 else 6) * d, paint)
                c.drawText(p.getString("name"), px(p.getInt("x")), py(p.getInt("y")) + 17 * d, paint)
            }
            if (s.optBoolean("known")) { // vòng trắng: camera đang hướng về đây
                paint.style = Paint.Style.STROKE; paint.strokeWidth = 2 * d; paint.color = Color.WHITE
                c.drawCircle(px(s.optInt("x")), py(s.optInt("y")), 11 * d, paint)
                paint.style = Paint.Style.FILL
            }
        }
    }
    private val refresh = object : Runnable {
        override fun run() { send("get"); postDelayed(this, 500) }
    }

    init {
        orientation = VERTICAL
        addView(map, LayoutParams(-1, (90 * resources.displayMetrics.density).toInt()))
        addView(HorizontalScrollView(a).apply { addView(chips) })
    }

    private fun send(op: String, fill: JSONObject.() -> Unit = {}) {
        s = Spots.action(a, url(), JSONObject().put("op", op).apply(fill))
        val list = s.getJSONArray("list")
        val key = list.toString() + s.optBoolean("tour") + s.optString("msg")
        if (key != shown) { shown = key; build() }
        map.invalidate()
    }

    private fun chip(label: String, tap: () -> Unit) = Button(a).also {
        it.text = label; it.isAllCaps = false; it.setOnClickListener { tap() }; chips.addView(it)
    }

    private fun build() {
        chips.removeAllViews()
        val list = s.getJSONArray("list")
        for (i in 0 until list.length()) {
            val name = list.getJSONObject(i).getString("name")
            chip(name) { send("go") { put("i", i) } }.setOnLongClickListener {
                AlertDialog.Builder(a).setTitle("Xóa vị trí $name?")
                    .setPositiveButton("Xóa") { _, _ -> send("del") { put("i", i) } }.setNegativeButton("Giữ", null).show()
                true
            }
        }
        chip("＋ Lưu chỗ này") {
            val e = EditText(a).apply { hint = "Cửa chính, Tivi..." }
            AlertDialog.Builder(a).setTitle("Tên vị trí đang nhìn").setView(e)
                .setPositiveButton("Lưu") { _, _ -> send("add") { put("name", e.text.toString()) } }.show()
        }
        chip("Về gốc") { send("home") }
        chip("★ Về mặc định") { send("def") }
        chip("☆ Đặt mặc định") {
            AlertDialog.Builder(a).setTitle("Đặt hướng đang nhìn làm mặc định?")
                .setPositiveButton("Đặt") { _, _ -> send("setdef") }.setNegativeButton("Hủy", null).show()
        }
        if (list.length() > 0) chip("☰ Quản lý vị trí") { manage() }
        if (s.optBoolean("tour")) chip("⏹ Dừng tuần") { send("stop") }
        else chip("▶ Đi tuần") {
            val secs = intArrayOf(10, 20, 60, 300)
            AlertDialog.Builder(a).setTitle("Dừng ở mỗi vị trí")
                .setItems(secs.map { "$it giây" }.toTypedArray()) { _, k -> send("tour") { put("wait", secs[k]) } }.show()
        }
        chip(s.optString("msg").ifEmpty { "Bấm Về gốc trước khi lưu" }) {}
    }

    private fun manage() {
        val list = s.getJSONArray("list")
        val names = (0 until list.length()).map { list.getJSONObject(it).getString("name") }
        ListManager.show(a, "Vị trí (chạm tên để quay tới)", names, { i -> send("go") { put("i", i) } },
            { order -> send("arrange") { put("order", org.json.JSONArray(order)) } },
            listOf("Thứ tự đi tuần và số giây dừng" to { routeDialog() }))
    }

    private fun routeDialog() {
        val list = s.getJSONArray("list")
        val rows = LinearLayout(a).apply { orientation = VERTICAL; setPadding(32, 16, 32, 0) }
        fun number(value: Int) = EditText(a).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(value.toString())
        }
        val inputs = (0 until list.length()).map { i ->
            val p = list.getJSONObject(i)
            val order = number(p.optInt("ord"))
            val secs = number(p.optInt("sec", s.optInt("wait", 20)))
            val row = LinearLayout(a)
            row.addView(android.widget.TextView(a).apply { text = p.getString("name") + " - thứ" }, LayoutParams(0, -2, 1f))
            row.addView(order, LayoutParams(120, -2))
            row.addView(android.widget.TextView(a).apply { text = "giây" })
            row.addView(secs, LayoutParams(140, -2))
            rows.addView(row)
            order to secs
        }
        AlertDialog.Builder(a).setTitle("Lộ trình (thứ 0 = bỏ qua)")
            .setView(android.widget.ScrollView(a).apply { addView(rows) })
            .setPositiveButton("Lưu") { _, _ ->
                inputs.forEachIndexed { i, (order, secs) ->
                    send("set") {
                        put("i", i)
                        put("ord", order.text.toString().toIntOrNull() ?: 0)
                        put("sec", secs.text.toString().toIntOrNull() ?: 20)
                    }
                }
            }.setNegativeButton("Hủy", null).show()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(refresh) }
    override fun onDetachedFromWindow() { removeCallbacks(refresh); super.onDetachedFromWindow() }
}
