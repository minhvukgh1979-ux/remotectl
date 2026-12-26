package com.example.remotectl

import android.app.AlertDialog
import android.content.Context
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Danh sách đánh số, có ô tick, đổi thứ tự và xóa, dùng chung cho cả app. */
object ListManager {
    /** apply nhận các chỉ số cũ theo thứ tự mới; chỉ số vắng mặt là bị xóa. */
    fun show(c: Context, title: String, labels: List<String>, open: (Int) -> Unit, apply: (List<Int>) -> Unit,
             extra: List<Pair<String, () -> Unit>> = emptyList(), sortable: Boolean = true) {
        lateinit var dialog: AlertDialog
        val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 0) }
        fun button(parent: LinearLayout, label: String, weight: Float, action: () -> Unit) =
            parent.addView(Button(c).apply { text = label; setOnClickListener { action() } },
                LinearLayout.LayoutParams(if (weight > 0) 0 else 110, -2, weight))
        fun done(order: List<Int>) { dialog.dismiss(); apply(order) }
        for ((label, action) in extra) button(root, label, 1f) { dialog.dismiss(); action() }
        for (i in 0 until root.childCount) root.getChildAt(i).layoutParams = LinearLayout.LayoutParams(-1, -2)
        val ticks = mutableListOf<CheckBox>()
        val tools = LinearLayout(c)
        button(tools, "Chọn tất cả", 1f) {
            val on = !ticks.all { it.isChecked }
            ticks.forEach { it.isChecked = on }
        }
        button(tools, "🗑 Xóa đã tick", 1f) {
            val keep = labels.indices.filter { !ticks[it].isChecked }
            if (keep.size < labels.size) AlertDialog.Builder(c).setTitle("Xóa ${labels.size - keep.size} mục?")
                .setPositiveButton("Xóa") { _, _ -> done(keep) }.setNegativeButton("Hủy", null).show()
        }
        root.addView(tools)
        val rows = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        labels.forEachIndexed { i, label ->
            val row = LinearLayout(c)
            val tick = CheckBox(c)
            ticks.add(tick)
            row.addView(tick)
            row.addView(TextView(c).apply {
                text = "#${i + 1}  $label"
                textSize = 16f
                setPadding(8, 24, 8, 24)
                setOnClickListener { dialog.dismiss(); open(i) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            fun move(to: Int) {
                if (to in labels.indices) done(labels.indices.toMutableList().apply { add(to, removeAt(i)) })
            }
            if (sortable) { button(row, "▲", 0f) { move(i - 1) }; button(row, "▼", 0f) { move(i + 1) } }
            rows.addView(row)
        }
        // chọn số dòng hiện ra, phần còn lại cuộn; app nhớ lựa chọn
        val prefs = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE)
        val counts = listOf(3, 5, 8, 12)
        val rowPx = (60 * c.resources.displayMetrics.density).toInt()
        val scroll = ScrollView(c).apply { addView(rows); isScrollbarFadingEnabled = false }
        val pick = android.widget.Spinner(c)
        pick.adapter = android.widget.ArrayAdapter(c, android.R.layout.simple_spinner_dropdown_item, counts.map { "Hiện $it dòng" })
        pick.setSelection(counts.indexOf(prefs.getInt("listRows", 5)).coerceAtLeast(0))
        pick.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: android.view.View?, i: Int, id: Long) {
                prefs.edit().putInt("listRows", counts[i]).apply()
                scroll.layoutParams = scroll.layoutParams.apply { height = minOf(counts[i], maxOf(1, labels.size)) * rowPx }
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        root.addView(pick)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 5 * rowPx))
        dialog = AlertDialog.Builder(c).setTitle(title).setView(root).setNegativeButton("Đóng", null).create()
        dialog.show()
    }
}
