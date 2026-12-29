// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke

import com.cseini.byd.karaoke.ui.themeColor
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.cseini.byd.karaoke.data.QueueItem
import com.cseini.byd.karaoke.data.QueueStore
import com.cseini.byd.karaoke.data.RecordingStore
import com.cseini.byd.karaoke.data.SettingsStore
import com.cseini.byd.karaoke.data.youtube.YouTubeRepository
import com.cseini.byd.karaoke.data.youtube.YouTubeScraper
import com.cseini.byd.karaoke.update.UpdateManager
import com.cseini.byd.karaoke.voice.VoiceSearch
import kotlinx.coroutines.launch

/** 검색 홈. 타이핑/음성 검색 → 바로 부르기. */
@UnstableApi
class MainActivity : AppCompatActivity(), ScreenHost, com.cseini.byd.karaoke.share.ReserveServer.Host {

    companion object {
        private const val DEFAULT_HINT = ""

        /** 테마를 바꾸면 화면을 새로 만든다 — 보던 설정 화면으로 돌아오기 위한 표시. */
        private var reopenSettings = false
    }

    // 재생·녹음함/랭킹/설정을 모두 이 화면 안에서(임베드) 처리해 차량 런처의 분할화면을 유지한다.
    private var embeddedPlayer: EmbeddedPlayer? = null
    private lateinit var embedScreen: android.widget.FrameLayout
    private var screenCleanup: (() -> Unit)? = null

    // 임베드 화면 뷰 캐시 — 이 헤드유닛에서 레이아웃 인플레이트가 설정 1.8초·녹음함 0.3초 걸린다
    // (09-26 실측, 피드백 #749). 한 번 만든 뷰를 재사용하고 시작 직후 메인 스레드에서 미리 인플레이트한다.
    // 액티비티가 재생성되면 캐시도 같이 사라지므로(인스턴스 필드) 옛 컨텍스트 뷰가 남을 일은 없다.
    private val screenViews = HashMap<Int, View>()
    private lateinit var season: com.cseini.byd.karaoke.ui.Season

    private fun screenView(layout: Int): View {
        screenViews[layout]?.let { v -> (v.parent as? android.view.ViewGroup)?.removeView(v); return v }
        return layoutInflater.inflate(layout, embedScreen, false).also { screenViews[layout] = it }
    }

    /**
     * 설정·녹음함 레이아웃을 정해진 시각에 메인 스레드에서 미리 인플레이트한다(정상 인플레이터 사용 —
     * AsyncLayoutInflater 는 AppCompat/Material 뷰 팩토리를 안 거쳐 Button 이 기본 위젯으로 만들어져
     * 색·스타일이 빠졌었다, v7.27 회귀). IdleHandler 로 "완전히 유휴"를 기다리는 방식은 쓰지 않는다 —
     * MixRecorder 가 녹음/재생 중 300ms~1s 간격으로 계속 postDelayed 를 걸어 메인 큐를 채우기 때문에
     * queueIdle 이 거의 발동하지 않는다(v7.28 에서 확인). 대신 시작 직후(보통 노래 시작 전) 고정 지연으로
     * 반드시 실행되게 하고, 두 레이아웃을 나눠 한 번에 걸리는 프레임 드롭을 줄인다.
     */
    private fun prewarmScreens() {
        listOf(R.layout.activity_settings, R.layout.activity_recordings).forEachIndexed { i, layout ->
            embedScreen.postDelayed({
                if (isDestroyed || screenViews.containsKey(layout)) return@postDelayed
                screenView(layout)
            }, 4000L + i * 500)
        }
    }
    // 설정 화면 인스턴스 — 뒤로가기 시 미저장 변경 저장 여부를 묻기 위해 참조를 들고 있는다.
    private var settingsScreen: SettingsScreen? = null
    private var recordingsScreen: RecordingsScreen? = null

    // 화면을 닫되, 설정이면 미저장 변경 확인을 거친다(버튼·하드웨어·리모트 back 공통).
    private fun closeScreenChecked() {
        settingsScreen?.let { it.requestClose { closeScreen() } } ?: closeScreen()
    }

    // (테스트) USB 마이크 버튼 HID 직접 읽기 — 대상 버튼 길게 누르면 음성검색.
    private var usbMic: UsbMicButtons? = null
    private var keyCatcherWarned = false   // 접근성 미활성 안내는 실행당 1회만

    // ── ScreenHost: 임베드 화면(녹음함/랭킹/설정)이 콜백하는 호스트 ──
    override fun onScreenBack() = closeScreen()
    override fun onRecordingsChanged() { if (::recordings.isInitialized) recordings.reload() }
    /** 임베드 화면의 하단바 → 다른 임베드 화면으로 전환(분할화면 유지). */
    override fun onNavigate(target: String) {
        val go = {
            when (target) {
                "search" -> {
                    // 이미 홈이면 검색창을 열어 준다 — 다른 화면에서 왔으면 하던 검색 화면으로 돌아가기만 한다.
                    val fromHome = !isScreenShowing
                    closeScreen()
                    if (fromHome) focusSearch()
                }
                // 🏠 홈 — 어떤 상황에서든(재생 중이어도) 순수 검색 대기 화면으로. 이미 검색화면이어도
                // 항상 눌리도록 NavBar 쪽에서 "현재 화면과 같으면 무시" 처리를 건너뛴다.
                "home" -> { embeddedPlayer?.close(); closeScreen(); resetToSearchHome() }
                else -> showScreen(target)
            }
        }
        settingsScreen?.let { it.requestClose { go() } } ?: go()
    }

