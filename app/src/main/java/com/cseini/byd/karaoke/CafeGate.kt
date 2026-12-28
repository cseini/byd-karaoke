// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.cseini.byd.karaoke.share.qrBitmap
import com.cseini.byd.karaoke.update.RelayUpdates
import com.cseini.byd.karaoke.update.UpdateFlow
import com.cseini.byd.karaoke.update.UpdateManager
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * 카페 정회원 권한 체크 — 앱은 BYD 차량 전용이라 시작할 때 정회원인지 서버에 묻는다.
 * 통과 못 했고 제한 시작 시각 전이면 안내만(유예), 지났으면 사용을 막고 인증 화면으로 바로 가는 길을 둔다.
 * 서버로 보내는 건 인증에 쓰던 해시(th)뿐이다.
 */
object CafeGate {
    private const val RECHECK_MS = 6L * 60 * 60 * 1000

    private val enabled: Boolean get() = BuildConfig.FLAVOR != "lab"

    private var lastCheckAt = 0L
    private var graceShown = false
    private var blockDlg: AlertDialog? = null
    private var consentDlg: AlertDialog? = null
    private var checking: Activity? = null
    private const val BYPASS_TAPS = 5
    private var onProceed: (() -> Unit)? = null

    private val RETRY_MS = longArrayOf(3_000, 5_000, 10_000, 20_000, 60_000)
    private val handler = Handler(Looper.getMainLooper())
    private var retry: Runnable? = null
    private var retryCount = 0
    private var lastLogged = ""

    /** 통신이 안 돼 저장해 둔 상태로 판정했으면 서버가 답할 때까지 다시 묻는다. */
    private fun scheduleRetry(act: AppCompatActivity, offline: Boolean) {
        retry?.let { handler.removeCallbacks(it) }
        retry = null
        if (!offline) { retryCount = 0; return }
        val delay = RETRY_MS[minOf(retryCount, RETRY_MS.lastIndex)]
        retryCount++
        retry = Runnable { if (!act.isFinishing && !act.isDestroyed) check(act) }.also { handler.postDelayed(it, delay) }
    }

    private fun logState(act: AppCompatActivity, st: CafeAuthSync.GateState) {
        val result = when {
            st.pass -> "통과"
            st.paused -> "중지 안내"
            st.enforceAt != 0L && System.currentTimeMillis() >= st.enforceAt -> "인증 창"
            else -> "유예 안내"
        }
        val line = "회원 확인: $result (${if (st.offline) "통신 안 됨" else "서버 응답"}, 인증 보관=${if (CafeAuthSync.hasChatToken(act)) "있음" else "없음"})"
        if (line == lastLogged) return
        lastLogged = line
        CrashLog.event(act, line)
    }

    /** 인증 안내·차단창을 지나 앱을 쓸 수 있게 되면 한 번만 부른다. */
    private fun proceed() {
        val f = onProceed
        onProceed = null
        f?.invoke()
    }

    // 중지 안내는 매일 처음 켤 때 뜨고, 제목을 눌러 닫으면 그날 자정(한국 시간)까지 다시 뜨지 않는다.
    // 앱이 완전히 꺼졌는지에 따라 달라지지 않게(노래방은 화면을 닫아도 뒤에 남을 수 있다) 닫은 날짜를 저장해 두고 비교한다.
    private fun prefs(ctx: android.content.Context) = ctx.getSharedPreferences("cafegate", android.content.Context.MODE_PRIVATE)

