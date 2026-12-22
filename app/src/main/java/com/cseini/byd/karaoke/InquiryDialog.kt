package com.cseini.byd.karaoke

import android.app.Activity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 보낸 문의와 운영자 답장. [send] 는 (비밀값, 내용, 결과) 로 같은 문의에 이어서 보낸다. */
object InquiryDialog {
    fun show(activity: Activity, send: (String, String, (Boolean) -> Unit) -> Unit) {
        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20), px(16), px(20), px(16)) }
        val dialog = AlertDialog.Builder(activity).setTitle("보낸 문의와 답장").setView(ScrollView(activity).apply { addView(box) }).create()

        fun text(value: String, size: Float, top: Int = 4) = TextView(activity).apply {
            text = value
            textSize = size
            setPadding(0, px(top), 0, 0)
        }

        fun button(label: String, onClick: () -> Unit) = MaterialButton(activity).apply {
            text = label
            setOnClickListener { onClick() }
        }

        fun followUp(secret: String, redraw: () -> Unit) {
            val input = EditText(activity).apply { hint = "운영자에게 보낼 내용"; minLines = 3 }
            val area = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20), px(8), px(20), px(8)); addView(input) }
            val ask = AlertDialog.Builder(activity).setTitle("이어서 보내기").setView(area).create()
            area.addView(button("보내기") {
                val value = input.text.toString().trim()
                if (value.isEmpty()) return@button
                send(secret, value) { ok ->
                    if (ok) { ask.dismiss(); redraw() } else Toast.makeText(activity, "보내지 못했어요. 네트워크를 확인해 주세요", Toast.LENGTH_SHORT).show()
                }
            })
            ask.show()
        }

        fun draw() {
            box.removeAllViews()
            val format = SimpleDateFormat("M/d HH:mm", Locale.KOREA)
            val threads = Inquiries.all(activity)
            if (threads.isEmpty()) box.addView(text("보낸 문의가 없어요", 16f))
            for (t in threads) {
                val msgs = t.getJSONArray("msgs")
                for (i in 0 until msgs.length()) {
                    val m = msgs.getJSONObject(i)
                    val who = if (m.getBoolean("me")) "나" else "운영자"
                    box.addView(text("$who · ${format.format(Date(m.getLong("ts")))}", 13f, 10).apply { alpha = 0.6f })
                    box.addView(text(m.getString("b"), 16f))
                }
                box.addView(button("이어서 보내기") { followUp(t.getString("s")) { draw() } })
            }
            box.addView(text("답장은 이 기기에서만 볼 수 있고 90일 동안 보관돼요. 앱을 지우면 함께 사라져요.", 13f, 12).apply { alpha = 0.6f })
            box.addView(button("닫기") { dialog.dismiss() })
        }

        draw()
        dialog.show()
        Thread {
            runCatching { Inquiries.refresh(activity) }
            activity.runOnUiThread { if (dialog.isShowing) draw() }
            runCatching { Inquiries.markRead(activity) }
        }.start()
    }
}