    private fun focusSearch() {
        searchInput.requestFocus()
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            .showSoftInput(searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    private fun highlightNav(id: Int) =
        findViewById<View>(R.id.search_root).findViewById<com.cseini.byd.karaoke.ui.NavBarView>(R.id.navbar).select(id)

    /** 마이크 버튼 제스처 → 설정에서 매핑된 기능 실행. */
    private fun onMicButton(event: UsbMicButtons.Event) {
        val fn = when (event) {
            UsbMicButtons.Event.MIC_LONG -> settings.mapMicLong
            UsbMicButtons.Event.MIC_DOUBLE -> settings.mapMicDouble
            UsbMicButtons.Event.VOL_UP_DOUBLE -> settings.mapVolUpDouble
            UsbMicButtons.Event.VOL_DOWN_DOUBLE -> settings.mapVolDownDouble
        }
        runMappedFunction(fn)
    }

    private var voiceUsbPaused = false

    // postDelayed 콜백들 — onDestroy에서 정리를 위해 참조 유지
    private val voiceReleaseRunnable = Runnable { startVoice() }
    private val resumeUsbRunnable = Runnable { resumeUsbIfPaused() }
    private val sealionVoiceRunnable = Runnable { startVoiceInner(true) }

    /**
     * USB 마이크 버튼으로 음성검색 — HID 를 잡고 있으면 오디오가 막혀 목소리가 안 들어가는 마이크
     * (아토3 BYD-micTS02 등)를 위해, 버튼을 놓아 USB 오디오를 되찾은 뒤(복구 지연) 음성검색하고
     * 끝나면 다시 버튼 읽기를 재개한다. HID 를 안 잡는(씨라이언 등) 경우엔 그냥 바로 음성검색.
     */
    private fun startVoiceReleasingUsb() {
        val mic = usbMic
        if (mic != null && settings.micButtonControl && settings.nativeMicMode && mic.pauseForVoice("음성검색")) {
            voiceUsbPaused = true
            window.decorView.postDelayed(voiceReleaseRunnable, 900)            // USB 오디오 복구 대기
            window.decorView.postDelayed(resumeUsbRunnable, 30000)   // 안전장치: 오래 걸려도 재개
        } else {
            startVoice()
        }
    }

    // 버튼성 트리거(micevent·BYD 콜백·접근성 팝업감지)가 공유하는 단일 게이트 — 같은 누름이 두 경로로
    // 들어오거나(씨라이언 모드+micevent) 131/132 가 쌍으로 와도 음성검색은 5초에 1회. 노래 재생 중엔 무시.
    private var lastVoiceTrigger = 0L
    private fun startVoiceGated(source: String, sealion: Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        val dt = now - lastVoiceTrigger
        val playing = embeddedPlayer?.isPlayingSong == true
        // 듣는 중(오버레이 표시)이면 5초가 지났어도 재시작하지 않는다 — 순정마이크 900ms·씨라이언 TTS 2.2초 뒤에
        // 시작하는 경로에서 두 번째 신호가 인식 도중에 들어오는 것을 막는다.
        val listening = ::voiceOverlay.isInitialized && voiceOverlay.visibility == View.VISIBLE
        val pass = dt > 5_000L && !playing && !listening
        CrashLog.event(this, "voice gate src=$source dt=${dt}ms playing=$playing listening=$listening ${if (pass) "PASS" else "BLOCK"}")
        if (!pass) return
        lastVoiceTrigger = now
        cancelAutoPlay()
        if (sealion) startVoice(sealion = true) else startVoiceReleasingUsb()
    }

    /** 노래 재생(채점·녹음) 동안 USB 오디오를 쓰려고 HID 를 놓는다 — 순정 마이크 모드일 때만. */
    private fun pauseUsbForAudio(reason: String) {
        val mic = usbMic
        if (!voiceUsbPaused && mic != null && settings.micButtonControl && settings.nativeMicMode &&
            mic.pauseForVoice(reason)) {
            voiceUsbPaused = true
        }
    }

    private fun resumeUsbIfPaused() {
        if (voiceUsbPaused) { voiceUsbPaused = false; usbMic?.resumeAfterVoice() }
    }

    private fun runMappedFunction(fn: String) {
        when (fn) {
            // 음성검색: 노래 재생 중만 제외하고 어디서든(검색·채점·녹음함…) 동작
            "voice" -> if (embeddedPlayer?.isPlayingSong != true) { cancelAutoPlay(); startVoiceReleasingUsb() }
            // 뒤로: 채점 화면 → 검색(재생 중엔 무시), 그 외엔 열린 화면 닫기
            "back" -> if (embeddedPlayer?.remoteBack() != true && isScreenShowing) closeScreenChecked()
            "mute" -> embeddedPlayer?.remoteMuteToggle()
            "next" -> embeddedPlayer?.remoteNext()
            "stop" -> embeddedPlayer?.remoteStop()
            "pause" -> embeddedPlayer?.remotePauseToggle()
            "introjump" -> embeddedPlayer?.remoteIntroJump()
            "panel" -> usbMic?.sendPanelToggle()
            // "none" → 아무것도 안 함
        }
    }

    /** 뒷좌석 태블릿(세컨드스크린) 원격 명령 — HTTP 워커에서 불려 메인스레드로 넘긴다. */
    override fun runCommand(action: String, videoId: String, title: String) {
        runOnUiThread {
            when (action) {
                "play" -> if (videoId.isNotBlank()) { cancelAutoPlay(); embeddedPlayer?.play(videoId, title.ifBlank { "재생곡" }) }
                "close" -> embeddedPlayer?.close()   // 중지 → 헤드유닛도 검색화면으로
                "voice" -> startVoiceGated("tablet", settings.sealionMode)
                else -> runMappedFunction(action)   // pause / next / stop / mute
            }
        }
    }

    /** 세컨드스크린 음성검색 상태 노출(태블릿 표시용). autoClearMs 후 idle 로 되돌린다. */
    private fun ssVoice(s: String, autoClearMs: Long = 0) {
        com.cseini.byd.karaoke.share.SecondScreenState.publishVoice(s)
        if (autoClearMs > 0) window.decorView.postDelayed({
            if (com.cseini.byd.karaoke.share.SecondScreenState.voice == s) {
                com.cseini.byd.karaoke.share.SecondScreenState.publishVoice("idle")
            }
        }, autoClearMs)
    }

    /** 마이크 버튼 진단: 옵션을 안 켠 상태여도 임시 인스턴스로 신호를 읽어 보여준다. */
    private var diagTemp = false
    override fun onMicDiagStart(onLine: (String) -> Unit) {
        if (usbMic == null) {
            usbMic = UsbMicButtons(this) { action -> onMicButton(action) }
            diagTemp = true
        }
        usbMic?.onRaw = onLine
        usbMic?.start()
    }

    override fun onMicDiagStop() {
        usbMic?.onRaw = null
        if (diagTemp) { usbMic?.stop(); usbMic = null; diagTemp = false }
    }

    /** 마이크 버튼 학습: 진단과 같은 방식으로 리더를 빌려 쓰되 캡처 콜백만 단다. */
    override fun onMicLearnStart(onCapture: (Int, Int, String) -> Unit) {
        if (usbMic == null) {
            usbMic = UsbMicButtons(this) { action -> onMicButton(action) }
            diagTemp = true
        }
        usbMic?.onCapture = onCapture
        usbMic?.start()
    }

    override fun onMicLearnStop() {
        usbMic?.onCapture = null
        // 학습된 코드를 다시 읽도록 리더를 재시작(임시 인스턴스면 정리만)
        usbMic?.stop()
        if (diagTemp) { usbMic = null; diagTemp = false }
        syncPhysicalButtons()
    }

    override fun onThemeChanged() {
        reopenSettings = true
        recreate()
    }

    /** 설정 저장 즉시 반영 — 화면을 닫지 않아도 음성 버튼·물리버튼이 바로 적용된다. */
    override fun onSettingsSaved() {
        if (::settings.isInitialized) refreshVoiceUi()
        syncPhysicalButtons()
    }
    override fun onReplayRecording(item: com.cseini.byd.karaoke.data.RecordingItem) {
        embeddedPlayer?.let { closeScreen(); it.replayRecording(item) }
    }

    private val isScreenShowing: Boolean
        get() = ::embedScreen.isInitialized && embedScreen.visibility == View.VISIBLE

    /** 임베드 화면 띄우기(재생 중이면 먼저 닫는다). */
    private fun showScreen(which: String) {
        // 화면전환 버벅임 진단용 — 어느 단계가 오래 걸리는지 이벤트 로그에 구간별로 남긴다.
        // (RecordingStore·CrashLog·MixRecorder 수정 이후에도 2~3초가 남는다는 제보로 09-27 추가)
        val t0 = android.os.SystemClock.elapsedRealtime()
        fun lap(label: String) = CrashLog.event(this, "showScreen($which) $label +${android.os.SystemClock.elapsedRealtime() - t0}ms")
        cancelAutoPlay()
        if (embeddedPlayer?.isShowing == true) embeddedPlayer?.close()
        lap("cancelAutoPlay+closePlayer")
        closeScreen(toHome = false)   // 다른 탭으로 바로 가는 중 — 홈 목록은 홈으로 돌아올 때만 다시 읽는다
        lap("closeScreen done")
        // 화면 생성 실패 시 앱이 죽는 대신 에러 전문을 보여준다(원인 파악·제보용).
        runCatching {
            val layout = when (which) {
                "recordings" -> R.layout.activity_recordings
                "ranking" -> R.layout.activity_ranking
                else -> R.layout.activity_settings
            }
            val cached = screenViews.containsKey(layout)
            val v = screenView(layout)
            lap(if (cached) "view(cached)" else "inflate")
            embedScreen.addView(v)
            when (which) {
                "recordings" -> RecordingsScreen(v, this).also { it.refresh(); recordingsScreen = it; screenCleanup = { it.destroy(); recordingsScreen = null } }
                "ranking" -> RankingScreen(v, this).refresh()
                "settings" -> settingsScreen = SettingsScreen(v, this)
            }
            lap("screen ctor+refresh")
            embedScreen.visibility = View.VISIBLE
            // 탭 화면이 덮고 있는 동안 아래 홈은 숨긴다 — 안 보여도 매번 다시 계산·그리기를 해서 탭 이동이 느렸다.
            findViewById<View>(R.id.search_root).visibility = View.GONE
            lap("visible")
            lapFirstFrame(embedScreen) { lap(it) }
        }.onFailure { e ->
            closeScreen()
            val trace = e.stackTraceToString().take(4000)
            val tv = android.widget.TextView(this).apply {
                typeface = android.graphics.Typeface.MONOSPACE
                textSize = 11f
                setTextIsSelectable(true)
                setPadding(24, 16, 24, 16)
                text = trace
            }
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("⚠ 화면 열기 실패 — 이 내용을 복사해 제보해주세요")
                .setView(android.widget.ScrollView(this).apply { addView(tv) })
                .setPositiveButton("복사") { _, _ ->
                    val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", trace))
                    toast("복사되었습니다")
                }
                .setNegativeButton("닫기", null)
                .show()
        }
    }

    /** 화면이 실제로 계산(배치)되고 그려지기까지 걸린 시간 — 코드 단계 시간만으로는 체감 지연이 안 보였다. */
    private fun lapFirstFrame(v: View, lap: (String) -> Unit) {
        v.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                v.viewTreeObserver.removeOnPreDrawListener(this)
                lap("layout done")
                v.post { lap("first frame drawn") }
                return true
            }
        })
    }

    private fun closeScreen(toHome: Boolean = true) {
        val t0 = android.os.SystemClock.elapsedRealtime()
        fun lap(label: String) = CrashLog.event(this, "closeScreen $label +${android.os.SystemClock.elapsedRealtime() - t0}ms")
        screenCleanup?.invoke(); screenCleanup = null
        settingsScreen = null
        if (::embedScreen.isInitialized) {
            embedScreen.removeAllViews()
            if (toHome) {
                embedScreen.visibility = View.GONE
                val home = findViewById<View>(R.id.search_root)
                if (home.visibility != View.VISIBLE) { home.visibility = View.VISIBLE; lapFirstFrame(home) { lap("home $it") } }
            }
        }
        lap("cleanup+removeViews")
        // 설정에서 바꾼 값(물리버튼·API 키 등)을 닫는 즉시 화면에 반영한다.
        syncPhysicalButtons()
        lap("syncPhysicalButtons")
        if (toHome && ::settings.isInitialized) {
            refreshVoiceUi()
            lap("refreshVoiceUi")
            // 일반/노래방 모드를 바꿔 저장했으면 검색 결과 카드·홈 목록을 즉시 전환.
            refreshHistory()
            lap("refreshHistory")
            refreshHomeQueue()
            lap("refreshHomeQueue")
            applySearchMode()
            lap("applySearchMode")
        }
    }

    /** 설정의 일반/노래방 모드를 검색 결과 형식·홈 섹션에 즉시 반영. */
    private fun applySearchMode() {
        if (!::settings.isInitialized || !::results.isInitialized) return
        val general = settings.generalYoutube
        adapter.setGeneral(general)
        results.layoutManager = if (general) GridLayoutManager(this, resultColumns()) else LinearLayoutManager(this)
        findViewById<View>(R.id.ranking_section).visibility = if (general) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.history_title).text = if (general) "최근 재생한 영상" else "최근 부른 노래"
    }

    private lateinit var settings: SettingsStore
    private lateinit var queue: QueueStore
    private lateinit var recordings: RecordingStore
    private lateinit var playHistory: com.cseini.byd.karaoke.data.PlayHistoryStore
    private lateinit var repo: YouTubeRepository
    private lateinit var voice: VoiceSearch

    private lateinit var searchInput: android.widget.AutoCompleteTextView
    private var searchJob: kotlinx.coroutines.Job? = null
    private var inFlightQuery: String? = null   // 진행 중인 검색어(같은 검색 중복 재시작 방지)
    private var resultsLayoutGeneral: Boolean? = null   // results 에 마지막으로 적용한 레이아웃 모드(불필요한 재할당 방지)
    private var autoPlayAfterSearch = false    // 이번 검색 결과 첫 곡을 자동 재생할지(음성 트리거)
    private val searchDebounce = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingSearch: Runnable? = null
    private lateinit var status: TextView
    private lateinit var results: RecyclerView
    private lateinit var connectStatus: TextView
    private lateinit var historySection: View
    private lateinit var historyEmpty: TextView
    private lateinit var voiceOverlay: View
    private lateinit var voiceIcon: TextView
    private lateinit var voiceText: TextView
    private lateinit var voiceSub: TextView
    private lateinit var voiceLevel: android.widget.ProgressBar
    private lateinit var voiceLevelHint: TextView
    private lateinit var autoplayOverlay: View
    private lateinit var autoplayTitle: TextView
    private lateinit var autoplayCount: TextView
    private lateinit var autoplayLeft: View
    private lateinit var autoplayRight: View
    private var pendingAutoPlay = false          // 음성 검색 결과가 오면 첫 곡 자동재생 대기
    private var gboardVoicePending = false        // Gboard 마이크 클릭 후 들어올 텍스트는 음성 결과(자동재생 대상)
    private val autoPlayHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var autoPlayRunnable: Runnable? = null

    // Gboard 마이크가 쓰는 액티비티 방식 STT 결과 수신(백그라운드 음성인식이 없는 유닛용).
    // 반드시 프로퍼티 초기화 시점에 등록해야 한다(startVoice 안에서 늦게 등록하면 IllegalStateException).
    private val sttLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val text = result.data
            ?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()?.trim().orEmpty()
        hideVoiceOverlay()
        // 취소·빈 결과는 사용자 취소로 본다(구글 UI 를 이미 봤으므로 Gemini 로 체이닝하지 않는다).
        if (text.isNotEmpty()) {
            searchInput.setText(text)
            pendingSearch?.let { searchDebounce.removeCallbacks(it) }
            pendingAutoPlay = true
            doSearch()
        }
    }
    private val adapter = ResultAdapter(
        onReserve = { recordSearch(); reserve(it) },
        onPlayNow = { item ->
            if (item.videoId.isBlank()) {
                // 차트 목록(제목·가수만 있고 반주 videoId 는 아직 없음) — 골랐을 때 그제서야 검색한다.
                // 목록 단계에서 50곡을 한꺼번에 검색하면 짧은 시간에 요청이 몰려 유튜브에 봇으로
                // 보일 위험이 있다(keyless 는 검색결과 페이지를 직접 긁는 방식이라).
                chartAutoPlay = true   // 검색 결과가 오면 목록만 보여주지 말고 1위 곡을 바로 재생한다.
                searchInput.setText(listOf(item.title, item.channel).filter { it.isNotBlank() }.joinToString(" "))
                doSearch()
            } else { recordSearch(); playNow(item) }
        },
    )
    // 차트에서 고른 곡 검색 — 결과 목록만 보여주지 않고 최상위 결과를 바로 재생한다(doSearch 에서 소비).
    private var chartAutoPlay = false
    private val historyAdapter = HistoryAdapter(
        onPlay = { pickPlayOrReplay(it) },
        onScore = { showScoreReview(it) },
        onDelete = { item ->
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("최근 목록에서 삭제")
                .setMessage("'${item.title}'을(를) 최근 목록에서 지울까요?")
                .setPositiveButton("삭제") { _, _ -> playHistory.removeByVideoId(item.videoId); refreshHistory() }
                .setNegativeButton("취소", null)
                .show()
        },
    )
    // 랭킹(홈 하단): 채점된 녹음을 점수순으로. 카드 탭=부르기.
    private val rankingAdapter = HistoryAdapter(
        onPlay = { pickPlayOrReplay(it) },
        onScore = { showScoreReview(it) },
        ranked = true,
    )
    private lateinit var rankingEmpty: TextView

    /** 카드 탭 — 그 곡의 내 녹음이 있으면 부르기/다시듣기 선택, 없으면 바로 부르기. */
    private fun pickPlayOrReplay(item: com.cseini.byd.karaoke.data.PlayHistoryItem) {
        val rec = recordings.all().firstOrNull { it.videoId == item.videoId && java.io.File(it.path).exists() }
        val tiles = ArrayList<Tile>()
        tiles.add(Tile("🎤", "부르기") { playNow(QueueItem(item.videoId, item.title)) })
        if (rec != null) tiles.add(Tile("▶️", "내 녹음\n다시듣기") { onReplayRecording(rec) })
        tiles.add(Tile("🗑️", "목록에서\n삭제") {
            playHistory.removeByVideoId(item.videoId)
            val recs = recordings.all().filter { it.videoId == item.videoId }
            if (recs.isNotEmpty()) recordings.removeItems(recs)
            refreshHistory()
            toast("목록에서 삭제했어요")
        })
        tileMenu(this, item.title, tiles)
    }

    /** 최근곡 카드의 점수 배지 탭 → 그 곡의 채점 심사평(항목별)을 보여준다. */
    private fun showScoreReview(item: com.cseini.byd.karaoke.data.PlayHistoryItem) {
        val body = item.breakdown?.takeIf { it.isNotBlank() }
            ?: "이 곡의 심사평이 없어요.\n(이 버전으로 업데이트한 뒤 새로 부른 곡부터 심사평이 남습니다.)"
        AlertDialog.Builder(this)
            .setTitle("🎯 ${item.score}점 심사평")
            .setMessage(body)
            .setPositiveButton("닫기", null)
            .show()
    }

    // 홈 화면 예약 목록(폰 리모컨으로 넣은 곡이 바로 보이게)
    private lateinit var homeQueueSection: View
    private lateinit var homeQueueTitle: TextView
    private val homeQueueAdapter = HomeQueueAdapter(
        onPlay = { queue.removeByVideoId(it.videoId); playNow(it) },
        onDelete = { queue.removeByVideoId(it.videoId); refreshHomeQueue() },
    )
    private val queuePoll = object : Runnable {
        override fun run() {
            refreshHomeQueue()
            refreshConnectStatus()
            searchDebounce.postDelayed(this, 5000)
        }
    }

    /** 연결 상태 뱃지 — 새 하트비트 없이, 이미 도는 폴링(예약 /queue, 세컨드스크린 /now)의
     *  마지막 요청 시각을 재활용해 "지금 붙어 있는지"를 판단한다. */
    private fun refreshConnectStatus() {
        val now = System.currentTimeMillis()
        val reserveOn = now - com.cseini.byd.karaoke.share.ReserveServer.lastReserveAt < 10_000
        val screenOn = now - com.cseini.byd.karaoke.share.ReserveServer.lastScreenAt < 10_000
        val parts = ArrayList<String>()
        if (reserveOn) parts.add("📱 예약 연결됨")
        if (screenOn) parts.add("🖥 세컨드스크린 연결됨")
        if (parts.isEmpty()) {
            connectStatus.visibility = View.GONE
        } else {
            connectStatus.text = parts.joinToString(" · ")
            connectStatus.visibility = View.VISIBLE
        }
    }

    /** 예약 목록 갱신 — 서버(폰)가 SharedPreferences 에 넣으므로 reload 후 읽는다. */
    private fun refreshHomeQueue() {
        if (!::homeQueueSection.isInitialized) return
        queue.reload()
        val items = queue.all()
        // 차량에선 스크롤 조작이 위험 → 플로팅엔 다음 6곡까지만, 총 개수는 제목에.
        // 좁은 창에서는 홈을 다 가리지 않게 2곡까지만.
        val shown = if (com.cseini.byd.karaoke.ui.WindowShape.narrow(this)) 2 else 6
        homeQueueAdapter.submit(items.take(shown))
        homeQueueTitle.text = if (items.size > shown) "🎫 예약된 곡 ${items.size} (다음 ${shown}곡)"
            else "🎫 예약된 곡 ${items.size}"
        val general = settings.generalYoutube
        homeQueueSection.visibility = if (items.isEmpty() || general) View.GONE else View.VISIBLE
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        season = com.cseini.byd.karaoke.ui.Season.current(this)
        if (season.style != 0) theme.applyStyle(season.style, true)
        super.onCreate(savedInstanceState)
        android.util.Log.d("NOTICE", com.cseini.byd.karaoke.Notice.TEXT)
        setContentView(R.layout.activity_main)

        // 튕김 추적: 진짜 크래시(crash.txt)만 팝업으로 표시. '비정상 종료(재시작)' 팝업은
        // BYD 분할화면 리사이즈가 매번 Activity 를 재생성해 오탐이 잦아 제거(이벤트 로그엔 계속 남김).
        CrashLog.install(this)
        CrashLog.takeCrash(this)?.let {
            // 다이얼로그로 소비되면 crash.txt 가 삭제돼 '로그 보내기'에 크래시가 빠진다 → events.log 에도 남긴다.
            CrashLog.event(this, "CRASH(이전실행) " + it.replace("\n", " ⏎ ").take(3000))
            showIncidentDialog("⚠ 이전 실행이 크래시로 종료됐어요", it)
        }
        CrashLog.event(this, "onCreate saved=${savedInstanceState != null} ${cfgSnapshot()}")
        // DiLink 버전/차종 자동 감지용 — 씨라이언(DiLink5)이면 USB 마이크 버튼 기능을 자동 비활성화하기 위한 데이터.
        runCatching {
            CrashLog.event(this, "build model=${android.os.Build.MODEL} product=${android.os.Build.PRODUCT} device=${android.os.Build.DEVICE} brand=${android.os.Build.BRAND} manuf=${android.os.Build.MANUFACTURER}")
        }

        settings = SettingsStore(this)
        queue = QueueStore(this)
        recordings = RecordingStore(this)
        playHistory = com.cseini.byd.karaoke.data.PlayHistoryStore(this)
        // 기존 사용자: 재생 기록이 비어 있으면 기존 녹음 목록에서 최근 부른 노래를 1회 이관.
        playHistory.seedIfEmpty(
            recordings.all().distinctBy { it.videoId }
                .map { com.cseini.byd.karaoke.data.PlayHistoryItem(it.videoId, it.title, it.at, it.score) }
        )
        repo = YouTubeRepository()
        voice = VoiceSearch(this, settings)
        embeddedPlayer = EmbeddedPlayer(
            this, settings, recordings, playHistory,
            onClose = { resetToSearchHome() },
            onRepeatedFailure = { onRepeatedPlayFailure() },
            onSongStart = { pauseUsbForAudio("노래재생") },   // 순정 마이크: 노래 중 채점·녹음 오디오 확보
            onSongEnd = { resumeUsbIfPaused() },              // 노래 끝 → 버튼 읽기 재개
        )

        searchInput = findViewById(R.id.search_input)
        status = findViewById(R.id.status)
        status.doAfterTextChanged { status.visibility = if (it.isNullOrBlank()) View.GONE else View.VISIBLE }
        status.visibility = View.GONE
        historySection = findViewById(R.id.history_section)
        historyEmpty = findViewById(R.id.history_empty)
        voiceOverlay = findViewById(R.id.voice_overlay)
        voiceIcon = findViewById(R.id.voice_icon)
        voiceText = findViewById(R.id.voice_text)
        voiceSub = findViewById(R.id.voice_sub)
        voiceLevel = findViewById(R.id.voice_level)
        voiceLevelHint = findViewById(R.id.voice_level_hint)
        autoplayOverlay = findViewById(R.id.autoplay_overlay)
        autoplayTitle = findViewById(R.id.autoplay_title)
        autoplayCount = findViewById(R.id.autoplay_count)
        autoplayLeft = findViewById(R.id.autoplay_left)
        autoplayRight = findViewById(R.id.autoplay_right)
        // 좌측 = 취소하고 다시 음성검색 / 우측 = 취소만
        autoplayLeft.setOnClickListener { cancelAutoPlay(); startVoiceReleasingUsb() }
        autoplayRight.setOnClickListener { cancelAutoPlay(); status.text = "자동 재생을 취소했습니다." }
        voiceOverlay.setOnClickListener { cancelVoice() }

        results = findViewById(R.id.results)
        results.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }
        findViewById<RecyclerView>(R.id.history).adapter = historyAdapter
        rankingEmpty = findViewById(R.id.ranking_empty)
        season.decor?.let { decor ->
            intArrayOf(R.id.history_title, R.id.ranking_title).forEachIndexed { i, id -> findViewById<TextView>(id).apply {
                val icon = android.graphics.drawable.BitmapDrawable(resources, com.cseini.byd.karaoke.ui.Art.get(context, decor.titles[i % decor.titles.size]))
                val side = (24 * resources.displayMetrics.density).toInt()
                icon.setBounds(0, 0, side * icon.intrinsicWidth / icon.intrinsicHeight, side)
                setCompoundDrawablesRelative(icon, null, null, null)
                compoundDrawablePadding = (6 * resources.displayMetrics.density).toInt()
                setShadowLayer(8f, 0f, 1f, 0xCC000000.toInt())
            } }
            for (id in intArrayOf(R.id.status, R.id.history_empty, R.id.ranking_empty)) findViewById<TextView>(id).apply {
                setTextColor(themeColor(R.attr.tj_text_primary))
                setShadowLayer(8f, 0f, 1f, 0xCC000000.toInt())
            }
            findViewById<View>(R.id.search_bar).foreground = decor.searchFrame.drawable(this, 0)
        }
        findViewById<RecyclerView>(R.id.ranking).adapter = rankingAdapter
        applyHomeSizing()
        homeQueueSection = findViewById(R.id.home_queue_section)
        homeQueueTitle = findViewById(R.id.home_queue_title)
        findViewById<RecyclerView>(R.id.home_queue).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.homeQueueAdapter
        }

        findViewById<Button>(R.id.btn_voice).setOnClickListener { startVoiceReleasingUsb() }
        findViewById<Button>(R.id.btn_reserve_server).setOnClickListener { showReserveServer() }
        findViewById<Button>(R.id.btn_chart).setOnClickListener { showChartPicker() }
        embedScreen = findViewById(R.id.embed_screen)
        // 네비바(녹음함/랭킹/설정)는 Activity 대신 화면 안 오버레이로 전환 → 분할화면 유지.
        NavBar.wireEmbedded(window.decorView, "search") { onNavigate(it) }
        // [예약 서버 / 세컨드스크린]은 '폰·태블릿 연결' 하나로 묶는다.
        findViewById<Button>(R.id.btn_connect).setOnClickListener { showConnectMenu() }
        connectStatus = findViewById(R.id.connect_status)

        val btnClear = findViewById<Button>(R.id.btn_clear)
        btnClear.setOnClickListener {
            searchInput.setText("")
            status.text = DEFAULT_HINT
            showHistory()
        }

        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { recordSearch(); hideKeyboard(); doSearch(); true } else false
        }
        // 최근 검색어 드롭다운 — 글자를 치면(자동 필터 임계값을 크게 둬) 뜨지 않고, 빈 입력창에 포커스·터치할 때만 직접 띄운다.
        val recentAdapter = SearchHistoryAdapter(this)
        searchInput.setAdapter(recentAdapter)
        searchInput.threshold = 1000
        searchInput.setDropDownBackgroundDrawable(android.graphics.drawable.ColorDrawable(themeColor(R.attr.tj_panel_light)))
        fun showRecentSearches() {
            if (searchInput.text.isNotEmpty()) return
            val recent = com.cseini.byd.karaoke.data.SearchHistoryStore.recent(this)
            if (recent.isEmpty()) return
            recentAdapter.replace(recent)
            searchInput.post {
                if (!isFinishing && !isDestroyed && searchInput.isAttachedToWindow &&
                    searchInput.hasFocus() && searchInput.text.isEmpty()
                ) runCatching { searchInput.showDropDown() }
            }
        }
        searchInput.setOnFocusChangeListener { _, focused -> if (focused) showRecentSearches() }
        searchInput.setOnClickListener { showRecentSearches() }
        recentAdapter.onFill = { q ->
            searchInput.setText(q)
            searchInput.setSelection(q.length)
            searchInput.dismissDropDown()
        }
        searchInput.setOnItemClickListener { _, _, pos, _ ->
            val q = recentAdapter.getItem(pos) ?: return@setOnItemClickListener
            if (q == SearchHistoryAdapter.CLEAR_ALL) {
                com.cseini.byd.karaoke.data.SearchHistoryStore.clear(this)
                recentAdapter.replace(emptyList()); searchInput.dismissDropDown()
                return@setOnItemClickListener
            }
            searchInput.setText(q)
            searchInput.setSelection(q.length)
            pendingSearch?.let { searchDebounce.removeCallbacks(it) }
            recordSearch()
            hideKeyboard()
            doSearch()
        }
        // 타이핑마다 자동 검색(디바운스) — 비슷한 곡이 바로 위에 뜨도록.
        // 한글은 조합 중에도 매 글자 변경이 오고 검색 한 번이 결과 페이지 통째(수백 KB)라,
        // 간격이 짧으면 버려질 요청이 회선을 먹어 정작 누른 검색이 밀린다.
        searchInput.doAfterTextChanged { text ->
            _sealionGuide?.hide()
            val q = text?.toString()?.trim().orEmpty()
            // Gboard 음성이 넣은 텍스트면 자동재생을 취소하지 않고 첫곡 자동재생을 예약한다(설정 켜졌으면 doSearch 가 실행).
            // 직접 타이핑이면 자동재생 취소(매 글자 자동재생 방지).
            if (gboardVoicePending && q.isNotEmpty()) {
                pendingAutoPlay = true
            } else {
                cancelAutoPlay()
            }
            btnClear.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
            if (q.isEmpty() && searchInput.hasFocus()) showRecentSearches()
            pendingSearch?.let { searchDebounce.removeCallbacks(it) }
            if (q.length >= 2) {
                pendingSearch = Runnable { doSearch() }.also { searchDebounce.postDelayed(it, 1200) }
            }
        }

        ensureMicPermission()
        if (!settings.keylessSearch && !settings.hasApiKey()) {
            status.text = "먼저 [설정]에서 API 키를 입력하거나 '키 없이 검색'을 켜세요."
        }
        // 앱 시작 시 새 버전이 있으면 토스트로 알림만(자동 설치 안 함 — 설정에서 수동 설치).
        checkOtaUpdate()

        // USB 마이크·휠 버튼 제어는 설정 옵션(기본 꺼짐). 실제 시작/중지는 onWindowFocusChanged 에서
        // 설정값에 따라 처리(권한 다이얼로그가 포커스 전이로 닫히는 문제 + 옵트인 즉시 반영).

        // 비공식 써드파티 앱 고지 동의(최초 1회, 닫기 불가) → 통과 후 정회원 인증 → 그 다음 운행 경고(차단된 사람은 경고를 볼 필요가 없다).
        ThirdPartyConsent.gate(this, settings) {
            CafeGate.run(this) {
                if (savedInstanceState == null) ThirdPartyConsent.drivingWarning(this) {}
            }
        }
        if (reopenSettings) { reopenSettings = false; showScreen("settings") }
        // 설정·녹음함 화면 레이아웃 미리 인플레이트(백그라운드) — 첫 열기 1.8초 지연 제거.
        prewarmScreens()

        // 예약 서버(폰 리모컨) 상시 기동 — "끄기" 개념 없이 앱이 떠 있는 동안 항상 켜둔다.
        // 세컨드스크린도 같은 HTTP 데몬을 쓰므로 settings.secondScreen 이면 onResume 에서 enableScreen().
        // 접속 이벤트 콜백(onReserveConnected/onScreenConnected)은 QR 다이얼로그를 여는 지점마다
        // 그때그때 지역적으로 설정한다(설정 화면에도 같은 QR을 여는 곳이 있어, 실제로 떠 있는
        // 다이얼로그를 정확히 닫으려면 전역 고정 콜백보다 그쪽이 맞다).
        com.cseini.byd.karaoke.share.ReserveServer.start(this, this)

        // 접근성(마이크 버튼)에서 넘어온 음성검색 요청(콜드 스타트)
        if (intent?.action == KeyCatcherService.ACTION_VOICE) {
            val sealion = intent.getBooleanExtra("sealion", false)
            searchInput.post { startVoiceGated("a11y", sealion) }
        }
        // 음성 비서(PlayQueryReceiver)가 고른 곡 — 콜드 스타트. 화면 회전 등 재생성에서는 다시 시작하지 않는다.
        if (savedInstanceState == null) handlePlayItemIntent(intent)
    }

    /** PlayQueryReceiver 가 고른 곡을 노래방 화면에서 바로 시작한다. */
    private fun handlePlayItemIntent(i: Intent?): Boolean {
        if (i?.action != PlayQueryReceiver.ACTION_PLAY_ITEM) return false
        val id = i.getStringExtra("videoId") ?: return true
        val title = i.getStringExtra("title").orEmpty()
        CrashLog.event(this, "외부 호출 곡 시작 v=$id '${title.take(30)}'")
        searchInput.post { playNow(QueueItem(id, title)) }
        return true
    }

    /** 접근성 서비스(휠 버튼 감지)가 실제로 켜져 있는지. */
    private fun isKeyCatcherEnabled(): Boolean {
        val cur = runCatching {
            android.provider.Settings.Secure.getString(
                contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
        }.getOrDefault("")
        return KeyCatcherService.listedIn(cur, android.content.ComponentName(this, KeyCatcherService::class.java))
    }

    /** 키 감지 접근성 서비스를 자동 활성화 시도. 권한·결과를 토스트로 눈에 보이게 알린다. */
    private fun enableKeyCatcher() {
        val comp = android.content.ComponentName(this, KeyCatcherService::class.java).flattenToString()
        val hasPerm = ContextCompat.checkSelfPermission(
            this, Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) {
            // 이 유닛엔 권한이 없어 자동설정 불가 — 접근성은 사용자가 켜야 한다.
            // 설정을 켰는데 서비스가 꺼져 있으면 조용히 실패하지 말고 알려준다(원인 파악 불가 방지).
            android.util.Log.i("karaoke-keys", "WRITE_SECURE_SETTINGS 없음 — 수동 활성 필요: $comp")
            if (!isKeyCatcherEnabled() && !keyCatcherWarned) {
                keyCatcherWarned = true
                toast("휠 버튼을 쓰려면 '접근성'에서 노래방 키 감지를 켜야 합니다")
            }
            return
        }
        val cur = android.provider.Settings.Secure.getString(
            contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        if (KeyCatcherService.listedIn(cur, android.content.ComponentName(this, KeyCatcherService::class.java))) return   // 이미 켜짐
        runCatching {
            android.provider.Settings.Secure.putString(
                contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                if (cur.isBlank()) comp else "$cur:$comp"
            )
            android.provider.Settings.Secure.putInt(
                contentResolver, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1
            )
        }.onFailure { android.util.Log.i("karaoke-keys", "접근성 켜기 실패: ${it.message}") }
    }

    /** 앱 시작 시 새 버전이 있으면 토스트로 알려준다(다운로드·설치는 설정에서 수동). */
    /**
     * 앱 시작 시 새 버전이 있으면 설정을 거치지 않고 바로 받도록 안내한다.
     * (설정 화면이 크래시하는 버전이 배포됐을 때도 업데이트 경로가 살아있어야 한다 — v4.16 교훈)
     */
    private fun checkOtaUpdate() {
        lifecycleScope.launch {
            // 시동 직후에는 인터넷이 늦게 붙어 첫 확인이 실패하기 쉽다 — 확인하지 못했을 때만 간격을 두고 다시 확인한다.
            var checked: UpdateManager.Release? = null
            for (d in longArrayOf(0L, 4_000L, 8_000L, 15_000L)) {
                kotlinx.coroutines.delay(d)
                val r = UpdateManager.check()
                if (r.isSuccess) { checked = r.getOrNull(); break }
            }
            val release = checked ?: return@launch
            // 긴급(유튜브 재생 깨짐 등) 여부 확인 — 랜딩 min.json 기준
            val min = UpdateManager.fetchMinVersion()
            val urgent = UpdateManager.isBelow(min?.minVersion)
            // 이미 이 버전을 안내했으면(설치가 안 붙는 유닛 등) 매 실행마다 다시 띄우지 않는다. 긴급이면 항상.
            if (!urgent && release.version == settings.lastPromptedUpdate) return@launch
            if (!urgent && com.cseini.byd.karaoke.update.RelayUpdates.handlesPrompt(this@MainActivity)) return@launch
            // '와이파이에서만 업데이트'인데 아직 와이파이가 아니면 알리지 않는다 — 핫스팟이 늦게 붙는 경우를 위해 잠시 기다려 보고, 안 붙으면 다음 실행 때.
            if (!urgent) for (d in longArrayOf(4_000L, 8_000L, 15_000L)) {
                if (!com.cseini.byd.karaoke.update.UpdateFlow.wifiBlocked(this@MainActivity)) break
                kotlinx.coroutines.delay(d)
            }
            if (!urgent && com.cseini.byd.karaoke.update.UpdateFlow.wifiBlocked(this@MainActivity)) return@launch
            if (isFinishing || isDestroyed) return@launch
            settings.lastPromptedUpdate = release.version
            val b = androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                .setTitle(if (urgent) "⚠ 필수 업데이트 v${release.version}" else "🔔 새 버전 v${release.version}")
                .setMessage(
                    (if (release.notes.isNotBlank()) "이번 변경 내용\n${release.notes}\n\n" else "") +
                        if (urgent) (min?.message?.takeIf { it.isNotBlank() }
                            ?: "유튜브 재생 문제로 지금 업데이트해야 정상 작동합니다.")
                        else "지금 업데이트할까요? (다운로드부터 재시작까지 자동으로 진행됩니다)",
                )
                .setPositiveButton("업데이트") { _, _ -> startOtaDownload(release) }
            if (!urgent) b.setNegativeButton("나중에", null) else b.setCancelable(false)
            val dlg = b.show()
            // 필수 업데이트는 버튼을 눌러도 안내창이 닫히지 않게 — 설치가 실패해도 앱을 쓸 수 없는 채로 다시 누를 수 있다.
            if (urgent) dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener { startOtaDownload(release, allowOnce = true) }
        }
    }

    /** 재생 추출이 연속 실패(유튜브 방식 변경 의심) → 즉시 업데이트 확인·안내. */
    private var ytFailNotified = false
    override fun onRepeatedPlayFailure() {
        if (ytFailNotified) return
        ytFailNotified = true
        lifecycleScope.launch {
            val release = UpdateManager.checkForUpdate()
            androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                .setTitle("재생에 반복 실패했어요")
                .setMessage(
                    if (release != null)
                        "유튜브 재생 방식이 바뀐 것 같아요. 업데이트하면 해결될 수 있어요."
                    else "유튜브 재생 방식이 바뀐 것 같아요. 잠시 후 자동으로 고쳐진 버전이 올라옵니다.",
                )
                .apply {
                    if (release != null) setPositiveButton("업데이트") { _, _ ->
                        lifecycleScope.launch { if (!com.cseini.byd.karaoke.update.RelayUpdates.open(this@MainActivity)) startOtaDownload(release) }
                    }.setNegativeButton("닫기", null)
                    else setPositiveButton("확인", null)
                }
                .show()
        }
    }

    private fun startOtaDownload(release: UpdateManager.Release, allowOnce: Boolean = false) {
        com.cseini.byd.karaoke.update.UpdateFlow.start(this, release, allowOnce)
    }

    // 재생 화면에서 점수 탭 → 검색 홈으로 돌아오면 히스토리 화면을 보여준다.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 마이크 버튼(접근성)이 부른 음성검색 — 이미 실행 중일 때.
        if (intent.action == KeyCatcherService.ACTION_VOICE) {
            val sealion = intent.getBooleanExtra("sealion", false)
            searchInput.post { startVoiceGated("a11y", sealion) }
            return
        }
        if (handlePlayItemIntent(intent)) return
        resetToSearchHome()
    }

    override fun onResume() {
        super.onResume()
        // 켜 둔 채 계절 테마 기간이 바뀌었으면 쉬고 있을 때 갈아입는다.
        if (com.cseini.byd.karaoke.ui.Season.current(this) != season && embeddedPlayer?.isShowing != true && !isScreenShowing &&
            voiceOverlay.visibility != View.VISIBLE && autoplayOverlay.visibility != View.VISIBLE
        ) { recreate(); return }
        com.cseini.byd.karaoke.ui.Season.refresh(this)
        CafeGate.onResume(this)
        InquiryNotice.check(this) {
            embeddedPlayer?.isShowing == true || voiceOverlay.visibility == View.VISIBLE || autoplayOverlay.visibility == View.VISIBLE
        }
        // 설치 권한을 켜고 설정에서 돌아온 경우, 미뤄둔 업데이트 설치를 자동 재개
        UpdateManager.retryPendingInstall(this)
        refreshHistory()
        searchDebounce.removeCallbacks(queuePoll)
        searchDebounce.post(queuePoll)   // 폰 예약이 바로 보이도록 주기 갱신
        // 히스토리(초기 화면)를 보고 있으면 이전 검색/카운트다운 안내 잔상은 지운다.
        if (results.visibility != View.VISIBLE) status.text = DEFAULT_HINT
        refreshVoiceUi()
        // 뒷좌석 태블릿 세컨드스크린(lab): 켜둔 사용자면(설정) host 연결 + 프로세스 보호 FGS.
        // 서버(예약·세컨드스크린 공용 HTTP 데몬) 자체는 onCreate 에서 이미 상시 기동돼 있다.
        if (settings.secondScreen) {
            com.cseini.byd.karaoke.share.ReserveServer.enableScreen(this, this)
            com.cseini.byd.karaoke.media.KeepAliveService.start(this)
        }
        // 웹페이지(브라우저)에서 카페 정회원 인증을 끝내고 돌아왔을 때 복구 — 설정 화면이 열려 있으면 한 번 더 확인.
        settingsScreen?.recoverCafeAuth()
        // 접근성이 꺼져 있으면(키보드 마이크 자동클릭용) dadb(ADB)로 한 번 켜본다.
        // 유닛이 접근성 설정 UI 를 막아 사용자가 직접 못 켜는 경우 대비. 실패해도 무해.
        if (BuildConfig.FLAVOR == "lab" && KeyCatcherService.instance == null && !a11yTried) {
            a11yTried = true
            kotlin.concurrent.thread { UpdateManager.enableAccessibilityViaAdb(this@MainActivity) }
        }
        // 차량이 부팅 때 기본키보드를 자기 것으로 되돌린다(테스터: 재시동 후 Gboard 아님). Gboard 음성 모드면
        // 앱 시작 때마다 기본키보드가 Gboard 가 아니면 ADB 로 다시 지정한다(설치돼 있을 때만, 없으면 무해).
        if (BuildConfig.FLAVOR == "lab" && settings.googleSttPreferred && !gboardEnsured) {
            gboardEnsured = true
            kotlin.concurrent.thread { UpdateManager.ensureGboardDefault(this@MainActivity) }
        }
        // BYD 마이크 서비스 bind — USB 를 직접 못 여는 유닛(씨라이언)에서 BYD(시스템·USB권한)가
        // 대신 읽은 마이크 버튼 이벤트를 콜백으로 받는다. 현재는 계측 단계.
        // ⚠️ prod 상시 bind 는 일부 유닛(아토3)에서 음성인식 오디오 캡처를 깨뜨렸다(v5.13 회귀).
        // 오디오 간섭 없이 버튼 콜백만 받는 방법을 lab 에서 확정하기 전까지 prod 는 bind 하지 않는다.
        if (BuildConfig.FLAVOR == "lab") {
            if (bydBridge == null) bydBridge = BydMicBridge(this) { runOnUiThread { startVoiceGated("bydbridge", settings.sealionMode) } }
            bydBridge?.bind()
        }
        // BYD 시스템의 마이크 버튼 브로드캐스트(micevent) 수신 — DiLink5(com.byd.sing) 유닛에서 USB 권한 없이
        // 버튼이 된다(D1 실증: KEY 131/132). DiLink3(minikaraoke) 등 신호가 없는 유닛에선 아무 일도 없으므로
        // 모든 플레이버에서 등록한다. (오디오 캡처를 깨뜨렸던 건 위 AIDL bind 이지 이 수신기가 아니다)
        if (bydMicEventReceiver == null) {
            bydMicEventReceiver = BydMicEventReceiver(settings) { code ->
                runOnUiThread { startVoiceGated("micevent:$code", settings.sealionMode) }
            }
            val filter = android.content.IntentFilter().apply {
                BydMicEventReceiver.ACTIONS.forEach { addAction(it) }
            }
            val reg = runCatching {
                ContextCompat.registerReceiver(this, bydMicEventReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            }
            CrashLog.event(
                this,
                "bydmicevent 등록=" + (if (reg.isSuccess) "ok" else "실패 " + reg.exceptionOrNull()?.message) +
                    " actions=" + BydMicEventReceiver.ACTIONS.size,
            )
            if (reg.isFailure) bydMicEventReceiver = null
        }

        // 씨라이언7 모드: 접근성이 이미 켜져 있어도(운영자 유닛) 오버레이 권한은 별도로 필요하다.
        // TTS 는 미리 초기화해 첫 버튼 누름이 무음이 되지 않게 하고, 권한·엔진 상태를 계측한다.
        if (settings.sealionMode) {
            sealionGuide()
            if (!sealionAppopsTried && !android.provider.Settings.canDrawOverlays(this)) {
                sealionAppopsTried = true
                kotlin.concurrent.thread { UpdateManager.grantOverlayViaAdb(this@MainActivity) }
            }
            window.decorView.postDelayed({
                CrashLog.event(
                    this,
                    "sealion tts=" + (if (sealionGuide().ttsReady) "OK" else "FAIL") +
                        " overlay=" + sealionGuide().canOverlay,
                )
            }, 1500)
        }
    }

    private var a11yTried = false
    private var gboardA11yGuided = false   // Gboard 모드에서 접근성 설정 안내를 한 번만 열도록
    private var gboardEnsured = false      // 기본키보드 Gboard 재지정을 앱 켤 때 한 번만
    private var sealionAppopsTried = false
    private var bydBridge: BydMicBridge? = null
    private var bydMicEventReceiver: BydMicEventReceiver? = null

    // 씨라이언7 모드 안내(소리 + 팝업 위 띠). 필요할 때 지연 생성.
    private var _sealionGuide: SealionGuide? = null
    private fun sealionGuide(): SealionGuide {
        if (_sealionGuide == null) _sealionGuide = SealionGuide(this)
        return _sealionGuide!!
    }

    /**
     * 음성 버튼 노출 조건: Gemini 키가 있거나, 시스템/Gboard 음성인식이 가능하면 켠다.
     * (Gboard STT 는 Gemini 키 없이도 되므로, 키가 없다고 버튼을 숨기면 그걸 못 쓴다.)
     * 설정 화면이 같은 창의 오버레이라 닫아도 onResume 이 안 불리므로,
     * 설정을 닫을 때도 호출해야 '키를 넣고 저장했는데 버튼이 안 나오는' 문제가 없다.
     */
    private fun refreshVoiceUi() {
        val g = settings.geminiApiKeys().isNotEmpty()
        val s = android.speech.SpeechRecognizer.isRecognitionAvailable(this)
        val a = voice.activitySttIntent() != null
        CrashLog.event(this, "voice.avail gemini=$g sys=$s activity=$a")   // 어느 STT 가 있는지 원격 확인
        // Gboard 음성입력 경로 검토용(씨라이언: Google 음성 서비스 없음). Gboard·Google앱 설치/버전, 등록 IME,
        // RecognitionService 제공 앱을 남겨 "Gboard 마이크가 부르는 것"을 이 유닛에서 쓸 수 있는지 판단한다.
        // 순수 진단 로그용이라 UI 결정에 쓰이지 않는다 — PackageManager IPC(getPackageInfo x3·
        // inputMethodList·queryIntentServices)가 여러 번 걸려서 화면 전환마다(refreshVoiceUi 호출 시)
        // 메인 스레드를 붙잡던 걸 백그라운드로 옮긴다.
        Thread {
            runCatching {
                val pm = packageManager
                fun ver(pkg: String) = runCatching { pm.getPackageInfo(pkg, 0).versionName }.getOrNull() ?: "none"
                val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                val imes = imm.inputMethodList.joinToString(",") { it.id.substringBefore('/') }.take(160)
                val recog = pm.queryIntentServices(
                    android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0,
                ).joinToString(",") { it.serviceInfo.packageName }.ifEmpty { "none" }
                CrashLog.event(
                    this,
                    "ime.avail gboard=${ver("com.google.android.inputmethod.latin")} gapp=${ver("com.google.android.googlequicksearchbox")} " +
                        "gms=${ver("com.google.android.gms")} recog=[$recog] imes=[$imes]",
                )
            }
        }.start()
        // lab 은 키보드 마이크 폴백(실험)이 있어 STT 가 없어도 버튼을 띄운다. prod 는 실제 STT/Gemini 있을 때만.
        // 서버(Groq) 엔진은 키도 시스템 STT 도 필요 없다 — 이걸 빼면 키 없는 prod 유닛에서
        // 음성검색이 되는데도 🎤 버튼이 숨겨진다.
        val voiceOn = g || s || a || settings.sttEngine == "server" || BuildConfig.FLAVOR == "lab"
        findViewById<Button>(R.id.btn_voice).visibility = if (voiceOn) View.VISIBLE else View.GONE
    }

    /** 최근 부른 노래(재생 기록 기반, 녹음과 분리). 녹음을 꺼도·지워도 남는다. */
    private fun refreshHistory() {
        playHistory.reload()
        // 일반 유튜브 영상과 노래방 최근곡은 분리해서 보여준다.
        val general = settings.generalYoutube
        val recent = playHistory.all().filter { it.general == general }
        historyAdapter.submit(recent)
        historyEmpty.visibility = if (recent.isEmpty()) View.VISIBLE else View.GONE

        // 랭킹: 채점된 녹음을 점수 내림차순으로(홈 하단 캐러셀). 카드 형식은 최근곡과 공용.
        val ranked = recordings.all()
            .filter { it.score >= 0 }
            .sortedWith(compareByDescending<com.cseini.byd.karaoke.data.RecordingItem> { it.score }.thenByDescending { it.at })
            .distinctBy { it.videoId }   // 같은 곡은 최고점 1건만
            .take(10)                    // 랭킹은 탑10만
            .map { com.cseini.byd.karaoke.data.PlayHistoryItem(it.videoId, it.title, it.at, it.score) }
        rankingAdapter.submit(ranked)
        rankingEmpty.visibility = if (ranked.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showHistory() {
        results.visibility = View.GONE
        historySection.visibility = View.VISIBLE
        highlightNav(R.id.nav_home)
        // 일반 유튜브 영상 모드: 랭킹·예약은 숨기고 '최근 재생한 영상'만 보여준다.
        val general = settings.generalYoutube
        findViewById<View>(R.id.ranking_section).visibility = if (general) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.history_title).text = if (general) "최근 재생한 영상" else "최근 부른 노래"
        if (general && ::homeQueueSection.isInitialized) homeQueueSection.visibility = View.GONE
    }

    /** 재생/채점 후 검색 홈으로 복귀: 검색어 초기화 + 최근 부른 노래 + 키보드 내림. */
    private fun resetToSearchHome() {
        cancelAutoPlay()
        searchInput.setText("")
        status.text = DEFAULT_HINT
        refreshHistory()
        showHistory()
        hideKeyboard()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(searchInput.windowToken, 0)
        searchInput.clearFocus()
    }

    private fun showResults() {
        historySection.visibility = View.GONE
        results.visibility = View.VISIBLE
        highlightNav(R.id.nav_search)
    }

    /** "🎵 차트" — 진짜 노래방 기기처럼 최신곡·장르별 인기차트 버튼으로 목록을 고른다. */
    private fun showChartPicker() {
        val sources = com.cseini.byd.karaoke.data.KaraokeCharts.Source.values()
        val icons = listOf("🔥", "✨", "🎻", "💃", "🎺", "🎧", "🎤", "🎬")
        tileMenu(this, "최신곡 · 인기차트", sources.mapIndexed { i, src -> Tile(icons[i], src.label) { loadChart(src) } })
    }

    private fun loadChart(source: com.cseini.byd.karaoke.data.KaraokeCharts.Source) {
        _sealionGuide?.hide()
        status.text = "${source.label} 불러오는 중…"
        lifecycleScope.launch {
            val songs = com.cseini.byd.karaoke.data.KaraokeCharts.list(source)
            if (songs.isEmpty()) { status.text = "${source.label}를 불러오지 못했습니다"; return@launch }
            adapter.setGeneral(false)
            results.layoutManager = LinearLayoutManager(this@MainActivity)
            adapter.submit(songs)
            showResults()
            status.text = "🎵 ${source.label} — 곡을 고르면 그 노래의 반주를 찾아드려요"
        }
    }

    /** 사용자가 직접 확정한 검색(엔터·최근 검색어·곡 선택)만 기록 — 자동 조회 중간 글자는 남기지 않는다. */
    private fun recordSearch() {
        val q = searchInput.text.toString().trim()
        if (q.length >= 2) com.cseini.byd.karaoke.data.SearchHistoryStore.add(this, q)
    }

    private fun doSearch() {
        _sealionGuide?.hide()   // 씨라이언 안내 띠 — 검색이 시작되면(키보드 경로 포함) 내린다
        val q = searchInput.text.toString().trim()
        if (q.isEmpty()) { status.text = "검색어를 입력하세요."; return }
        val wantAutoPlay = pendingAutoPlay   // 이번 호출이 음성 트리거였는지 확정
        pendingAutoPlay = false
        val wantChartPlay = chartAutoPlay    // 차트에서 고른 곡이면 결과 1위를 바로 재생
        chartAutoPlay = false
        gboardVoicePending = false           // Gboard 음성 세션 종료(검색 실행됨)
        cancelAutoPlay()                     // 진행 중인 카운트다운은 중단
        if (wantAutoPlay) autoPlayAfterSearch = true
        status.text = "검색 중…"
        // 타이핑 디바운스로 '같은 검색어'가 이미 날아가 있으면 그대로 기다린다.
        // 취소하고 새로 시작하면 거의 끝나가던 요청을 버리고 처음부터 다시 받게 되는데,
        // 검색 버튼은 대개 타이핑이 끝난 직후에 눌러서 이 낭비가 그대로 체감 지연이 된다.
        // (음성 검색이 같은 검색어로 먼저 떠 있을 수 있어 자동재생 의도는 위에서 살려 둔다)
        if (q == inFlightQuery && searchJob?.isActive == true) return
        searchJob?.cancel()   // 검색어가 바뀌었으면 이전 검색은 취소(HTTP 요청도 함께 끊긴다)
        autoPlayAfterSearch = wantAutoPlay   // 새 검색을 시작하니 직전 검색의 자동재생 의도는 버린다
        inFlightQuery = q
        val startedAt = System.currentTimeMillis()
        val general = settings.generalYoutube
        searchJob = lifecycleScope.launch {
            val r = repo.search(q, settings.youtubeApiKey, System.currentTimeMillis(), settings.keylessSearch, general)
            inFlightQuery = null
            logSearchTiming(q, System.currentTimeMillis() - startedAt, r)
            when (r) {
                is YouTubeRepository.Result.Ok -> {
                    // 일반 유튜브 모드면 썸네일 카드 2열 그리드, 아니면 목록형 — 모드가 바뀔 때만 교체한다.
                    // 검색(자동검색 포함)마다 매번 새로 할당하면 RecyclerView 가 통째로 재구성되며
                    // 레이아웃 재계산 중 포커스 있던 검색창의 키보드가 내려가는 경우가 있었다.
                    if (resultsLayoutGeneral != general) {
                        results.layoutManager = if (general) GridLayoutManager(this@MainActivity, resultColumns())
                        else LinearLayoutManager(this@MainActivity)
                        resultsLayoutGeneral = general
                    }
                    adapter.setGeneral(general)
                    adapter.submit(r.items)
                    showResults()
                    status.text = if (r.items.isEmpty()) "결과가 없습니다." else "결과 ${r.items.size}개"
                    if (wantChartPlay && r.items.isNotEmpty()) {
                        // 차트에서 고른 곡 — 사용자가 이미 특정 곡을 콕 집었으니 카운트다운 없이 바로 재생.
                        playNow(r.items.first())
                    } else if (autoPlayAfterSearch && settings.autoPlayVoiceFirst && r.items.isNotEmpty()) {
                        startAutoPlayCountdown(r.items.first())
                    }
                }
                is YouTubeRepository.Result.Error -> status.text = r.message
            }
            autoPlayAfterSearch = false
        }
    }

    /**
     * 검색이 느릴 때 원인을 실차에서 가리기 위한 기록(설정>이벤트 로그).
     * net 이 대부분이면 회선, parse 가 대부분이면 결과 페이지 파싱(헤드유닛 CPU) 문제다.
     */
    private fun logSearchTiming(q: String, totalMs: Long, r: YouTubeRepository.Result) {
        val n = (r as? YouTubeRepository.Result.Ok)?.items?.size ?: -1
        CrashLog.event(
            this,
            "검색 ${totalMs}ms (net ${YouTubeScraper.lastFetchMs} / parse ${YouTubeScraper.lastParseMs}, " +
                "${YouTubeScraper.lastKb}KB) n=$n q=${q.take(20)}",
        )
    }

    /** 음성 검색 결과 첫 곡을 3초 카운트 후 자동 재생. 화면을 탭하거나 다른 조작을 하면 취소. */
    private fun startAutoPlayCountdown(item: QueueItem) {
        cancelAutoPlay()
        autoplayTitle.text = item.title
        autoplayOverlay.visibility = View.VISIBLE
        val r = object : Runnable {
            var n = 5
            override fun run() {
                if (n <= 0) {
                    autoPlayRunnable = null
                    hideAutoplayOverlay()
                    playNow(item)
                    return
                }
                autoplayCount.text = "$n"
                pulseAutoplayCount()
                n--
                autoPlayHandler.postDelayed(this, 1000)
            }
        }
        autoPlayRunnable = r
        autoPlayHandler.post(r)
    }

    private fun pulseAutoplayCount() {
        autoplayCount.scaleX = 1.4f; autoplayCount.scaleY = 1.4f
        autoplayCount.animate().scaleX(1f).scaleY(1f).setDuration(400).start()
    }

    private fun hideAutoplayOverlay() {
        autoplayCount.animate().cancel()
        autoplayOverlay.visibility = View.GONE
    }

    private fun cancelAutoPlay() {
        autoPlayRunnable?.let { autoPlayHandler.removeCallbacks(it) }
        autoPlayRunnable = null
        pendingAutoPlay = false
        if (::autoplayOverlay.isInitialized) hideAutoplayOverlay()
    }

    /** 하단 '🔗 연결' → 예약 서버 / 세컨드스크린 중 선택(둘 다 QR 팝업). */
    private fun showConnectMenu() {
        tileMenu(
            this, "🔗 연결",
            listOf(
                Tile("📱", "예약 서버", "승객 폰으로 검색·예약") { showReserveServer() },
                Tile("🖥️", "세컨드스크린", "뒷좌석 태블릿 영상") { showSecondScreenConnect() },
            ),
            "닫기",
        )
    }

    /** 세컨드스크린 접속 QR(…/screen). 서버·host·FGS 보장. 태블릿이 "화면 켜기"를 누르면 자동으로 닫힌다. */
    private fun showSecondScreenConnect() {
        settings.secondScreen = true   // 버튼 한 번으로 켜짐 유지(다음 실행에도 자동 기동)
        val url = com.cseini.byd.karaoke.share.ReserveServer.enableScreen(this, this)
        if (url == null) { toast("네트워크에 연결돼 있지 않습니다. 차 핫스팟/WiFi를 확인하세요."); return }
        com.cseini.byd.karaoke.media.KeepAliveService.start(this)
        val view = layoutInflater.inflate(R.layout.dialog_reserve, null)
        com.cseini.byd.karaoke.share.QrSwitcher.bind(
            view.findViewById(R.id.reserve_qr),
            view.findViewById(R.id.reserve_url),
            view.findViewById(R.id.reserve_hint),
            com.cseini.byd.karaoke.share.QrSwitcher.portOf(url, 8770),
            "screen",
        )
        var dialog: AlertDialog? = null
        com.cseini.byd.karaoke.share.ReserveServer.onScreenConnected = {
            dialog?.dismiss()
            toast("세컨드스크린이 연결됐어요! 🖥")
        }
        dialog = AlertDialog.Builder(this)
            .setView(view)
            .setPositiveButton("닫기", null)
            .setOnDismissListener { com.cseini.byd.karaoke.share.ReserveServer.onScreenConnected = null }
            .show()
    }

    /** 예약 서버 접속 QR을 띄운다. 서버는 상시 가동 중이라 "끄기" 없음 — 폰이 "연결하기"를 누르면 자동으로 닫힌다. */
    private fun showReserveServer() {
        val url = com.cseini.byd.karaoke.share.ReserveServer.start(this)
        if (url == null) {
            toast("네트워크에 연결돼 있지 않습니다. 폰 핫스팟에 차를 연결하세요.")
            return
        }
        val view = layoutInflater.inflate(R.layout.dialog_reserve, null)
        // 유닛마다 인터페이스가 달라 자동 선택이 틀릴 수 있어, 주소를 눌러 다른 후보로 바꿀 수 있게 한다.
        com.cseini.byd.karaoke.share.QrSwitcher.bind(
            view.findViewById(R.id.reserve_qr),
            view.findViewById(R.id.reserve_url),
            view.findViewById(R.id.reserve_hint),
            com.cseini.byd.karaoke.share.QrSwitcher.portOf(url, 8770),
        )
        var dialog: AlertDialog? = null
        com.cseini.byd.karaoke.share.ReserveServer.onReserveConnected = {
            dialog?.dismiss()
            toast("예약 리모컨이 연결됐어요! 📱")
        }
        dialog = AlertDialog.Builder(this)
            .setView(view)
            .setPositiveButton("닫기", null)
            .setOnDismissListener { com.cseini.byd.karaoke.share.ReserveServer.onReserveConnected = null }
            .show()
    }

    private fun startVoice(sealion: Boolean = false) {
        // 자동재생 5초 카운트다운이 진행 중일 때 다시 부르면, 그 카운트를 즉시 취소하고 검색을 다시 시작한다.
        cancelAutoPlay()
        if (sealion) {
            // Gemini 경로: TTS 가 열린 마이크에 녹음돼 인식을 망치므로 안내가 끝난 뒤(약 2.2초) 인식을 시작한다.
            sealionGuide().show()
            window.decorView.postDelayed(sealionVoiceRunnable, 2200)
            return
        }
        startVoiceInner(sealion)
    }

    private fun isGboardInstalled(): Boolean =
        runCatching { packageManager.getPackageInfo("com.google.android.inputmethod.latin", 0); true }
            .getOrDefault(false)

    /** 현재 오디오 입력 장치 목록 — 순정 마이크가 음성검색 때 실제로 잡히는지 진단용. */
    private fun audioInputs(): String = runCatching {
        val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        am.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)
            .joinToString(";") { "t=${it.type}/${it.productName}" }.take(140)
    }.getOrDefault("?")

    /** Gboard 미설치 안내 — Play 가 있으면 스토어로, 없으면 사이드로드 안내(재배포는 하지 않는다). */
    private fun promptInstallGboard() {
        val playIntent = Intent(
            Intent.ACTION_VIEW,
            android.net.Uri.parse("market://details?id=com.google.android.inputmethod.latin"),
        )
        val hasPlay = playIntent.resolveActivity(packageManager) != null
        CrashLog.event(this, "gboard 없음 → 설치안내 play=$hasPlay")
        val b = AlertDialog.Builder(this)
            .setTitle("음성검색엔 Gboard가 필요해요")
            .setMessage(
                if (hasPlay) "구글 키보드(Gboard)를 설치하면 인식률 좋은 음성검색을 쓸 수 있어요. 설치할까요?"
                else "구글 키보드(Gboard)가 있어야 음성검색이 됩니다. 이 기기엔 Play 스토어가 없어 APK로 직접 설치해야 해요(karaoke.usenu.kr 참고)."
            )
            .setNegativeButton("나중에", null)
        if (hasPlay) b.setPositiveButton("설치") { _, _ -> runCatching { startActivity(playIntent) } }
        b.show()
    }

    private fun startVoiceInner(sealion: Boolean) {
        cancelAutoPlay()
        // Gboard 음성입력 모드(정확도↑ + 마이크 경쟁 회피): 우리가 녹음하지 않고, 검색창에 Gboard 를 띄워
        // 그 마이크 버튼을 접근성으로 눌러 Gboard STT 로 받는다. 결과 텍스트는 검색창에 들어와 자동 검색된다.
        // 우리 앱이 마이크를 안 잡으므로 씨라이언 BUS 경쟁에서 빠진다(Gboard 음성이 시스템 경로로 잡으면 성공).
        if (settings.googleSttPreferred) {
            val kc = KeyCatcherService.instance
            if (kc != null) {
                CrashLog.event(this, "stt route=keyboard(gboard) sealion=$sealion")
                searchInput.setText("")
                searchInput.requestFocus()
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .showSoftInput(searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                // Gboard 가 자기 음성 UI(듣는 중 표시)를 띄우므로 우리 '말하세요' 안내는 겹쳐서 안 사라지기만 한다 → 안 띄운다.
                kc.clickKeyboardMicRetry()
                gboardVoicePending = true   // 곧 Gboard 가 넣을 텍스트는 음성 결과 → 첫곡 자동재생 예약(직접 타이핑 아님)
                return
            }
            // 접근성이 아직 안 붙음. 차량 헤드유닛은 접근성 UI 가 막혀 앱이 ADB 로 켜지만(자동), 태블릿·폰은
            // ADB(5555)가 안 열려 있어 자동이 안 되니 접근성 설정 화면으로 안내한다. 둘 다 시도(무해).
            CrashLog.event(this, "gboard: 접근성 미연결 → ADB 시도 + 설정 안내")
            kotlin.concurrent.thread { UpdateManager.enableAccessibilityViaAdb(this) }
            if (!gboardA11yGuided) {
                gboardA11yGuided = true
                toast("접근성 서비스가 필요해요. 차량은 자동으로 켜지고, 태블릿·폰은 방금 연 화면에서 '링크 노래방' 접근성을 켠 뒤 마이크를 다시 누르세요")
                runCatching { startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            } else {
                toast("접근성 준비 중… 켜졌으면 마이크를 다시 눌러주세요")
            }
            return
        }
        if (!voice.isAvailable()) {
            toast("이 기기는 음성 인식을 지원하지 않습니다. 타이핑으로 검색하세요.")
            return
        }
        val bgStt = android.speech.SpeechRecognizer.isRecognitionAvailable(this)
        val actIntent = voice.activitySttIntent()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            ensureMicPermission(); toast("마이크 권한이 필요합니다"); return
        }
        // 백그라운드 음성인식(RecognitionService)이 없는 유닛이라도 액티비티 방식 STT(구글 음성입력)가
        // 있으면 그걸 우선 쓴다 — API 키·네트워크 없이 무료. 없으면 Gemini.
        if (!bgStt) {
            actIntent?.let { sttIntent ->
                CrashLog.event(this, "stt route=activity")
                try { sttLauncher.launch(sttIntent); return }
                catch (e: Exception) { CrashLog.event(this, "stt activity launch실패 ${e.message}") }
            }
        }
        beginVoiceCapture(sealion, bgStt)
    }

    private fun beginVoiceCapture(sealion: Boolean, bgStt: Boolean) {
        CrashLog.event(this, "stt route=" + (if (bgStt) "system" else "gemini") + " in=[" + audioInputs() + "]")
        showVoiceOverlay("🎙", "준비 중…", "잠깐만요")
        voice.start(
            onReady = {
                beepStart()
                ssVoice("listening")
                if (sealion) sealionGuide().show("노래 제목을 말하세요")
                showVoiceOverlay("🎙", "말씀하세요", "노래 제목이나 가수를 말하면 검색해요")
                voiceLevel.visibility = View.VISIBLE
                voiceLevelHint.visibility = View.VISIBLE
                pulseVoiceIcon()
            },
            onProcessing = {
                beepEnd()
                ssVoice("processing")
                if (sealion) sealionGuide().show("음성 인식 중…")
                voiceLevel.visibility = View.GONE
                voiceLevelHint.visibility = View.GONE
                showVoiceOverlay("🌀", "인식 중…", "잠시만 기다려주세요")
            },
            onResult = { text ->
                if (sealion) sealionGuide().hide()
                ssVoice("q:$text", 8000)   // 태블릿이 이 인식결과로 자동 검색해 결과를 표시(q: = query)
                resumeUsbIfPaused()
                hideVoiceOverlay()
                searchInput.setText(text)
                pendingSearch?.let { searchDebounce.removeCallbacks(it) }  // 타이핑 디바운스 중복 검색 방지
                pendingAutoPlay = true   // 즉시재생 옵션이 켜져 있으면 이 검색 뒤 첫 곡 자동재생
                doSearch()
            },
            onError = {
                if (sealion) sealionGuide().hide()
                ssVoice("e:" + it.lineSequence().firstOrNull().orEmpty().ifBlank { "인식 실패" }, 6000)
                resumeUsbIfPaused()
                // 오류는 읽을 시간을 준다(예전엔 1.8초 만에 사라져 원인을 못 봤다). 탭하면 즉시 닫힘.
                showVoiceOverlay("⚠️", "음성 검색 실패", "$it\n\n(화면을 누르면 닫힙니다)")
                voiceOverlay.postDelayed({ hideVoiceOverlay() }, 6000)
                status.text = it.lineSequence().firstOrNull().orEmpty()
            },
            onLevel = { db -> updateVoiceLevel(db) },
        )
    }

    // ── 음성 인식 플로팅 오버레이 + 효과음 ─────────────────────────────

    private fun showVoiceOverlay(icon: String, text: String, sub: String) {
        voiceIcon.text = icon
        voiceText.text = text
        voiceSub.text = sub
        voiceOverlay.visibility = View.VISIBLE
    }

    /** 음성 오버레이 탭 = 취소: UI뿐 아니라 녹음·전사·자동재생 파이프라인까지 전부 중단. */
    private fun cancelVoice() {
        voice.stop()
        _sealionGuide?.hide()
        resumeUsbIfPaused()
        hideVoiceOverlay()
        cancelAutoPlay()
        status.text = DEFAULT_HINT
    }

    private fun hideVoiceOverlay() {
        voiceIcon.clearAnimation()
        voiceLevel.visibility = View.GONE
        voiceLevelHint.visibility = View.GONE
        voiceOverlay.visibility = View.GONE
    }

    /** 마이크 입력 레벨(dBFS)을 미터에 반영 — 소리가 들어오는지 눈으로 확인. */
    private fun updateVoiceLevel(db: Float) {
        if (voiceOverlay.visibility != View.VISIBLE) return
        val level = (((db + 45f) / 45f) * 100f).toInt().coerceIn(0, 100)
        voiceLevel.progress = level
        voiceLevelHint.text = if (level > 25) "🔊 잘 들려요" else "🎤 마이크에 대고 말해보세요"
    }

    private fun pulseVoiceIcon() {
        voiceIcon.animate().scaleX(1.15f).scaleY(1.15f).setDuration(500).withEndAction {
            voiceIcon.animate().scaleX(1f).scaleY(1f).setDuration(500).withEndAction {
                if (voiceOverlay.visibility == View.VISIBLE) pulseVoiceIcon()
            }.start()
        }.start()
    }

    private fun beepStart() = runCatching {
        android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 90)
            .also { it.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 160) }
            .let { tg -> voiceOverlay.postDelayed({ tg.release() }, 400) }
    }

    private fun beepEnd() = runCatching {
        android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 90)
            .also { it.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 220) }
            .let { tg -> voiceOverlay.postDelayed({ tg.release() }, 500) }
    }

    private fun reserve(item: QueueItem) {
        hideKeyboard()
        queue.add(item)
        toast("🎫 예약: ${item.title}")
    }

    /** 부르기 — 재생은 항상 이 화면 안(임베드)에서 처리해 분할화면을 유지한다. */
    private fun playNow(item: QueueItem) {
        hideKeyboard()
        cancelAutoPlay()
        embeddedPlayer?.play(item.videoId, item.title)
    }

    override fun onBackPressed() {
        when {
            isScreenShowing -> closeScreenChecked()
            embeddedPlayer?.isShowing == true -> embeddedPlayer?.close()
            else -> super.onBackPressed()
        }
    }

    private fun ensureMicPermission() {
        val needed = buildList {
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.RECORD_AUDIO)
            // SD카드 저장(Legacy)용 쓰기 권한
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (needed.isNotEmpty()) ActivityCompat.requestPermissions(this, needed.toTypedArray(), 1)
    }

    /**
     * 마이크 버튼이 미디어키/헤드셋훅을 보내는 기기라면 그 즉시 음성검색.
     * (볼륨 버튼은 차량 시스템이 볼륨 패널로 가로채 앱까지 오지 않으므로 다루지 않는다.)
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_HEADSETHOOK,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_VOICE_ASSIST -> {
                    if (settings.geminiApiKeys().isNotEmpty()) {
                        cancelAutoPlay(); startVoice(); return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        super.onPause()
        cancelAutoPlay()   // 화면을 떠나면(네비바 등) 자동재생 취소
        searchDebounce.removeCallbacks(queuePoll)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 후진·컨시그널 카메라 화면이 덮이는 시점을 로그에 남긴다(튕김 원인 대조용).
        CrashLog.event(this, "focus=$hasFocus ${cfgSnapshot()}")
        if (hasFocus) syncPhysicalButtons()
    }

    /**
     * 구성 스냅샷. 카메라 화면 전후로 이 값이 달라졌다면 '구성 변경에 의한 화면 재생성'이 튕김의
     * 원인이고, 달라진 항목을 매니페스트 configChanges 에 추가하면 된다. 값이 같은데 죽었다면
     * 시스템이 메모리 때문에 프로세스를 죽인 것이다.
     */
    private fun cfgSnapshot(): String = resources.configuration.let {
        "cfg ui=${it.uiMode} ori=${it.orientation} dpi=${it.densityDpi} " +
            "w=${it.screenWidthDp} h=${it.screenHeightDp} layout=${it.screenLayout} " +
            "nav=${it.navigation} touch=${it.touchscreen} kbd=${it.keyboard} loc=${it.locales[0]}"
    }

    /** configChanges 로 직접 처리한 구성 변경(재생성 없이 넘어간 것) — 어떤 게 오는지 확인용. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        CrashLog.event(this, "cfgChanged ${cfgSnapshot()}")
        applyHomeSizing()   // 가로/세로 전환 시 홈 카드·캐러셀 배치를 화면에 맞춰 다시 잡는다
        settingsScreen?.arrange()
        recordingsScreen?.arrange()
        refreshHomeQueue()
        embeddedPlayer?.arrange()
    }

    /** 일반 유튜브 검색 결과 카드의 칸 수. */
    private fun resultColumns() = (resources.configuration.screenWidthDp / 280).coerceIn(2, 4)

    /**
     * 홈 배치를 창 모양에 맞춘다. 넓으면 [검색·단추] 한 줄 + 최근곡 왼쪽·랭킹 오른쪽, 세로거나 좁으면 위에서 아래로.
     * configChanges 로 액티비티가 크기 변경에도 살아남아 방향별 리소스가 다시 적용되지 않으므로 코드로 잡는다.
     */
    private fun applyHomeSizing() {
        val shape = com.cseini.byd.karaoke.ui.WindowShape
        val density = resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).toInt()
        val match = android.view.ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        val windowButton = px(38)   // 오른쪽 위 런처 창 단추 자리
        val wDp = shape.width(this)
        // 창이 넓어도 메뉴·랭킹을 뺀 검색줄이 짧으면 단추를 아랫줄로 내린다.
        val oneLine = !shape.stacked(this) && wDp >= 700
        val stacked = shape.stacked(this)

        findViewById<android.widget.LinearLayout>(R.id.home_header).orientation =
            if (oneLine) android.widget.LinearLayout.HORIZONTAL else android.widget.LinearLayout.VERTICAL
        findViewById<View>(R.id.search_bar).layoutParams =
            (if (oneLine) android.widget.LinearLayout.LayoutParams(0, px(50), 1f) else android.widget.LinearLayout.LayoutParams(match, px(50)))
                .apply { if (!oneLine) marginEnd = windowButton }
        findViewById<View>(R.id.home_actions).layoutParams =
            (if (oneLine) android.widget.LinearLayout.LayoutParams(px(264), wrap) else android.widget.LinearLayout.LayoutParams(match, wrap))
                .apply { if (oneLine) { marginStart = px(10); marginEnd = windowButton } else topMargin = px(8) }

        val rankingW = if (wDp < 900) 210 else 300
        findViewById<android.widget.LinearLayout>(R.id.history_section).orientation =
            if (stacked) android.widget.LinearLayout.VERTICAL else android.widget.LinearLayout.HORIZONTAL
        findViewById<View>(R.id.recent_section).layoutParams =
            if (stacked) android.widget.LinearLayout.LayoutParams(match, 0, 3f) else android.widget.LinearLayout.LayoutParams(0, match, 1f)
        findViewById<View>(R.id.ranking_section).layoutParams =
            if (stacked) android.widget.LinearLayout.LayoutParams(match, 0, 2f)
            else android.widget.LinearLayout.LayoutParams(px(rankingW), match).apply { marginStart = px(14) }

        val listW = wDp - 24 - if (stacked) 0 else (if (wDp < 900) 72 else 88) + rankingW + 14
        val columns = if (shape.narrow(this)) 2 else (listW / 230).coerceIn(2, 5)
        findViewById<RecyclerView>(R.id.history).layoutManager = GridLayoutManager(this, columns)
        findViewById<RecyclerView>(R.id.ranking).layoutManager = LinearLayoutManager(this)
        historyAdapter.thumbHeight = px((listW / columns - 8) * 9 / 16)
        historyAdapter.notifyDataSetChanged()
        (results.layoutManager as? GridLayoutManager)?.spanCount = resultColumns()
    }

    /**
     * 설정(옵트인)에 맞춰 USB 마이크·휠 버튼 제어를 켜거나 끈다. 여러 번 불러도 안전(멱등).
     * 설정 화면이 같은 창의 오버레이라 닫아도 포커스 변화가 없으므로, 설정을 닫을 때도 호출해야
     * '저장했는데 아무 일도 안 일어나는' 문제가 생기지 않는다.
     */
    private fun syncPhysicalButtons() {
        if (settings.micButtonControl) {
            if (usbMic == null) usbMic = UsbMicButtons(this) { action -> onMicButton(action) }
            usbMic?.start()
        } else {
            usbMic?.stop(); usbMic = null
        }
        // 휠 버튼(접근성): 켜져 있으면 활성 시도 — 못 켜면 enableKeyCatcher 가 안내한다.
        if (settings.wheelButtonControl) enableKeyCatcher()
    }

    /** 튕김 증거(크래시/직전 로그) 표시 — 복사해 제보할 수 있게. */
    private fun showIncidentDialog(title: String, body: String) {
        val tv = TextView(this).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
            text = body
        }
        AlertDialog.Builder(this)
            .setTitle("$title — 복사해 제보해주세요")
            .setView(android.widget.ScrollView(this).apply { addView(tv) })
            .setPositiveButton("복사") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("incident", body))
                toast("복사되었습니다")
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    override fun onDestroy() {
        cancelAutoPlay()
        voice.stop()
        usbMic?.stop()
        bydBridge?.unbind()
        bydMicEventReceiver?.let { runCatching { unregisterReceiver(it) } }
        _sealionGuide?.release()
        // postDelayed 콜백들 정리 — lifecycle-leak 방지
        window.decorView.removeCallbacks(voiceReleaseRunnable)
        window.decorView.removeCallbacks(resumeUsbRunnable)
        window.decorView.removeCallbacks(sealionVoiceRunnable)
        // 액티비티가 재생성(구성 변경·메모리 회수)될 때 플레이어가 유출되면
        // 화면은 초기화됐는데 소리만 계속 나고, 재시작 시 노래가 겹친다.
        runCatching { embeddedPlayer?.close() }
        // close() 가 이벤트를 한 줄 더 남기므로, 이 줄이 마지막이 되도록 close 뒤에 기록한다.
        // (앞에 두면 takeAbnormalEnd 의 '마지막 줄' 검사가 항상 빗나가 비정상 종료가 보고되지 않는다)
        CrashLog.event(this, "onDestroy fin=$isFinishing")
        super.onDestroy()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