    internal fun dayKey(ms: Long): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = TimeZone.getTimeZone("Asia/Seoul") }.format(ms)

    private fun pauseClosedDay(ctx: android.content.Context): String? = prefs(ctx).getString("pause_closed_day", null)
    private fun pauseClosedToday(ctx: android.content.Context) = pauseClosedDay(ctx) == dayKey(System.currentTimeMillis())

    /** 서비스 중지 안내창 제목을 연속으로 [BYPASS_TAPS]번 탭하면 오늘은 그 안내를 건너뛴다. 정회원 인증 창에는 적용하지 않는다. */
    private fun armBypass(dlg: AlertDialog) {
        val title = dlg.findViewById<View>(androidx.appcompat.R.id.topPanel)
            ?: dlg.findViewById<TextView>(androidx.appcompat.R.id.alertTitle) ?: return
        var taps = 0
        var last = 0L
        var toast: android.widget.Toast? = null
        title.setOnClickListener {
            val now = android.os.SystemClock.uptimeMillis()
            taps = if (now - last > 2000) 1 else taps + 1
            last = now
            toast?.cancel()
            toast = null
            if (taps in 2 until BYPASS_TAPS) {
                toast = android.widget.Toast.makeText(dlg.context, "$taps / $BYPASS_TAPS", android.widget.Toast.LENGTH_SHORT).also { it.show() }
            }
            if (taps >= BYPASS_TAPS) {
                prefs(dlg.context).edit().putString("pause_closed_day", dayKey(System.currentTimeMillis())).apply()
                proceed()
                dlg.dismiss()
                blockDlg = null
                pausedDlg = null
            }
        }
    }

    /** 앱을 열 때 한 번. */
    fun run(act: AppCompatActivity, onProceed: () -> Unit = {}) {
        if (!enabled) { onProceed(); return }
        this.onProceed = onProceed
        ensureConsent(act) { check(act) }
    }

    /** 앱이 오래 켜져 있는 차량 특성상, 돌아올 때 마지막 확인이 오래됐으면 다시 확인한다. */
    fun onResume(act: AppCompatActivity) {
        if (!enabled) return
        // 전날 닫아 둔 채로 자정을 넘겼으면 돌아올 때 다시 확인한다.
        val today = dayKey(System.currentTimeMillis())
        val dayPassed = pauseClosedDay(act).let { it != null && it != today } && dayKey(lastCheckAt) != today
        if (System.currentTimeMillis() - lastCheckAt < RECHECK_MS && blockDlg == null && !dayPassed) return
        ensureConsent(act) { check(act) }
    }

    /** 회원정보 수집·이용 동의(2026-12-20) — 동의 전에는 카페 서버를 부르지 않는다. 이미 동의했으면 바로 통과,
     *  아니면 동의 화면을 띄우고 동의해야만 다음 단계(onConsented)로 간다. 거부하면 앱을 종료한다(유예 없음). */
    fun ensureConsent(act: AppCompatActivity, onConsented: () -> Unit) {
        if (CafeConsent.isConsented(act)) { onConsented(); return }
        if (consentDlg.shownOn(act)) return
        showConsentDialog(act, onConsented)
    }

    private fun showConsentDialog(act: AppCompatActivity, onConsented: () -> Unit) {
        val d = act.resources.displayMetrics.density
        val dp = { v: Int -> (v * d).toInt() }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        box.addView(TextView(act).apply { text = CafeConsent.SUMMARY_BODY; textSize = 14f })
        val check = CheckBox(act).apply {
            text = "위 내용을 확인했으며 회원정보 수집·이용에 동의합니다. (필수)"
            textSize = 14f
            setPadding(0, dp(12), 0, 0)
        }
        box.addView(check)
        val dlg = AlertDialog.Builder(act)
            .setTitle(CafeConsent.SUMMARY_TITLE)
            .setView(ScrollView(act).apply { addView(box) })
            .setCancelable(false)
            .setPositiveButton("동의하고 계속", null)
            .setNeutralButton("전체 안내 보기", null)
            .setNegativeButton("동의하지 않음") { _, _ -> act.finishAffinity() }
            .create()
        dlg.setOwnerActivity(act)
        dlg.show()
        consentDlg = dlg
        val okBtn = dlg.getButton(AlertDialog.BUTTON_POSITIVE)
        okBtn.isEnabled = false
        check.setOnCheckedChangeListener { _, checked -> okBtn.isEnabled = checked }
        okBtn.setOnClickListener {
            CafeConsent.recordConsent(act)
            dlg.dismiss()
            consentDlg = null
            onConsented()
        }
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { CafeConsent.showFullText(act) }
    }

    /** 앱 화면을 거치지 않는 외부 호출(음성 비서)을 막아야 하면 그 이유, 재생해도 되면 null — 화면의 판정(check)과 같은 기준. 백그라운드 스레드에서 부른다. */
    fun externalDenial(ctx: android.content.Context): String? {
        if (!enabled) return null
        if (!CafeConsent.isConsented(ctx)) return "회원정보 수집·이용 동의가 필요합니다"
        if (CafeAuthSync.hasUnresolved(ctx)) CafeAuthSync.pollResult(ctx)
        val st = CafeAuthSync.checkGate(ctx)
        if (st.pass) return null
        // 서비스 중지는 인증을 마친 사람에게도 온다 — 인증하라고 말하면 틀린 안내가 된다.
        if (st.paused) return if (pauseClosedToday(ctx)) null else st.pauseBody.ifEmpty { "이용을 잠시 멈췄어요" }
        return if (st.enforceAt != 0L && System.currentTimeMillis() >= st.enforceAt) "정회원 인증이 필요합니다" else null
    }

    private fun check(act: AppCompatActivity) {
        android.util.Log.d("NOTICE", com.cseini.byd.karaoke.Notice.TEXT)
        if (checking === act) return
        checking = act
        Thread({
            // 코드 창이 닫혀 있는 동안 서버가 확인했다면 이 앱은 아직 모른다 — 대기 중인 인증이 있으면 먼저 결과를 받아 둔다.
            if (CafeAuthSync.hasUnresolved(act)) CafeAuthSync.pollResult(act)
            val st = CafeAuthSync.checkGate(act)
            act.runOnUiThread {
                if (checking === act) checking = null
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                lastCheckAt = System.currentTimeMillis()
                val now = System.currentTimeMillis()
                logState(act, st)
                scheduleRetry(act, st.offline)
                // 저장해 둔 중지 안내를 띄운 뒤 서버 답이 달라졌으면 그 창부터 닫는다.
                if (!st.paused && pausedDlg != null) { pausedDlg.close(); if (blockDlg === pausedDlg) blockDlg = null; pausedDlg = null }
                when {
                    st.pass -> { blockDlg.close(); blockDlg = null; proceed() }
                    st.paused -> if (!pauseClosedToday(act)) showPaused(act, st.pauseTitle, st.pauseBody) else proceed()
                    st.enforceAt != 0L && now >= st.enforceAt -> showBlock(act)
                    else -> if (!graceShown) { graceShown = true; showGrace(act, st.enforceAt) } else proceed()
                }
            }
        }, "cafegate-check").start()
    }

    private fun dateText(ms: Long): String {
        val f = SimpleDateFormat("M월 d일", Locale.KOREA)
        f.timeZone = TimeZone.getTimeZone("Asia/Seoul")
        return f.format(ms)
    }

    private const val GRADE_NOTE = "연구원 등급 이상이면 인증할 수 있어요. 카페 등급은 몇 시간마다 확인해요. 등급이 오른 뒤에는 시간을 두고 새 코드로 다시 인증해 주세요."

    private val HOW_TO = "인증 방법\n" +
        "1. '지금 인증하기'를 누르면 인증 코드가 나와요\n" +
        "2. '인증 화면 열기'를 눌러 안내대로 인증 메모 게시판에 코드만 새 메모로 남겨요(댓글에 적으면 안 돼요)\n" +
        "3. 앱에서 확인될 때까지 기다려요(보통 15~30초, 길면 5분)\n\n" +
        GRADE_NOTE

    private fun showGrace(act: AppCompatActivity, enforceAt: Long) {
        val when_ = if (enforceAt != 0L) "${dateText(enforceAt)}부터는" else "곧"
        val dlg = AlertDialog.Builder(act)
            .setTitle("정회원 인증이 필요해요")
            .setMessage("이 앱은 BYD 차량 전용이라 카페 정회원 인증을 마친 분만 쓸 수 있어요. ${when_} 인증 없이는 쓸 수 없어요. 지금은 그대로 쓰실 수 있어요.\n\n$HOW_TO\n\n이전에 인증하셨어도 한 번만 다시 인증해 주세요.")
            .setPositiveButton("지금 인증하기") { _, _ -> showAuth(act) { afterGateAuth(act) } }
            .setNegativeButton("나중에") { _, _ -> proceed() }
            .setNeutralButton("인증이 안 돼요", null)
            .setOnCancelListener { proceed() }
            .create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { showFeedback(act) }
    }

    /** 운영자가 서비스를 멈춘 동안의 안내 — 인증 버튼은 없다. 이 안내는 인증을 마친 사람에게만 뜨므로 단톡방 입장 버튼을 둔다. */
    private var pausedDlg: AlertDialog? = null

    private fun showPaused(act: AppCompatActivity, title: String, body: String) {
        if (pausedDlg.shownOn(act)) return
        blockDlg.close()
        val dlg = AlertDialog.Builder(act)
            .setTitle(title.ifEmpty { "서비스를 잠시 멈췄어요" })
            .setMessage(body.ifEmpty { "이용을 잠시 멈췄어요. 다시 열리면 카페 공지로 안내드릴게요." })
            .setView(LinearLayout(act).apply {
                val d = act.resources.displayMetrics.density
                setPadding((24 * d).toInt(), (12 * d).toInt(), (24 * d).toInt(), 0)
                addView(android.widget.Button(act).apply {
                    text = "카카오톡 단톡방 입장"
                    setOnClickListener { showChat(act) }
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            })
            .setCancelable(false)
            .setPositiveButton("확인", null)
            .setNeutralButton("업데이트 확인", null)
            .setNegativeButton("앱 닫기") { _, _ -> act.finishAffinity() }
            .create()
        dlg.setOwnerActivity(act)
        dlg.show()
        // '확인'은 창을 닫지 않고 지금 상태를 다시 묻는다 — 서비스가 다시 열렸으면 바로 풀린다.
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { recheckAfterAuth(act) }
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { checkUpdateFromBlock(act) }
        armBypass(dlg)
        blockDlg = dlg
        pausedDlg = dlg
    }

    private fun AlertDialog?.shownOn(act: Activity) = this != null && isShowing && ownerActivity === act

    /** 파괴된 화면의 창은 시스템이 이미 치워서 dismiss 하면 예외가 난다. */
    private fun AlertDialog?.close() { if (this != null && isShowing && ownerActivity?.isDestroyed == false) dismiss() }

    private fun showBlock(act: AppCompatActivity) {
        if (blockDlg.shownOn(act)) return
        blockDlg.close()
        val dlg = AlertDialog.Builder(act)
            .setTitle("정회원 인증이 필요해요")
            .setView(ScrollView(act).apply {
                val d = act.resources.displayMetrics.density
                addView(LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), 0)
                    addView(TextView(act).apply {
                        text = "이 앱은 BYD 차량 전용이라 카페 정회원 인증을 마친 분만 쓸 수 있어요.\n\n$HOW_TO\n\n이전에 인증하셨어도 한 번만 다시 인증해 주세요. 정회원 등급이 아니거나 활동이 정지된 계정은 쓸 수 없어요."
                        textSize = 16f
                    })
                    addView(android.widget.Button(act).apply {
                        text = "인증이 안 돼요 · 의견 보내기"
                        setOnClickListener { showFeedback(act) }
                    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (12 * d).toInt() })
                })
            })
            .setCancelable(false)
            .setPositiveButton("지금 인증하기", null)
            .setNeutralButton("업데이트 확인", null)
            .setNegativeButton("앱 닫기") { _, _ -> act.finishAffinity() }
            .create()
        dlg.setOwnerActivity(act)
        dlg.show()
        // 인증 화면이 뜨는 동안에도 이 안내가 뒤에 남아 있어야 하므로 누르면 닫히지 않게 한다.
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { showAuth(act) { afterGateAuth(act) } }
        // 시작 때 뜬 새 버전 안내가 이 창 뒤에 가려져도 인증 전에 최신 버전을 받을 수 있게 한다.
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { checkUpdateFromBlock(act) }
        blockDlg = dlg
    }

    /** 인증이 안 될 때 바로 알릴 수 있는 의견 보내기 — 설정 화면은 이 창 뒤에 가려져 있어 여기서 직접 받는다. 어떤 상태인지 앞에 붙여 보낸다. */
    fun showFeedback(act: AppCompatActivity) {
        val d = act.resources.displayMetrics.density
        val input = android.widget.EditText(act).apply {
            hint = "상황을 적어 주세요 (예: 공장 초기화 후 다시 설치했는데 인증이 안 돼요)"
            minLines = 4
            gravity = Gravity.TOP or Gravity.START
        }
        val status = TextView(act).apply { textSize = 13f; setPadding(0, (8 * d).toInt(), 0, 0) }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), 0)
            addView(input)
            addView(status)
        }
        val dlg = AlertDialog.Builder(act)
            .setTitle("의견 보내기")
            .setView(ScrollView(act).apply { addView(box) })
            .setPositiveButton("보내기", null)
            .setNeutralButton(listOf("내 문의·답장", unreadMark(act)).filter { it.isNotEmpty() }.joinToString(" · "), null)
            .setNegativeButton("취소", null)
            .create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { showInquiries(act) }   // 인증 전이라 설정에 못 들어가도 답장을 볼 수 있게
        val send = dlg.getButton(AlertDialog.BUTTON_POSITIVE)
        send.setOnClickListener {
            val text = input.text.toString().trim()
            if (text.isEmpty()) { status.text = "내용을 입력해 주세요"; return@setOnClickListener }
            val code = CafeAuthSync.pendingCode(act).ifEmpty { "없음" }
            val msg = "[정회원 인증 문의] 인증 기록=${if (CafeAuthSync.isVerified(act)) "있음" else "없음"} · 대기 코드=$code\n\n$text"
            send.isEnabled = false
            status.text = "보내는 중…"
            val done = { ok: Boolean ->
                if (ok) { Toast.makeText(act, "보냈어요. 답장은 의견 보내기의 내 문의·답장에서 볼 수 있어요", Toast.LENGTH_SHORT).show(); dlg.dismiss() }
                else { status.text = "전송 실패 — 네트워크를 확인하고 다시 시도해 주세요"; send.isEnabled = true }
            }
            FeedbackSender.send(act, "인증", msg, true, shown = text) { ok -> done(ok) }
        }
    }

    private var updateChecking = false

    private fun checkUpdateFromBlock(act: AppCompatActivity) {
        if (updateChecking) return
        updateChecking = true
        Toast.makeText(act, "업데이트 확인 중…", Toast.LENGTH_SHORT).show()
        act.lifecycleScope.launch {
            val release = try { UpdateManager.checkForUpdate() } finally { updateChecking = false }
            if (act.isFinishing || act.isDestroyed) return@launch
            if (release == null) Toast.makeText(act, "새 버전이 없어요(현재 v${BuildConfig.VERSION_NAME})", Toast.LENGTH_LONG).show()
            else if (!RelayUpdates.open(act)) UpdateFlow.start(act, release, allowOnce = true)
        }
    }

    /** 시작 때 뜬 인증 안내에서 인증을 마친 직후 — 사용법은 단톡방에서 안내하므로 입장 안내를 바로 이어서 보여준다. */
    private fun afterGateAuth(act: AppCompatActivity) {
        recheckAfterAuth(act) { if (CafeAuthSync.hasChatToken(act)) showChat(act) { proceed() } else proceed() }
    }

    /** 단톡방 입장 안내 화면: 폰 카메라로 찍는 QR + 주소·비밀번호 글. 헤드유닛처럼 넓은 화면은 가로로 나란히. */
    private fun chatDialogView(act: AppCompatActivity, url: String, pw: String): View {
        val d = act.resources.displayMetrics.density
        val wide = act.resources.configuration.screenWidthDp >= 600
        val qrPx = (200 * d).toInt()
        val img = ImageView(act).apply {
            setImageBitmap(qrBitmap(url, qrPx))
            layoutParams = LinearLayout.LayoutParams(qrPx, qrPx)
        }
        val txt = TextView(act).apply {
            text = "폰 카메라로 QR을 찍으면 단톡방 주소로 가요.\n\n주소\n$url\n\n비밀번호\n$pw\n\n단톡방 주소와 비밀번호는 다른 분께 알리지 말아 주세요."
            textSize = 15f
            setTextIsSelectable(true)
            val pad = (16 * d).toInt()
            if (wide) setPadding(pad, 0, 0, 0) else setPadding(0, pad, 0, 0)
        }
        val box = LinearLayout(act).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            val pad = (20 * d).toInt()
            setPadding(pad, pad, pad, 0)
            addView(img)
            addView(txt)
        }
        return ScrollView(act).apply { addView(box) }
    }

    /** 정회원 단톡방 안내 — 주소·비밀번호는 서버에서 받아 화면에만 보이고 저장·로그하지 않는다. 안내 창이 닫히거나 받지 못해 안내 글만 띄운 뒤 onEnd 를 부른다. */
    fun showChat(act: AppCompatActivity, onEnd: () -> Unit = {}) {
        Toast.makeText(act, "확인 중…", Toast.LENGTH_SHORT).show()
        act.lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val r = CafeAuthSync.fetchChat(act)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (act.isFinishing || act.isDestroyed) return@withContext
                val url = r.url; val pw = r.password
                if (url != null && pw != null) {
                    AlertDialog.Builder(act).setTitle("단톡방 입장")
                        .setView(chatDialogView(act, url, pw))
                        .setPositiveButton("주소 열기") { _, _ ->
                            try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                            catch (_: Throwable) { Toast.makeText(act, "이 기기에서 주소를 열 수 없어요. 위 주소를 폰에서 열어 주세요", Toast.LENGTH_LONG).show() }
                        }
                        .setNeutralButton("비밀번호 복사") { _, _ ->
                            (act.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                                .setPrimaryClip(android.content.ClipData.newPlainText("단톡방 비밀번호", pw))
                            Toast.makeText(act, "비밀번호를 복사했어요", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("닫기", null).setOnDismissListener { onEnd() }.show()
                } else {
                    Toast.makeText(act, when (r.error) {
                        "not_member" -> "지금은 정회원 확인이 되지 않아요(등급 변경이나 활동정지일 수 있어요)\n$GRADE_NOTE"
                        "not_authenticated", "no_token" -> "인증 기록을 찾지 못했어요. 단톡방 입장을 다시 눌러 인증을 한 번 더 해 주세요"
                        "not_configured" -> "단톡방 안내를 준비 중이에요. 잠시 후 다시 시도해 주세요"
                        "rate_limited" -> "잠시 후 다시 시도해 주세요"
                        "network" -> "네트워크를 확인해 주세요"
                        else -> "단톡방 안내를 받지 못했어요. 잠시 후 다시 시도해 주세요"
                    }, Toast.LENGTH_LONG).show()
                    onEnd()
                }
            }
        }
    }

    private fun recheckAfterAuth(act: AppCompatActivity, onPass: () -> Unit = { proceed() }) {
        Thread({
            if (CafeAuthSync.hasUnresolved(act)) CafeAuthSync.pollResult(act)
            val st = CafeAuthSync.checkGate(act)
            act.runOnUiThread {
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                lastCheckAt = System.currentTimeMillis()
                logState(act, st)
                scheduleRetry(act, st.offline)
                if (st.pass) {
                    blockDlg.close(); blockDlg = null
                    Toast.makeText(act, "정회원 확인이 끝났어요", Toast.LENGTH_SHORT).show()
                    onPass()
                } else if (st.paused) {
                    if (pauseClosedToday(act)) proceed()
                    else if (pausedDlg.shownOn(act)) Toast.makeText(act, "아직 멈춰 있어요", Toast.LENGTH_SHORT).show()
                    else showPaused(act, st.pauseTitle, st.pauseBody)
                } else {
                    Toast.makeText(act, "아직 정회원으로 확인되지 않아요(등급이나 활동정지를 확인해 주세요)\n$GRADE_NOTE", Toast.LENGTH_LONG).show()
                }
            }
        }, "cafegate-recheck").start()
    }

    /** 인증 코드를 받아 보여주고, 인증 화면(웹)을 열고, 끝날 때까지 기다린다. 확인되면 onConfirmed. */
    fun showAuth(act: AppCompatActivity, onConfirmed: () -> Unit) {
        android.util.Log.d("NOTICE", com.cseini.byd.karaoke.Notice.TEXT)
        Toast.makeText(act, "확인 중…", Toast.LENGTH_SHORT).show()
        Thread({
            // 발급해 둔 코드가 이미 확인됐으면 새 코드를 또 받게 하지 않는다.
            val done = CafeAuthSync.hasUnresolved(act) && CafeAuthSync.pollResult(act) == "confirmed"
            val code = if (done) null else if (CafeAuthSync.isPending(act)) CafeAuthSync.pendingCode(act) else CafeAuthSync.startAuth(act)
            act.runOnUiThread {
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                if (done) onConfirmed()
                else if (code == null) showCodeFail(act)
                else showAuthDialog(act, code, onConfirmed)
            }
        }, "cafegate-start").start()
    }

    private fun showCodeFail(act: AppCompatActivity) {
        AlertDialog.Builder(act)
            .setTitle("인증 코드를 만들지 못했어요")
            .setMessage("네트워크 연결을 확인한 뒤 '업데이트 확인'을 눌러 최신 버전을 설치하고 다시 인증해 주세요.\n\n앱에서 업데이트가 안 되면 karaoke.usenu.kr 에서 최신 설치 파일을 직접 받아, 기존 앱을 지우지 말고 덮어 설치해 주세요.")
            .setPositiveButton("업데이트 확인") { _, _ -> checkUpdateFromBlock(act) }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun showAuthDialog(act: AppCompatActivity, code: String, onConfirmed: () -> Unit) {
        val d = act.resources.displayMetrics.density
        val dp = { v: Int -> (v * d).toInt() }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
        }
        box.addView(TextView(act).apply { text = "아래 코드만 인증 메모 게시판에 새 메모로 남겨 주세요(댓글 X)"; textSize = 15f })
        box.addView(TextView(act).apply {
            text = code
            textSize = 32f
            setTextColor(0xFF35D6FF.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(14))
        })
        box.addView(TextView(act).apply {
            text = "폰으로 하려면 카메라로 아래 QR을 찍어 주세요. 이 화면에서 하려면 '인증 화면 열기'를 누르세요. 메모를 남기면 이 창에서 자동으로 확인돼요.\n\n$GRADE_NOTE"
            textSize = 13f
        })
        CafeAuthSync.webUrl(act)?.let { u ->
            val qrPx = dp(180)
            box.addView(ImageView(act).apply {
                setImageBitmap(qrBitmap(u, qrPx))
                layoutParams = LinearLayout.LayoutParams(qrPx, qrPx).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(10) }
            })
        }
        val stat = TextView(act).apply { text = "확인 중… (보통 15~30초, 길면 5분)"; textSize = 13f; setPadding(0, dp(10), 0, 0) }
        box.addView(stat)
        val dlg = AlertDialog.Builder(act)
            .setTitle("카페 정회원 인증")
            .setView(ScrollView(act).apply { addView(box) })
            .setPositiveButton("인증 화면 열기", null)
            .setNeutralButton("인증이 안 돼요", null)
            .setNegativeButton("닫기", null)
            .create()
        val handler = Handler(Looper.getMainLooper())
        var task: Runnable? = null
        dlg.setOnDismissListener { task?.let { handler.removeCallbacks(it) }; task = null }
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val url = CafeAuthSync.webUrl(act)
            if (url == null) Toast.makeText(act, "코드가 만료됐어요 — 닫고 다시 시도하세요", Toast.LENGTH_SHORT).show()
            else runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                .onFailure { Toast.makeText(act, "이 기기에서 브라우저를 열 수 없어요. 위 QR을 폰 카메라로 찍어 진행해 주세요", Toast.LENGTH_LONG).show() }
        }
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { showFeedback(act) }
        task = object : Runnable {
            override fun run() {
                Thread({
                    val status = CafeAuthSync.pollResult(act)
                    act.runOnUiThread {
                        if (!dlg.isShowing || act.isDestroyed) return@runOnUiThread
                        when (status) {
                            "confirmed" -> {
                                stat.text = "✓ 확인됐어요!"
                                stat.setTextColor(0xFF35FF7A.toInt())
                                handler.postDelayed({ if (dlg.isShowing && !act.isDestroyed) dlg.dismiss(); onConfirmed() }, 1200)
                            }
                            "expired" -> { stat.text = "코드가 만료됐어요 — 닫고 다시 시도하세요"; stat.setTextColor(0xFFFF6B6B.toInt()) }
                            "rejected" -> { stat.text = "정회원으로 확인되지 않았어요(등급이나 활동정지를 확인해 주세요)\n$GRADE_NOTE"; stat.setTextColor(0xFFFF6B6B.toInt()) }
                            else -> task?.let { handler.postDelayed(it, 5000) }
                        }
                    }
                }, "cafegate-poll").start()
            }
        }
        handler.postDelayed(task!!, 5000)
    }
}
