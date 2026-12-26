package com.example.remotectl

import android.content.Context
import android.view.View
import android.widget.*
import org.json.JSONObject

/** Khối thu gọn/mở rộng và tab, app nhớ lựa chọn. */
object Fold {
    private fun prefs(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)

    /** Con đầu tiên của khối là tiêu đề; bấm vào để ẩn hoặc hiện phần còn lại. */
    fun attach(card: LinearLayout, key: String, open: Boolean = true) {
        val c = card.context
        val head = card.getChildAt(0) as TextView
        val title = head.text.toString()
        val shown = HashMap<View, Int>()
        var on = prefs(c).getBoolean("fold:$key", open)
        fun apply() {
            head.text = (if (on) "▾ " else "▸ ") + title
            for (i in 1 until card.childCount) card.getChildAt(i).let {
                if (!on) { shown.getOrPut(it) { it.visibility }; it.visibility = View.GONE }
                else shown.remove(it)?.let { v -> it.visibility = v }
            }
        }
        head.setPadding(8, 20, 8, 20)
        head.setOnClickListener { on = !on; prefs(c).edit().putBoolean("fold:$key", on).apply(); apply() }
        card.post { apply() }
    }

    fun section(parent: LinearLayout, title: String, key: String, open: Boolean = false): LinearLayout {
        val c = parent.context
        val card = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(12, 4, 12, 8) }
        card.addView(TextView(c).apply { text = title; textSize = 18f; setTypeface(typeface, android.graphics.Typeface.BOLD) })
        card.setBackgroundResource(R.drawable.card)
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(8, 6, 8, 6) })
        attach(card, key, open)
        return card
    }

    /** Hai tab như trên web: thẻ Camera là con thứ nhất, thẻ Điều khiển máy là con thứ hai. */
    fun tabs(root: LinearLayout) {
        val c = root.context
        val camera = root.getChildAt(0) as LinearLayout
        val control = root.getChildAt(1) as LinearLayout
        attach(camera, "main-camera")
        attach(control, "main-control")
        val bar = LinearLayout(c)
        val buttons = listOf("📱 Điều khiển máy", "📷 Camera").map { Button(c).apply { text = it; isAllCaps = false } }
        fun pick(i: Int) {
            prefs(c).edit().putInt("tab", i).apply()
            control.visibility = if (i == 0) View.VISIBLE else View.GONE
            camera.visibility = if (i == 1) View.VISIBLE else View.GONE
            buttons.forEachIndexed { n, b -> b.alpha = if (n == i) 1f else 0.5f }
        }
        buttons.forEachIndexed { i, b -> b.setOnClickListener { pick(i) }; bar.addView(b, LinearLayout.LayoutParams(0, -2, 1f)) }
        root.addView(bar, 0)
        pick(prefs(c).getInt("tab", 0))
    }

    /** Chạy và dừng kịch bản ngay trên app (soạn kịch bản ở trang web). */
    fun flows(box: LinearLayout) {
        val c = box.context
        val status = TextView(c).apply { textSize = 16f }
        val list = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(c).apply { addView(list) }
        fun button(label: String, action: () -> Unit) = Button(c).apply { text = label; isAllCaps = false; setOnClickListener { action() } }
        var drawn = ""
        fun refresh(command: JSONObject = JSONObject()) {
            val o = Flow.action(c, command)
            val items = o.getJSONArray("list")
            status.text = o.getString("status")
            if (items.toString() == drawn) return
            drawn = items.toString()
            list.removeAllViews()
            for (i in 0 until items.length()) list.addView(button("▶ " + items.getJSONObject(i).optString("name")) { refresh(JSONObject().put("run", i)) })
            if (items.length() == 0) status.text = "Chưa có kịch bản, tạo trên trang web"
            val row = (48 * c.resources.displayMetrics.density).toInt()
            scroll.layoutParams = scroll.layoutParams.apply { height = minOf(items.length(), 3) * row }
        }
        box.addView(status)
        box.addView(scroll, LinearLayout.LayoutParams(-1, 0))
        box.addView(button("⏹ Dừng kịch bản") { refresh(JSONObject().put("stop", true)) })
        val tick = object : Runnable {
            override fun run() { if (box.isAttachedToWindow) { refresh(); box.postDelayed(this, 1000) } }
        }
        box.post(tick)
    }
}
