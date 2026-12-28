// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.ui

import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.cseini.byd.karaoke.Tile
import com.cseini.byd.karaoke.tileMenu
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 화면 테마 고르기. 아직 받지 않은 테마는 받은 뒤에 [onPick] 을 부른다. */
fun pickSeason(activity: ComponentActivity, using: String, onPick: (String) -> Unit) {
    tileMenu(activity, "화면 테마", ThemeStore.choices(activity, using).map { t ->
        val e = t.entry
        Tile(t.icon, t.label, if (t.id == using) "사용 중" else if (e != null) "받기 %.1fMB".format(e.size / 1048576f) else "", t.preview) {
            if (e != null) startDownload(activity, e) { onPick(t.id) } else if (t.id != using) onPick(t.id)
        }
    }, "닫기")
}

private fun startDownload(activity: ComponentActivity, e: ThemeEntry, onDone: () -> Unit) {
    if (Season.downloadBlocked(activity)) {
        AlertDialog.Builder(activity)
            .setMessage("와이파이(핫스팟)에 연결돼 있지 않아요.\n와이파이 연결을 확인하고 다시 시도해 주세요.")
            .setPositiveButton("확인", null)
            .show()
        return
    }
    val d = activity.resources.displayMetrics.density
    val status = TextView(activity).apply { textSize = 16f; text = "테마를 받고 있어요…" }
    val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
    val box = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((24 * d).toInt(), (20 * d).toInt(), (24 * d).toInt(), 0)
        addView(status)
        addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (12 * d).toInt() })
    }
    val dialog = AlertDialog.Builder(activity).setTitle("${e.icon} ${e.name}").setView(box).setCancelable(false).setNegativeButton("취소", null).create()
    dialog.show()
    val job = activity.lifecycleScope.launch {
        try {
            withContext(Dispatchers.IO) { ThemeStore.install(activity.applicationContext, e) { pct -> bar.post { bar.progress = pct } } }
            dialog.dismiss()
            onDone()
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            bar.visibility = android.view.View.GONE
            status.text = "테마를 받지 못했어요.\n${x.message ?: "인터넷 연결을 확인해 주세요"}"
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.text = "닫기"
        }
    }
    dialog.setOnDismissListener { job.cancel() }
}
