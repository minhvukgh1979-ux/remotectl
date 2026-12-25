package com.example.remotectl

import android.content.Context

/** Đưa cài đặt camera về mặc định. Giữ địa chỉ camera, mật khẩu, nơi lưu và các bản ghi. */
object Reset {
    fun run(c: Context) {
        c.getSharedPreferences("remotectl", Context.MODE_PRIVATE).edit()
            .remove("detect").remove("sounds").remove("scen").remove("keep_gb").remove("del_n").commit()
        RecordService.sync(c)
    }
}
