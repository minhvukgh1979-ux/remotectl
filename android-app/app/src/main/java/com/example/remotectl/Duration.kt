package com.example.remotectl

import android.content.Context
import android.text.InputType
import android.widget.*

/** Ô nhập số kèm đơn vị; value() trả về số giây trong khoảng cho phép. */
class Duration(c: Context, seconds: Int, private val min: Int, private val max: Int) : LinearLayout(c) {
    private val units = listOf(1, 60, 3600)
    private val number = EditText(c).apply { inputType = InputType.TYPE_CLASS_NUMBER }
    private val unit = Spinner(c).apply {
        adapter = ArrayAdapter(c, android.R.layout.simple_spinner_dropdown_item, listOf("giây", "phút", "giờ"))
    }

    init {
        val i = if (seconds % 3600 == 0) 2 else if (seconds % 60 == 0) 1 else 0
        number.setText((seconds / units[i]).toString())
        unit.setSelection(i)
        addView(number, LayoutParams(0, -2, 1f))
        addView(unit)
    }

    fun value(): Int = ((number.text.toString().toLongOrNull() ?: 0L) * units[unit.selectedItemPosition])
        .coerceIn(min.toLong(), max.toLong()).toInt()
}
