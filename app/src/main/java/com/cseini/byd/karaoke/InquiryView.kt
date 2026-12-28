// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun timeText(ms: Long) = SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA).format(Date(ms))

private fun Context.attrColor(attr: Int): Int = TypedValue().let { v ->
    theme.resolveAttribute(attr, v, true)
    if (v.resourceId != 0) getColor(v.resourceId) else v.data
}

/** 받은 답장이 있으면 붙이는 글자 — 의견 보내기 단추에 쓴다. */
fun unreadMark(ctx: Context): String = Inquiries.unread(ctx).let { if (it > 0) "새 답장 $it" else "" }

private suspend fun pull(act: ComponentActivity): Boolean = try {
    withContext(Dispatchers.IO) { Inquiries.refresh(act.applicationContext) }
    true
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    android.util.Log.w("inquiry", "답장 받기 실패", e)
    false
}

/** 내 문의·답장 목록. [onClosed] 는 창을 닫을 때(읽지 않은 수가 바뀌었을 수 있다). */
fun showInquiries(act: ComponentActivity, onClosed: () -> Unit = {}) {
    val builder = AlertDialog.Builder(act).setTitle("내 문의·답장")
    val ctx = builder.context
    val d = ctx.resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val ink = ctx.attrColor(android.R.attr.textColorPrimary) and 0x00FFFFFF
    val accent = ctx.attrColor(android.R.attr.colorAccent)
    val status = TextView(ctx).apply { textSize = 14f; setTextColor(ink or 0xB0000000.toInt()); setPadding(dp(4), 0, dp(4), dp(8)) }
    val rows = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    val box = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(4))
        addView(status)
        addView(rows)
    }

    fun render() {
        rows.removeAllViews()
        for (q in Inquiries.all(act)) {
            val state = when {
                q.unread > 0 -> "새 답장 ${q.unread}"
                q.replies.isNotEmpty() -> "답장 받음"
                else -> "답장 기다리는 중"
            }
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                minimumHeight = dp(84)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), dp(12), dp(18), dp(12))
                val shape = GradientDrawable().apply {
                    cornerRadius = 16 * d
                    setColor(ink or 0x1A000000)
                    setStroke(dp(if (q.unread > 0) 2 else 1), if (q.unread > 0) accent else ink or 0x55000000)
                }
                background = RippleDrawable(ColorStateList.valueOf(ink or 0x40000000), shape, null)
                addView(TextView(ctx).apply {
                    text = q.sent.firstOrNull()?.body?.replace('\n', ' ').orEmpty()
                    textSize = 17f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(ink or 0xFF000000.toInt())
                })
                addView(TextView(ctx).apply {
                    text = "$state · ${timeText(q.updated)}"
                    textSize = 14f
                    setPadding(0, dp(4), 0, 0)
                    setTextColor(if (q.unread > 0) accent else ink or 0xB0000000.toInt())
                })
                setOnClickListener { showInquiry(act, q.secret) { render() } }
            }
            rows.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
        }
    }

    val dialog = builder.setView(ScrollView(ctx).apply { addView(box) }).setPositiveButton("닫기", null).create()
    val job = act.lifecycleScope.launch {
        render()
        val empty = Inquiries.all(act).isEmpty()
        status.text = if (empty) "아직 보낸 문의가 없어요. 의견을 보내면 여기에서 답장을 볼 수 있어요." else "새 답장을 확인하고 있어요…"
        if (empty) return@launch
        val ok = pull(act)
        render()
        status.text = if (ok) "답장은 90일 동안 볼 수 있어요." else "새 답장을 확인하지 못했어요. 인터넷 연결을 확인해 주세요."
    }
    dialog.setOnDismissListener { job.cancel(); onClosed() }
    dialog.show()
}

