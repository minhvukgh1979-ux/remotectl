package com.example.remotectl

import android.content.Context
import android.os.Environment
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Response.Status
import java.io.File

/** Xem, tải lên, tải về, xóa tệp trên web. Tắt sẵn, phải bật trong app. */
object WebFiles {
    fun enabled(c: Context) = c.getSharedPreferences("remotectl", Context.MODE_PRIVATE).getBoolean("webfiles", false)

    fun serve(c: Context, s: NanoHTTPD.IHTTPSession, key: String): NanoHTTPD.Response {
        fun text(status: Status, t: String) = NanoHTTPD.newFixedLengthResponse(status, "text/plain; charset=utf-8", t)
        if (s.parameters["k"]?.firstOrNull() != key) return text(Status.FORBIDDEN, "Hãy tải lại trang")
        if (!enabled(c)) return text(Status.FORBIDDEN, "Chưa bật Tệp trên web trong app")
        val root = Environment.getExternalStorageDirectory().canonicalFile
        val f = File(root, s.parameters["p"]?.firstOrNull().orEmpty()).canonicalFile
        if (f != root && !f.path.startsWith(root.path + "/")) return text(Status.FORBIDDEN, "Ngoài phạm vi")
        return try {
            when {
                s.method == NanoHTTPD.Method.PUT -> {
                    val body = HashMap<String, String>()
                    s.parseBody(body)
                    if (f.exists()) return text(Status.CONFLICT, "Đã có tệp cùng tên")
                    File(body.getValue("content")).copyTo(f)
                    text(Status.OK, "ok")
                }
                s.method == NanoHTTPD.Method.DELETE ->
                    if (f != root && f.delete()) text(Status.OK, "ok") else text(Status.FORBIDDEN, "Không xóa được (thư mục phải trống)")
                f.isFile -> NanoHTTPD.newFixedLengthResponse(Status.OK, "application/octet-stream", f.inputStream(), f.length()).apply {
                    addHeader("Content-Disposition", "attachment; filename*=UTF-8''" + android.net.Uri.encode(f.name))
                }
                else -> {
                    val list = org.json.JSONArray()
                    val files = f.listFiles() ?: return text(Status.FORBIDDEN, "Không đọc được, hãy cấp quyền tệp trong app")
                    files.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })).forEach {
                        list.put(org.json.JSONObject().put("n", it.name).put("d", it.isDirectory).put("s", it.length()))
                    }
                    NanoHTTPD.newFixedLengthResponse(Status.OK, "application/json; charset=utf-8", list.toString())
                }
            }
        } catch (e: Exception) {
            Logger.error("FILES", e)
            text(Status.INTERNAL_ERROR, "Lỗi: ${e.message}")
        }
    }
}