/** 문의 하나 — 주고받은 글과 이어 보내는 칸. */
private fun showInquiry(act: ComponentActivity, secret: String, onClosed: () -> Unit) {
    val builder = AlertDialog.Builder(act).setTitle("문의 내용")
    val ctx = builder.context
    val d = ctx.resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val ink = ctx.attrColor(android.R.attr.textColorPrimary) and 0x00FFFFFF
    val accent = ctx.attrColor(android.R.attr.colorAccent) and 0x00FFFFFF
    val talk = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    val scroll = ScrollView(ctx)

    fun render() {
        val q = Inquiries.all(act).firstOrNull { it.secret == secret } ?: return
        talk.removeAllViews()
        val lines = q.sent.map { Triple(it.ts, true, it.body) } + q.replies.map { Triple(it.ts, false, it.body) }
        for ((ts, mine, body) in lines.sortedBy { it.first }) {
            val bubble = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(10), dp(16), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = 14 * d
                    setColor(if (mine) ink or 0x1A000000 else accent or 0x40000000)
                }
                addView(TextView(ctx).apply {
                    text = "${if (mine) "내가 보낸 글" else "답장"} · ${timeText(ts)}"
                    textSize = 13f
                    setTextColor(ink or 0xB0000000.toInt())
                })
                addView(TextView(ctx).apply {
                    text = body
                    textSize = 17f
                    setPadding(0, dp(4), 0, 0)
                    setTextColor(ink or 0xFF000000.toInt())
                })
            }
            talk.addView(bubble, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = dp(10)
                if (mine) marginStart = dp(40) else marginEnd = dp(40)
            })
        }
    }

    val input = EditText(ctx).apply {
        hint = "이어서 보낼 내용을 적어 주세요"
        minLines = 2
        gravity = Gravity.TOP or Gravity.START
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }
    val status = TextView(ctx).apply { textSize = 14f; setTextColor(ink or 0xB0000000.toInt()) }
    val send = Button(ctx).apply {
        text = "이어서 보내기"
        textSize = 17f
        minHeight = dp(60)
        stateListAnimator = null
        setTextColor(ink or 0xFF000000.toInt())
        val shape = GradientDrawable().apply {
            cornerRadius = 16 * d
            setColor(accent or 0x40000000)
            setStroke(dp(1), accent or 0xFF000000.toInt())
        }
        background = RippleDrawable(ColorStateList.valueOf(ink or 0x40000000), shape, null)
    }
    scroll.addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(4))
        addView(talk)
        addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(send, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        addView(status)
    })
    send.setOnClickListener {
        val text = input.text.toString().trim()
        val q = Inquiries.all(act).firstOrNull { it.secret == secret }
        if (text.isEmpty() || q == null) { status.text = "내용을 입력해 주세요"; return@setOnClickListener }
        send.isEnabled = false
        status.text = "보내는 중…"
        act.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { Inquiries.sendMore(act.applicationContext, q, text) }
                input.setText("")
                status.text = "보냈어요."
                render()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("inquiry", "이어 보내기 실패", e)
                status.text = "보내지 못했어요. 인터넷 연결을 확인하고 다시 시도해 주세요."
            }
            send.isEnabled = true
        }
    }
    render()
    val dialog = builder.setView(scroll).setPositiveButton("닫기", null).create()
    dialog.setOnDismissListener { onClosed() }
    dialog.show()
    scroll.post { talk.getChildAt(talk.childCount - 1)?.let { scroll.scrollTo(0, it.top) } }
    act.lifecycleScope.launch {
        try {
            withContext(Dispatchers.IO) { Inquiries.markRead(act.applicationContext, secret) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("inquiry", "읽음 알리기 실패", e)
        }
    }
}

/** 새 답장이 오면 앱을 쓰는 동안 한 번만 알린다. 재생 중이거나 다른 창·키보드가 떠 있으면 끝날 때까지 기다린다. */
object InquiryNotice {
    private const val EVERY_MS = 30L * 60 * 1000
    private var pulledAt = 0L
    private var job: Job? = null

    fun check(act: ComponentActivity, busy: () -> Boolean) {
        job?.cancel()
        if (Inquiries.all(act).isEmpty()) return
        job = act.lifecycleScope.launch {
            val now = android.os.SystemClock.elapsedRealtime()
            if (pulledAt == 0L || now - pulledAt > EVERY_MS) {
                // 시동 직후에는 인터넷이 늦게 붙어 몇 번 나눠 시도한다.
                for (wait in longArrayOf(0, 5_000, 15_000, 30_000)) {
                    delay(wait)
                    if (pull(act)) { pulledAt = android.os.SystemClock.elapsedRealtime(); break }
                }
            }
            while (Inquiries.hasUnnoticed(act)) {
                if (!act.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch   // 돌아오면 다시 불린다
                val typing = ViewCompat.getRootWindowInsets(act.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
                if (act.hasWindowFocus() && !typing && !busy()) {
                    Inquiries.markNoticed(act)
                    tileMenu(act, "보내신 의견에 답장이 왔어요", listOf(
                        Tile("💬", "답장 보기") { showInquiries(act) },
                        Tile("⏰", "나중에", "설정에서 볼 수 있어요") {},
                    ))
                    return@launch
                }
                delay(5_000)
            }
        }
    }
}
