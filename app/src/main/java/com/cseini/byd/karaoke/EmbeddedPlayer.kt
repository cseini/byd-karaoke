// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.cseini.byd.karaoke.audio.MixRecorder
import com.cseini.byd.karaoke.data.PlayHistoryStore
import com.cseini.byd.karaoke.data.QueueItem
import com.cseini.byd.karaoke.share.SecondScreenState
import com.cseini.byd.karaoke.data.QueueStore
import com.cseini.byd.karaoke.data.RecordingItem
import com.cseini.byd.karaoke.data.RecordingStore
import com.cseini.byd.karaoke.data.SettingsStore
import com.cseini.byd.karaoke.data.Storage
import com.cseini.byd.karaoke.player.KaraokePlayer
import com.cseini.byd.karaoke.player.PlayerCallbacks
import com.cseini.byd.karaoke.player.StreamPlayer
import com.cseini.byd.karaoke.scoring.MelodyScorer
import com.cseini.byd.karaoke.scoring.ScoringEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 재생을 MainActivity 창 '안'에서 처리 → 차량 런처가 분할화면을 유지.
 * 재생·녹음·채점·재생기록·예약·seek·전체화면·다시듣기가 모두 여기에 있다.
 */
@UnstableApi
class EmbeddedPlayer(
    private val activity: AppCompatActivity,
    private val settings: SettingsStore,
    private val recordings: RecordingStore,
    private val playHistory: PlayHistoryStore,
    private val onClose: () -> Unit = {},
    private val onRepeatedFailure: () -> Unit = {},
    // 순정 마이크(HID·오디오 얽힘) 대응 — 노래 재생 시작/종료를 알려 USB HID 를 놓고/다시 잡게 한다.
    private val onSongStart: () -> Unit = {},
    private val onSongEnd: () -> Unit = {},
) {
    private val queue = QueueStore(activity)
    private val ui = Handler(Looper.getMainLooper())

    private val overlay: View = activity.findViewById(R.id.embed_overlay)
    private val container: FrameLayout = activity.findViewById(R.id.embed_container)
    private val titleView: TextView = activity.findViewById(R.id.embed_title)
    private val statusView: TextView = activity.findViewById(R.id.embed_status)
    private val bottom: View = activity.findViewById(R.id.embed_bottom)
    private val seekRow: View = activity.findViewById(R.id.embed_seek_row)
    private val seek: SeekBar = activity.findViewById(R.id.embed_seek)
    private val timeView: TextView = activity.findViewById(R.id.embed_time)
    private val replayRow: View = activity.findViewById(R.id.embed_replay_row)
    private val replaySeek: SeekBar = activity.findViewById(R.id.embed_replay_seek)
    private val replayPlay: Button = activity.findViewById(R.id.embed_replay_play)
    private val stopBtn: Button = activity.findViewById(R.id.embed_stop)
    private val introJumpWrap: View = activity.findViewById(R.id.embed_intro_jump_wrap)
    // 하단 컨트롤 바(비-전체화면)의 원래 자리 — 전체화면 해제 시 여기로 되돌린다.
    private val introJumpNormalParent: ViewGroup = introJumpWrap.parent as ViewGroup
    private val introJumpNormalIndex: Int = introJumpNormalParent.indexOfChild(introJumpWrap)
    private val introJumpBtn: Button = activity.findViewById(R.id.embed_intro_jump)
    private val introJumpBadge: View = activity.findViewById(R.id.embed_intro_jump_badge)
    private var introJumpPulse: android.animation.ObjectAnimator? = null
    private val tuneRow: View = activity.findViewById(R.id.embed_tune_row)
    private val retryBtn: Button = activity.findViewById(R.id.embed_retry)
    private val replayBtn: Button = activity.findViewById(R.id.embed_replay)
    private val nextBtn: Button = activity.findViewById(R.id.embed_next)
    private val fullscreenBtn: Button = activity.findViewById(R.id.embed_fullscreen)
    private val fullscreenTap: View = activity.findViewById(R.id.embed_fullscreen_tap)
    private val showControlsBtn: Button = activity.findViewById(R.id.embed_show_controls)
    private val hideControlsBtn: Button = activity.findViewById(R.id.embed_hide_controls)
    private val autoHideCheck: android.widget.ToggleButton = activity.findViewById(R.id.embed_auto_hide_controls)
    private val floatToolbar: View = activity.findViewById(R.id.embed_float_toolbar)
    private val floatIntroSlot: FrameLayout = activity.findViewById(R.id.embed_float_intro_slot)
    private val floatKeyVal: TextView = activity.findViewById(R.id.embed_float_key_val)
    private val floatSpeedVal: TextView = activity.findViewById(R.id.embed_float_speed_val)
    private val floatStopBtn: Button = activity.findViewById(R.id.embed_float_stop)
    private val queueSide: View = activity.findViewById(R.id.embed_queue_side)
    private val nextBanner: TextView = activity.findViewById(R.id.embed_next_banner)
    private val keyVal: TextView = activity.findViewById(R.id.embed_key_val)
    private val speedVal: TextView = activity.findViewById(R.id.embed_speed_val)
    private val scoreOverlay: View = activity.findViewById(R.id.embed_score)
    private val scoreNum: TextView = activity.findViewById(R.id.embed_score_num)
    private val scoreGrade: TextView = activity.findViewById(R.id.embed_score_grade)
    private val scoreDetail: TextView = activity.findViewById(R.id.embed_score_detail)
    private val scoreNextInfo: TextView = activity.findViewById(R.id.embed_score_next_info)

    private var player: KaraokePlayer? = null
    private var recorder: MixRecorder? = null
    private var micStartRunnable: Runnable? = null
    private var audioDeviceCb: android.media.AudioDeviceCallback? = null
    private var mediaPlayer: MediaPlayer? = null
    private var currentVideoId = ""
    private var recordStarted = false
    private var scored = false
    private var playLogged = false
    private var replaying = false
    private var replayVideoAligned = false   // 다시듣기: 영상을 녹음 위치로 최초 1회 맞췄는지
    private var replaySeekCooldown = 0        // 재정렬 후 쿨다운(틱) — 잦은 seek 재버퍼링 방지
    private var fullscreen = false
    private var seekDragging = false
    private var keySemitones = 0        // 키(반음) -6~+6
    private var speedRate = 1.0f        // 속도 0.7~1.3
    private var lastRecording: File? = null
    private var countdown: Runnable? = null
    private var extractFails = 0   // 연속 스트림 추출 실패 수(재생 성공 시 0)
    private var errorRetried = false   // 이 곡에서 이미 자동 재시도(reload) 했는지 — 1곡당 1회만
    private var lastScore = -1          // 세컨드스크린 노출용: 마지막 채점 점수(-1=미채점)
    private var lastBreakdown = ""      // 세컨드스크린 노출용: 마지막 심사평
    private var lastCountdown = ""      // 세컨드스크린 노출용: 자동진행 카운트다운 문구
    private var introJumpSec: Double? = null   // 현재 곡의 간주점프 지점(초) — 지나면 버튼 자동 숨김
    private var controlsHidden = false   // 자동숨기기로 하단 제어영역이 내려가 있는 상태인지

    // 일반 유튜브 영상 모드에선 노래방 기능(녹음·채점)을 끈다 — 그냥 영상 재생만.
    private val recordingOn get() = settings.recordingEnabled && !settings.generalYoutube
    private val scoringOn get() = settings.scoringEnabled && !settings.generalYoutube

    private val queueAdapter = EmbedQueueAdapter(
        onPlay = { playReserved(it) },
        onDelete = { queue.removeByVideoId(it.videoId); refreshQueueSide() },
    )

    val isShowing: Boolean get() = overlay.visibility == View.VISIBLE

    // 영상 탭(한 번) → 전체화면 토글(진입/해제).
    private val fsGesture = android.view.GestureDetector(
        activity,
        object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: android.view.MotionEvent) = true
            override fun onSingleTapUp(e: android.view.MotionEvent): Boolean { toggleFullscreen(); return true }
        },
    )

    init {
        activity.findViewById<RecyclerView>(R.id.embed_queue_list).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = queueAdapter
        }
        stopBtn.setOnClickListener { stopSong() }
        retryBtn.setOnClickListener { currentVideoId.takeIf { it.isNotBlank() }?.let { load(it, titleView.text.toString()) } }
        replayBtn.setOnClickListener { startReplay() }
        nextBtn.setOnClickListener { playNext() }
        introJumpBtn.setOnClickListener { remoteIntroJump() }
        activity.findViewById<Button>(R.id.embed_close).setOnClickListener { close() }
        // 점수 화면 빈 곳 탭 → 검색으로(임베드 닫기). 버튼은 각자 소비.
        scoreOverlay.setOnClickListener { close() }
        activity.findViewById<Button>(R.id.embed_score_retry).setOnClickListener {
            scoreOverlay.visibility = View.GONE; load(currentVideoId, titleView.text.toString())
        }
        activity.findViewById<Button>(R.id.embed_score_replay).setOnClickListener {
            scoreOverlay.visibility = View.GONE; startReplay()
        }
        activity.findViewById<Button>(R.id.embed_score_next).setOnClickListener {
            scoreOverlay.visibility = View.GONE; playNext()
        }
        // 키·속도 조절(재생 중 즉시 반영, 곡을 바꿔도 유지)
        activity.findViewById<Button>(R.id.embed_key_down).setOnClickListener { changeKey(-1) }
        activity.findViewById<Button>(R.id.embed_key_up).setOnClickListener { changeKey(+1) }
        activity.findViewById<Button>(R.id.embed_speed_down).setOnClickListener { changeSpeed(-0.05f) }
        activity.findViewById<Button>(R.id.embed_speed_up).setOnClickListener { changeSpeed(+0.05f) }
        activity.findViewById<Button>(R.id.embed_tune_reset).setOnClickListener {
            keySemitones = 0; speedRate = 1.0f; applyTune()
        }
        // 전체화면 플로팅 미니툴바 — 음정·속도는 기존 조절 함수 재사용, 중지·간주점프는 각자 로직.
        activity.findViewById<Button>(R.id.embed_float_key_down).setOnClickListener { changeKey(-1) }
        activity.findViewById<Button>(R.id.embed_float_key_up).setOnClickListener { changeKey(+1) }
        activity.findViewById<Button>(R.id.embed_float_speed_down).setOnClickListener { changeSpeed(-0.05f) }
        activity.findViewById<Button>(R.id.embed_float_speed_up).setOnClickListener { changeSpeed(+0.05f) }
        floatStopBtn.setOnClickListener { stopSong() }
        setupFloatToolbarDrag()
        fullscreenBtn.setOnClickListener { toggleFullscreen() }
        showControlsBtn.setOnClickListener { showControlsAnimated() }
        hideControlsBtn.setOnClickListener { ui.removeCallbacks(autoHideRunnable); hideControlsAnimated() }
        autoHideCheck.isChecked = settings.autoHideControls
        autoHideCheck.setOnCheckedChangeListener { _, checked ->
            settings.autoHideControls = checked
            if (checked) scheduleAutoHide() else cancelAutoHide()
        }
        // 영상 영역 탭으로 전체화면 진입, 전체화면 중엔 탭으로 해제.
        val fsTouch = View.OnTouchListener { _, e -> fsGesture.onTouchEvent(e) }
        container.setOnTouchListener(fsTouch)
        fullscreenTap.setOnTouchListener(fsTouch)
        replayPlay.setOnClickListener { toggleReplay() }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, u: Boolean) {}
            override fun onStartTrackingTouch(sb: SeekBar) { seekDragging = true }
            override fun onStopTrackingTouch(sb: SeekBar) { seekDragging = false; player?.seekTo(sb.progress.toLong()) }
        })
        replaySeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, u: Boolean) {
                if (u) { mediaPlayer?.let { runCatching { it.seekTo(p) } }; player?.seekTo(p.toLong()) }
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
    }

    fun play(videoId: String, title: String) {
        onSongStart()   // 순정 마이크: 재생 시작 → USB HID 놓기(채점·녹음 오디오 확보)
        overlay.visibility = View.VISIBLE
        load(videoId, title)
        // 이미 떠 있는 상태에서 다시 부르면 반복 러너블이 두 벌로 돌기 때문에 항상 먼저 걷어낸다.
        restartTicker(songTicker)
        restartTicker(queuePoll)
    }

    /** 반복 러너블은 스스로 재등록하므로, 다시 시작할 땐 반드시 기존 예약을 지우고 건다. */
    private fun restartTicker(r: Runnable) {
        ui.removeCallbacks(r)
        ui.post(r)
    }

    /** isAutoRetry=true 는 onError 가 스스로 같은 곡을 다시 부르는 재시도 호출 — 이땐 errorRetried 를
     *  리셋하지 않아야 재시도가 또 실패했을 때 무한히 다시 트는 걸 막는다(곡당 자동 재시도는 1회뿐). */
    private fun load(videoId: String, title: String, isAutoRetry: Boolean = false) {
        cancelCountdown()
        stopMediaPlayer()
        player?.release()
        // 곡을 갈아탈 때(예약곡 넘김 등) 이전 곡의 녹음 스레드가 마이크를 쥔 채 남지 않도록.
        recorder?.let { if (it.isRecording) it.stop() }
        micStartRunnable?.let { ui.removeCallbacks(it) }; micStartRunnable = null
        currentVideoId = videoId
        remoteMuted = false   // 새 곡은 항상 음소거 해제 상태로
        if (!isAutoRetry) errorRetried = false   // 새로 튼 곡이면 자동 재시도 기회를 다시 준다
        recordStarted = false; scored = false; playLogged = false; replaying = false
        lastRecording = null
        lastScore = -1; lastBreakdown = ""   // 새 곡 → 이전 점수 세컨드스크린에서 지움
        titleView.text = title
        statusView.text = "불러오는 중…"
        scoreOverlay.visibility = View.GONE
        replayRow.visibility = View.GONE
        replayBtn.visibility = View.GONE
        nextBtn.visibility = View.GONE
        // 데이터화된 곡만(맥미니 배치가 검출한 TJ/금영) 간주점프 버튼 노출.
        showIntroJumpIfAvailable(videoId)
        seekRow.visibility = View.VISIBLE
        tuneRow.visibility = View.VISIBLE
        stopBtn.visibility = View.VISIBLE
        cancelAutoHide()
        bottom.visibility = View.VISIBLE   // 이전 곡에서 자동숨김으로 내려가 있었을 수 있어 새 곡은 항상 보이게
        val rec = MixRecorder(activity, settings)
        recorder = rec
        val cb = PlayerCallbacks(
            onPlaying = { onPlaying() }, onEnded = { onEnded() }, onTime = { },
            onError = { msg ->
                if (rec.isRecording) rec.stop()
                // 이 곡에서 처음 겪는 오류(주로 네트워크 순간 끊김·타임아웃)면 화면엔 표시하지 않고
                // 조용히 한 번만 같은 곡을 다시 불러온다 — 손님이 "화면은 도는데 반주가 안 나와" 하며
                // 곡을 여러 번 다시 트는 상황(FB1080)을 앱이 먼저 복구하게 하기 위함.
                if (!errorRetried) {
                    errorRetried = true
                    CrashLog.event(activity, "재생오류 자동 재시도 videoId=$videoId msg=$msg")
                    statusView.text = "잠시만요, 다시 불러오는 중…"
                    ui.postDelayed({ if (currentVideoId == videoId) load(videoId, title, isAutoRetry = true) }, 800)
                } else {
                    statusView.text = msg
                    // 스트림 추출 연속 실패 = 유튜브 방식 변경 의심 → 2곡째부터 호스트에 알림
                    if (++extractFails >= 2) { extractFails = 0; onRepeatedFailure() }
                }
            },
        )
        player = StreamPlayer(activity, container, activity.lifecycleScope, cb, rec)
        // 키·속도는 '지금 부르는 곡'에만 적용 — 곡이 바뀌면 원래대로 초기화한다.
        keySemitones = 0
        speedRate = 1.0f
        applyTune()
        // 옵션: 새 곡을 항상 전체화면으로 시작(화면 탭으로 해제)
        if (settings.startFullscreen && !fullscreen) toggleFullscreen()
        // 백그라운드(다른 앱) 전환에도 반주·녹음이 살아있게 재생 동안 포그라운드 서비스 유지
        com.cseini.byd.karaoke.media.KeepAliveService.start(activity)
        player?.load(videoId)
    }

    // ── 키(반음)·속도 ──
    private fun changeKey(d: Int) { keySemitones = (keySemitones + d).coerceIn(-6, 6); applyTune() }
    private fun changeSpeed(d: Float) {
        speedRate = ((Math.round((speedRate + d) * 100) / 100f)).coerceIn(0.7f, 1.3f); applyTune()
    }

    /** 플레이어에 키·속도 반영 + 표시 갱신. 곡을 새로 불러올 때도 다시 적용한다. */
    private fun applyTune() {
        player?.setKeySpeed(keySemitones, speedRate)
        val keyText = if (keySemitones > 0) "+$keySemitones" else "$keySemitones"
        val speedText = "%.2f".format(speedRate).trimEnd('0').trimEnd('.') + "x"
        keyVal.text = keyText; speedVal.text = speedText
        floatKeyVal.text = keyText; floatSpeedVal.text = speedText   // 전체화면 플로팅 툴바도 동기화
    }

    private fun hasMic() = ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

    private fun onPlaying() {
        extractFails = 0   // 재생 성공 → 연속 실패 카운터 초기화
        scheduleAutoHide()
        if (recordStarted || scored) return
        if (!playLogged) {
            playLogged = true
            playHistory.add(currentVideoId, titleView.text.toString(), System.currentTimeMillis(), settings.generalYoutube)
            // 간주점프 자동화 입력: 노래방 모드(TJ/금영일 가능성)만 보고, 일반 유튜브는 대상 아님.
            if (!settings.generalYoutube) PlayReporter.report(activity, currentVideoId, titleView.text.toString())
        }
        // 녹음(저장) 또는 채점 중 하나라도 켜져 있으면 마이크를 캡처한다.
        // 채점만 켜진 경우엔 곡이 끝나며 파일을 지워 저장은 남기지 않는다.
        if (!recordingOn && !scoringOn) {
            statusView.text = "🎵 재생 중 (녹음·채점 꺼짐)"
            CrashLog.event(activity, "rec skip: 설정 꺼짐")
            return
        }
        if (!hasMic()) {
            statusView.text = "마이크 권한이 없어 재생만 합니다."
            CrashLog.event(activity, "rec skip: 마이크 권한 없음")
            return
        }
        val dir = Storage.recordingsDir(activity, settings.storageMode)
        val safe = titleView.text.toString().replace(Regex("[^가-힣A-Za-z0-9]+"), "_").trim('_').take(30).ifEmpty { "노래" }
        val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.KOREA).format(java.util.Date())
        val file = File(dir, "${safe}_${currentVideoId}_${ts}.wav")
        // 마이크(AudioRecord)를 재생 시작과 동시에 열면 일부 헤드유닛(씨라이언7)에서 오디오 HAL이
        // 라우팅을 재구성하며 반주 소리가 묵음이 되는 사례(FB2862)가 있어, 재생이 먼저 안정되도록
        // 약간 늦춰서 연다. rec 참조를 캡처해 그 사이 곡이 바뀌거나 화면이 닫히면 취소한다.
        val targetRecorder = recorder
        val runnable = Runnable {
            micStartRunnable = null
            if (recorder !== targetRecorder || recorder?.isRecording == true) return@Runnable
            watchAudioDevices()
            audioSnap("pre-mic")
            val err = recorder?.start(file, player?.currentPositionMs() ?: 0L, speedRate) { db ->
                activity.runOnUiThread { if (recorder?.isRecording == true) statusView.text = "🔴 녹음 중… ${"%.0f".format(db)} dBFS" }
            }
            if (err != null) {
                statusView.text = "녹음 시작 실패: $err"
                CrashLog.event(activity, "rec fail: $err")
            } else {
                recordStarted = true; lastRecording = file
                // 순정 마이크(내장) vs USB 마이크(Loostone) 구분 — 씨라이언에서 녹음이 순정 마이크
                // 라우팅을 끊는 문제 진단용. type: 15=BUILTIN_MIC, 11=USB_DEVICE, 22=USB_HEADSET 등.
                val inDevs = runCatching {
                    val am = activity.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                    am.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)
                        .joinToString(";") { "t=${it.type}/${it.productName}" }.take(180)
                }.getOrDefault("?")
                CrashLog.event(activity, "rec start in=[$inDevs]")
                audioSnap("mic+0")
                val diagVideoId = currentVideoId
                for (delay in longArrayOf(1000, 3000, 8000)) ui.postDelayed({
                    if (currentVideoId == diagVideoId && !replaying) audioSnap("mic+${delay}ms")
                }, delay)
                // 마이크 오픈 때 헤드유닛 오디오 HAL이 라우팅을 재구성하면서 ExoPlayer의
                // AudioTrack(실제 출력 연결)이 끊긴 채로 남는 사례(FB3428/FB3459) — 볼륨·재생
                // 상태 재확인(v7.46)만으론 안 고쳐짐이 재현됐다. 운영자가 수동으로 타임바를
                // 움직이면 소리가 돌아온다는 신고(FB3459)로 보아, seekTo 가 ExoPlayer 내부
                // AudioTrack을 재생성시켜 고치는 것으로 추정 — 같은 위치로 강제 seek 해 흉내낸다.
                // 이 무음은 BYD 가 마이크를 쥔 기기(씨라이언7 계열)에서만 신고됐다. 다른 차(디링크3)에서는
                // 위치 이동이 곡 앞부분을 끊기만 하므로 실행하지 않는다.
                if (targetRecorder?.bydOwnsMic == true) {
                    val targetVideoId = currentVideoId
                    ui.postDelayed({
                        if (currentVideoId == targetVideoId && !replaying) {
                            audioSnap("pre-seek")
                            player?.setVolume(if (remoteMuted) 0f else 1f)
                            // 같은 위치로 seek 하면 ExoPlayer 가 최적화로 건너뛸 수 있어, 체감 안 되는
                            // 50ms 뒤로 걸어 반드시 실제 seek(=AudioTrack 재생성)가 일어나게 한다.
                            player?.seekTo((player?.currentPositionMs() ?: 0L) + 50)
                            player?.play()
                            CrashLog.event(activity, "audio seek 강제 실행")
                        }
                    }, 300)
                }
            }
        }
        micStartRunnable = runnable
        ui.postDelayed(runnable, 400)
    }

    /** 진단(반주 무음 FB3428/3459/3496): 마이크 오픈 전후 오디오 상태를 한 줄로 남긴다. */
    private fun audioSnap(tag: String) {
        runCatching {
            val am = activity.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
            val vol = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
            val pb = am.activePlaybackConfigurations.joinToString(",") { "u${it.audioAttributes.usage}" }
            val rec = am.activeRecordingConfigurations.joinToString(",") { "s${it.clientAudioSource}" }
            CrashLog.event(
                activity,
                "audio $tag mode=${am.mode} musicVol=$vol/$max mute=${am.isStreamMute(android.media.AudioManager.STREAM_MUSIC)} " +
                    "musicActive=${am.isMusicActive} pb=[$pb] rec=[$rec] accompPeak=${recorder?.takeAccompPeak()} ${player?.audioDiag()}",
            )
        }
    }

    /** 진단: 재생 중 오디오 장치(출력/입력)가 추가·제거되는 순간(헤드유닛 HAL 재구성)을 기록한다. */
    private fun watchAudioDevices() {
        if (audioDeviceCb != null) return
        val cb = object : android.media.AudioDeviceCallback() {
            private fun names(l: Array<out android.media.AudioDeviceInfo>) =
                l.joinToString(";") { "t=${it.type}/${it.productName}/${if (it.isSink) "out" else "in"}" }
            override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>) {
                CrashLog.event(activity, "audiodev +[${names(added)}]")
            }
            override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>) {
                CrashLog.event(activity, "audiodev -[${names(removed)}]")
            }
        }
        audioDeviceCb = cb
        runCatching {
            (activity.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager)
                .registerAudioDeviceCallback(cb, ui)
        }
    }

    private fun onEnded() {
        CrashLog.event(activity, "onEnded scored=$scored recStarted=$recordStarted")
        if (scored) { onSongEnd(); return }
        if (!recordStarted) {
            // 녹음·채점을 켰어도 마이크를 못 열었거나(권한·장치) 시작에 실패했으면 여기로 온다.
            // 예전엔 이 경우 아무것도 안 하고 return 해 다음곡 진행이 영구히 멈췄다.
            // 마이크 오픈 지연(400ms) 중에 곡이 끝난 경우도 포함 — 뒤늦게 열리면 안 되니 취소.
            micStartRunnable?.let { ui.removeCallbacks(it) }; micStartRunnable = null
            scored = true
            statusView.text = if (!recordingOn && !scoringOn) "🎵 재생 완료"
                else "🎵 재생 완료 (마이크를 못 열어 녹음·채점 없음)"
            scheduleAfterSong()
            onSongEnd()
            return
        }
        scored = true
        val rec = recorder
        activity.lifecycleScope.launch {
            // recorder.stop() 은 녹음 워커 스레드를 join(최대 1.5초)으로 기다린다 — 메인 스레드에서
            // 그대로 부르면 채점이 꺼져 있어도 노래 종료마다 화면이 1초 넘게 멈춘 듯 보였다.
            val file = withContext(Dispatchers.IO) { rec?.stop() }
            onSongEnd()   // 녹음 마이크 종료 뒤 USB HID 를 다시 잡아 버튼 읽기를 재개한다(채점은 계속 진행)
            if (file == null || !file.exists()) { statusView.text = "녹음 파일이 없습니다."; return@launch }
            // 채점만 켜진 경우(녹음 저장 off) 파일을 남기지 않으므로 다시듣기도 없다.
            val keepRecording = recordingOn
            lastRecording = if (keepRecording) file else null
            showPostSong()
            if (!scoringOn) {
                saveRecording(file, -1)
                statusView.text = "🎵 녹음 저장됨 — 다시듣기로 들어보세요"
                scheduleAfterSong()
                return@launch
            }
            // 채점 동안 화면이 멈춘 듯 보이지 않게 진행 표시(점 애니메이션)
            var scoringDots = 0
            val scoringTicker = object : Runnable {
                override fun run() {
                    statusView.text = "🎯 채점 중" + ".".repeat(1 + scoringDots % 3)
                    scoringDots++
                    ui.postDelayed(this, 400)
                }
            }
            ui.post(scoringTicker)
            // 채점에 필요한(다운샘플된) 데이터만 뽑고 녹음 버퍼(~50MB)는 즉시 해제
            var accomp: Pair<FloatArray, Int>? = null
            val voicePair = withContext(Dispatchers.Default) {
                runCatching {
                    accomp = rec!!.accompForScoring()
                    rec.voiceForScoring()
                }.getOrNull()
            }
            recorder = null
            // 멜로디 대조 채점(기본): 반주에서 추출한 가이드 멜로디와 음정을 직접 비교.
            // 반주에서 멜로디를 못 뽑거나 옵션이 꺼져 있으면 기존 자체 채점.
            val result: ScoringEngine.Score? = withContext(Dispatchers.Default) {
                runCatching {
                    if (accomp != null) {
                        MelodyScorer.score(
                            voicePair!!.first, voicePair.second, accomp!!.first, accomp!!.second,
                            leniency = settings.scoreLeniency,
                        )
                    } else {
                        ScoringEngine.score(voicePair!!.first, voicePair.second, accomp?.first, accomp?.second ?: 0, settings.scoreLeniency)
                    }
                }.getOrNull()
            }
            ui.removeCallbacks(scoringTicker)
            if (keepRecording) saveRecording(file, result?.total ?: -1)
            else runCatching { file.delete() }   // 채점 전용 — 파일 안 남김
            result?.let { playHistory.setScore(currentVideoId, it.total, it.breakdown) }
            if (result == null) {
                statusView.text = if (keepRecording) "채점 실패 — 녹음은 저장됨" else "채점 실패 — 다시 시도하세요"
            } else {
                statusView.text = if (keepRecording) "🎯 ${result.total}점 — 다시듣기로 들어보세요" else "🎯 ${result.total}점"
                showScore(result)
            }
            scheduleAfterSong()
        }
    }

    private fun showScore(result: ScoringEngine.Score) {
        scoreNum.text = "${result.total}"
        scoreGrade.text = when {
            result.total >= 95 -> "🏆 완벽한 무대!"
            result.total >= 88 -> "✨ 명 가수!"
            result.total >= 80 -> "🔥 열창!"
            else -> "👏 잘했어요!"
        }
        scoreDetail.text = result.breakdown.lines().drop(1).filterNot { it.startsWith("(") }.joinToString("\n")
        lastScore = result.total; lastBreakdown = scoreDetail.text.toString()   // 세컨드스크린 노출
        publishSnapshot()
        queue.reload()
        activity.findViewById<Button>(R.id.embed_score_next).visibility =
            if (queue.size() > 0) View.VISIBLE else View.GONE
        scoreOverlay.visibility = View.VISIBLE
    }

    private fun saveRecording(file: File, score: Int) {
        recordings.add(RecordingItem(file.absolutePath, currentVideoId, titleView.text.toString(), score, System.currentTimeMillis()))
        // 용량 정리(listFiles·stat·delete)는 SD카드가 블랙박스에 점유되면 수백ms 걸린다 — 메인 스레드에서 뺀다.
        val dir = file.parentFile ?: file
        val max = settings.maxStorageBytes
        activity.lifecycleScope.launch {
            val pruned = withContext(Dispatchers.IO) { Storage.pruneToLimit(dir, max) }
            if (pruned.isNotEmpty()) recordings.removeByPaths(pruned)
        }
    }

    /** 곡이 끝난 뒤: 다시듣기 버튼 노출, 예약 있으면 다음곡 버튼. */
    private fun showPostSong() {
        replayBtn.visibility = if (lastRecording != null) View.VISIBLE else View.GONE
        queue.reload()
        nextBtn.visibility = if (queue.size() > 0) View.VISIBLE else View.GONE
        introJumpWrap.visibility = View.GONE; stopIntroJumpPulse(); introJumpSec = null   // 곡 끝난 뒤(채점 화면)엔 점프 의미 없음
    }

    private fun stopSong() {
        CrashLog.event(activity, "stopSong recStarted=$recordStarted scored=$scored replaying=$replaying")
        cancelCountdown()
        if (replaying) { endReplay(); onSongEnd(); return }
        player?.pause()
        // 녹음·채점이 켜져 있었고 실제로 녹음이 시작됐으면 채점 화면으로(onEnded).
        // 그게 아니면(녹음·채점 꺼짐 등) 종료 버튼은 곧장 검색화면으로 나간다 —
        // 예전엔 showPostSong() 으로 재생화면에 머물러 '종료를 눌러도 검색으로 안 간다'는
        // 문제가 있었다.
        if (recordStarted && !scored) onEnded() else { onSongEnd(); close() }
    }

    private fun playNext() {
        val next = queue.pollFirst() ?: run { statusView.text = "예약된 곡이 없습니다"; return }
        load(next.videoId, next.title)
    }

    private fun playReserved(item: QueueItem) {
        queue.removeByVideoId(item.videoId)
        load(item.videoId, item.title)
    }

    // 곡 끝난 뒤: 예약 있으면 10초 뒤 다음곡, 없으면 10초 뒤 검색으로.
    private fun scheduleAfterSong() {
        queue.reload()
        val next = queue.peekFirst()
        if (next != null) startAutoAdvance(next) else startAutoAdvanceToSearch()
    }

    // ── 곡 끝나고 아무것도 안 누르면 10초 뒤 다음 예약곡 ──
    private fun startAutoAdvance(next: QueueItem) {
        cancelCountdown()
        val r = object : Runnable {
            var n = 10
            override fun run() {
                if (n <= 0) { countdown = null; playNext(); return }
                showCountdown("${n}초 후 다음 예약곡 ▶ '${next.title}'")
                n--; ui.postDelayed(this, 1000)
            }
        }
        countdown = r; ui.post(r)
    }

    // ── 예약이 없으면 10초 뒤 검색 화면으로 ──
    private fun startAutoAdvanceToSearch() {
        cancelCountdown()
        val r = object : Runnable {
            var n = 10
            override fun run() {
                if (n <= 0) { countdown = null; close(); return }
                showCountdown("${n}초 후 검색으로 돌아갑니다")
                n--; ui.postDelayed(this, 1000)
            }
        }
        countdown = r; ui.post(r)
    }

    /** 카운트다운은 상태줄과 채점 화면 양쪽에 — 채점 화면이 상태줄을 덮기 때문. */
    private fun showCountdown(text: String) {
        statusView.text = text
        scoreNextInfo.text = text
        scoreNextInfo.visibility = View.VISIBLE
        lastCountdown = text; publishSnapshot()   // 태블릿에도 카운트다운 미러링
    }

    private fun cancelCountdown() {
        countdown?.let { ui.removeCallbacks(it) }
        countdown = null
        scoreNextInfo.visibility = View.GONE
        if (lastCountdown.isNotEmpty()) { lastCountdown = ""; publishSnapshot() }
    }

    // ── 재생 위치 seek 바 갱신(실제 재생 중일 때만 — 정지 후 보간으로 계속 흐르는 것 방지) ──
    private val songTicker = object : Runnable {
        override fun run() {
            if (!fullscreen && !replaying && player?.isPlaying() == true) {
                val dur = player?.durationMs() ?: 0L
                if (dur > 0) {
                    val pos = (player?.currentPositionMs() ?: 0L).coerceIn(0, dur)
                    seek.max = dur.toInt()
                    if (!seekDragging) seek.progress = pos.toInt()
                    timeView.text = "${fmt(pos.toInt())} / ${fmt(dur.toInt())}"
                }
            }
            // 간주점프 지점을 이미 지났으면(눌렀든 자연 재생으로 지나쳤든) 버튼을 자동으로 숨긴다.
            val js = introJumpSec
            if (!replaying && js != null && introJumpWrap.visibility == View.VISIBLE) {
                val posSec = (player?.currentPositionMs() ?: 0L) / 1000.0
                if (posSec >= js) { introJumpWrap.visibility = View.GONE; stopIntroJumpPulse() }
            }
            publishSnapshot()   // 뒷좌석 태블릿 싱크용(재생·일시정지·채점 상태 모두)
            ui.postDelayed(this, 400)
        }
    }

    /** 뒷좌석 태블릿용 현재 재생 스냅샷을 메인스레드에서 publish(HTTP 워커가 @Volatile 로 읽음). */
    private fun publishSnapshot() {
        if (!SecondScreenState.enabled) return
        val p = player
        val (pos, at) = p?.clock() ?: (0L to 0L)
        val phase = when {
            replaying -> "replay"
            scoreOverlay.visibility == View.VISIBLE -> "scoring"
            p == null -> "idle"
            else -> "playing"
        }
        SecondScreenState.publishPlay(
            SecondScreenState.PlaySnap(
                videoId = currentVideoId,
                title = titleView.text.toString(),
                streamUrl = p?.tabletStreamUrl(),
                streamUrlLow = p?.tabletStreamUrlLow(),
                positionMs = pos,
                atNanos = at,
                durationMs = p?.durationMs() ?: 0L,
                isPlaying = p?.isPlaying() == true,
                speed = p?.speed() ?: 1f,
                phase = phase,
                score = lastScore,
                breakdown = lastBreakdown,
                countdown = lastCountdown,
                hasIntroJump = com.cseini.byd.karaoke.data.IntroJumps.jumpSecFor(currentVideoId) != null,
            ),
        )
    }

    // ── 예약 목록(옆) 갱신 ──
    private val queuePoll = object : Runnable {
        override fun run() { refreshQueueSide(); ui.postDelayed(this, 5000) }
    }

    private var queueSideBound = false

    private fun refreshQueueSide() {
        // 재생 화면 예약은 상단 '다음곡' 배너로 흐르게 한다(전체화면에서도 유지 — 옆 목록은 안 쓴다).
        queueSide.visibility = View.GONE
        queue.reload()
        val items = queue.all()
        if (items.isEmpty()) {
            nextBanner.visibility = View.GONE
        } else {
            nextBanner.text = "🎵 다음곡     " + items.joinToString("        ") { it.title }
            nextBanner.visibility = View.VISIBLE
            nextBanner.isSelected = true   // marquee 시작
        }
    }

    // ── 전체화면(패널·예약목록 숨겨 영상만) ──

    // ── 하단 제어영역 자동숨기기(설정, 기본 꺼짐) ──
    // 전체화면 모드는 이미 별도로 bottom 을 GONE 처리하므로(fullscreenTap 이 탭-투-토글을 담당),
    // 자동숨기기는 전체화면이 아닐 때만 작동한다.
    private val autoHideRunnable = Runnable { hideControlsAnimated() }

    /** "컨트롤이 보이는" 시점(재생 시작·다시보기 클릭)마다 호출 — 토글이 켜져 있으면 5초 뒤 숨김을 다시 건다. */
    private fun scheduleAutoHide() {
        ui.removeCallbacks(autoHideRunnable)
        if (settings.autoHideControls && !fullscreen) ui.postDelayed(autoHideRunnable, 5_000)
    }

    private fun cancelAutoHide() {
        ui.removeCallbacks(autoHideRunnable)
        controlsHidden = false
        showControlsBtn.visibility = View.GONE
    }

    private fun hideControlsAnimated() {
        if (fullscreen || controlsHidden || bottom.visibility != View.VISIBLE) return
        controlsHidden = true
        bottom.animate().translationY(bottom.height.toFloat()).setDuration(220)
            .withEndAction { bottom.visibility = View.GONE; bottom.translationY = 0f }.start()
        showControlsBtn.visibility = View.VISIBLE
    }

    private fun showControlsAnimated() {
        ui.removeCallbacks(autoHideRunnable)
        controlsHidden = false
        showControlsBtn.visibility = View.GONE
        if (bottom.visibility != View.VISIBLE) {
            bottom.translationY = bottom.height.toFloat()
            bottom.visibility = View.VISIBLE
            bottom.animate().translationY(0f).setDuration(220).start()
        }
        scheduleAutoHide()   // 토글이 켜져 있으면 다시 보인 시점부터 또 10초 뒤 숨김
    }

    private fun toggleFullscreen() {
        fullscreen = !fullscreen
        if (fullscreen) cancelAutoHide()   // 전체화면은 fullscreenTap 이 컨트롤 노출을 대신 담당
        bottom.visibility = if (fullscreen) View.GONE else View.VISIBLE
        fullscreenBtn.visibility = if (fullscreen) View.GONE else View.VISIBLE
        fullscreenTap.visibility = if (fullscreen) View.VISIBLE else View.GONE
        if (fullscreen) {
            floatToolbar.visibility = View.VISIBLE
            floatToolbar.post { applyFloatToolbarPosition() }   // 실제 크기 확정 후(post) 배치
        } else {
            floatToolbar.visibility = View.GONE
        }
        moveIntroJumpTo(fullscreen)
        applySystemBars()
        refreshQueueSide()
    }

    /** 간주점프 버튼을 전체화면 여부에 맞는 자리로 옮긴다(뷰 하나를 재사용 — 배지·펄스
     * 애니메이션·클릭리스너가 그대로 유지됨). 부모 타입이 달라 LayoutParams 를 다시 잡아준다. */
    private fun moveIntroJumpTo(toFloat: Boolean) {
        (introJumpWrap.parent as? ViewGroup)?.removeView(introJumpWrap)
        if (toFloat) {
            introJumpWrap.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            floatIntroSlot.addView(introJumpWrap)
        } else {
            introJumpWrap.layoutParams = android.widget.LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
            )
            introJumpNormalParent.addView(introJumpWrap, introJumpNormalIndex.coerceAtMost(introJumpNormalParent.childCount))
        }
    }

    /** 저장된 비율 위치를 실제 픽셀 좌표로 변환해 플로팅 툴바에 적용(화면 크기 무관하게 동작). */
    private fun applyFloatToolbarPosition() {
        val parent = overlay as? ViewGroup ?: return
        val maxX = (parent.width - floatToolbar.width).coerceAtLeast(0)
        val maxY = (parent.height - floatToolbar.height).coerceAtLeast(0)
        floatToolbar.x = (settings.floatToolbarXRatio * parent.width).coerceIn(0f, maxX.toFloat())
        floatToolbar.y = (settings.floatToolbarYRatio * parent.height).coerceIn(0f, maxY.toFloat())
    }

    /** 드래그 손잡이(⠿)만 터치 대상 — 다른 버튼 클릭과 안 겹친다. 놓으면 위치를 비율로 저장. */
    private fun setupFloatToolbarDrag() {
        val handle = activity.findViewById<View>(R.id.embed_float_drag_handle)
        var startRawX = 0f; var startRawY = 0f; var startX = 0f; var startY = 0f
        handle.setOnTouchListener { _, e ->
            val parent = overlay as? ViewGroup ?: return@setOnTouchListener false
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    startRawX = e.rawX; startRawY = e.rawY
                    startX = floatToolbar.x; startY = floatToolbar.y
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val maxX = (parent.width - floatToolbar.width).coerceAtLeast(0)
                    val maxY = (parent.height - floatToolbar.height).coerceAtLeast(0)
                    floatToolbar.x = (startX + (e.rawX - startRawX)).coerceIn(0f, maxX.toFloat())
                    floatToolbar.y = (startY + (e.rawY - startRawY)).coerceIn(0f, maxY.toFloat())
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    if (parent.width > 0 && parent.height > 0) {
                        settings.floatToolbarXRatio = floatToolbar.x / parent.width
                        settings.floatToolbarYRatio = floatToolbar.y / parent.height
                    }
                    true
                }
                else -> false
            }
        }
    }

    /**
     * 전체화면일 땐 시스템 하단바(내비게이션)·상태바도 함께 내린다(immersive sticky —
     * 화면 가장자리 스와이프로 잠깐 다시 나온다). 유닛의 하단바가 안드로이드 내비바가
     * 아니라 차량 런처 자체 독이면 효과가 없을 수 있다.
     */
    private var savedPad: IntArray? = null   // 풀스크린 진입 전 [sr.top, sr.bot, es.top, es.bot]

    private fun applySystemBars() {
        val dv = activity.window.decorView
        val sr = activity.findViewById<View>(R.id.search_root)
        val es = activity.findViewById<View>(R.id.embed_screen)
        if (fullscreen) {
            // 진입 전 정상 패딩을 저장한다. 해제 시 fits 가 인셋(예:84)을 패딩으로 다시 얹는데,
            // 거기에 window 확장 잔재가 겹쳐 여백이 두 배가 된다 → 저장해 둔 원래 값으로 되돌린다.
            if (savedPad == null && sr != null && es != null)
                savedPad = intArrayOf(sr.paddingTop, sr.paddingBottom, es.paddingTop, es.paddingBottom)
            dv.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        } else {
            dv.systemUiVisibility = 0
            val p = savedPad ?: return
            savedPad = null
            // fits 가 해제 후 인셋을 패딩으로 얹는 건 dispatch 시점 이후 → 그 뒤에 원래 값으로 덮는다.
            dv.postDelayed({
                sr?.setPadding(sr.paddingLeft, p[0], sr.paddingRight, p[1])
                es?.setPadding(es.paddingLeft, p[2], es.paddingRight, p[3])
                CrashLog.event(activity, "fs.exit restored sr=${p[0]}/${p[1]} es=${p[2]}/${p[3]}")
            }, 400)
        }
    }

    // ── 다시듣기: 영상은 음소거로 처음부터(화면), 소리는 녹음 믹스(MediaPlayer) ──
    private fun startReplay() {
        val file = lastRecording ?: run { statusView.text = "들려줄 녹음이 없습니다"; return }
        if (!file.exists()) { statusView.text = "녹음 파일이 없습니다"; return }
        cancelCountdown()   // 다시듣기 시작하면 자동 넘김/검색복귀 취소
        stopMediaPlayer()
        replaying = true
        replayVideoAligned = false; replaySeekCooldown = 0
        seekRow.visibility = View.GONE          // 노래 seek 바 숨김(진행바 2개 방지)
        // 다시듣기엔 키·속도·종료·다시·다음곡이 의미 없다 — 재생/정지·닫기만 남긴다.
        tuneRow.visibility = View.GONE
        stopBtn.visibility = View.GONE
        retryBtn.visibility = View.GONE
        replayBtn.visibility = View.GONE
        introJumpWrap.visibility = View.GONE; stopIntroJumpPulse(); introJumpSec = null
        nextBtn.visibility = View.GONE
        scoreOverlay.visibility = View.GONE
        player?.setVolume(0f)                    // 영상 음소거(소리는 녹음 믹스로)
        player?.seekTo(0)
        player?.play()
        mediaPlayer = MediaPlayer().apply {
            runCatching {
                setDataSource(file.absolutePath)
                setOnCompletionListener { endReplay() }
                prepare(); start()
                replaySeek.max = duration; replaySeek.progress = 0
                replayRow.visibility = View.VISIBLE
                replayPlay.text = "⏸ 정지"
                statusView.text = "▶ 내 노래 다시 듣는 중"
                restartTicker(replayTicker)
            }.onFailure { statusView.text = "재생 실패: ${it.message}"; endReplay() }
        }
    }

    private fun endReplay() {
        ui.removeCallbacks(replayTicker)
        stopMediaPlayer()
        player?.pause()
        replaying = false
        replayRow.visibility = View.GONE
        replayPlay.text = "▶ 재생"
        seekRow.visibility = View.VISIBLE
        tuneRow.visibility = View.VISIBLE
        stopBtn.visibility = View.VISIBLE
    }

    private val replayTicker = object : Runnable {
        override fun run() {
            val mp = mediaPlayer ?: return
            // 일시정지 중엔 갱신할 게 없으니 재등록도 하지 않는다(재생 버튼이 다시 건다).
            if (!runCatching { mp.isPlaying }.getOrDefault(false)) {
                replayPlay.text = "▶ 재생"
                return
            }
            runCatching {
                val pos = mp.currentPosition
                replaySeek.progress = pos
                replayPlay.text = "⏸ 정지"
                // 영상(음소거)을 녹음 소리 위치에 맞춤: 매 틱 seek 하면 재버퍼링으로 끊기므로
                // 실제 재생이 시작되면 '한 번'만 정렬하고, 이후엔 크게 어긋날 때만(1.5초↑) 드물게 재정렬.
                if (player?.isPlaying() == true) {
                    if (replaySeekCooldown > 0) replaySeekCooldown--
                    val drift = kotlin.math.abs((player?.currentPositionMs() ?: 0L) - pos)
                    if (!replayVideoAligned) {
                        player?.seekTo(pos.toLong()); replayVideoAligned = true; replaySeekCooldown = 20
                    } else if (drift > 1500 && replaySeekCooldown == 0) {
                        player?.seekTo(pos.toLong()); replaySeekCooldown = 20
                    }
                }
            }
            ui.postDelayed(this, 300)
        }
    }

    private fun toggleReplay() {
        val mp = mediaPlayer ?: return
        runCatching {
            if (mp.isPlaying) { mp.pause(); player?.pause(); replayPlay.text = "▶ 재생" }
            else { mp.start(); player?.play(); replayPlay.text = "⏸ 정지"; restartTicker(replayTicker) }
        }
    }

    private fun stopMediaPlayer() {
        ui.removeCallbacks(replayTicker)
        mediaPlayer?.run { runCatching { if (isPlaying) stop() }; release() }
        mediaPlayer = null
    }

    private fun fmt(ms: Int): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

    // ── 마이크 버튼(리모컨) 제어: 재생 중일 때만 동작 ──
    /** 다음 예약곡으로. 예약이 없으면 아무것도 하지 않는다. */
    fun remoteNext() {
        if (!isShowing) return
        cancelCountdown()
        queue.reload()
        if (queue.size() > 0) playNext() else statusView.text = "예약된 곡이 없습니다"
    }

    /** 노래 종료(채점). 다시듣기 중이면 재생만 멈춘다. */
    fun remoteStop() {
        if (!isShowing) return
        stopSong()
    }

    /** 간주점프: 데이터가 있는 곡만(introJumpWrap 이 보일 때만) 그 지점으로 seek. */
    fun remoteIntroJump() {
        if (!isPlayingSong) return
        val jumpSec = com.cseini.byd.karaoke.data.IntroJumps.jumpSecFor(currentVideoId) ?: return
        player?.seekTo((jumpSec * 1000).toLong())
        // 한 번이라도 써봤으면 새 기능 안내는 그만 — 배지·강조 애니메이션 영구 종료.
        if (!settings.introJumpUsed) {
            settings.introJumpUsed = true
            stopIntroJumpPulse()
            introJumpBadge.visibility = View.GONE
        }
    }

    /** 데이터 있는 곡이면 버튼 노출. 아직 안 써본 사용자에겐 배지+살짝 튀는 강조 애니메이션으로 새 기능임을 알린다. */
    private fun showIntroJumpIfAvailable(videoId: String) {
        val jumpSec = com.cseini.byd.karaoke.data.IntroJumps.jumpSecFor(videoId)
        introJumpSec = jumpSec
        val available = jumpSec != null
        introJumpWrap.visibility = if (available) View.VISIBLE else View.GONE
        stopIntroJumpPulse()
        if (!available) return
        if (settings.introJumpUsed) {
            introJumpBadge.visibility = View.GONE
            return
        }
        introJumpBadge.visibility = View.VISIBLE
        introJumpPulse = android.animation.ObjectAnimator.ofFloat(introJumpBtn, "scaleX", 1f, 1.12f, 1f).apply {
            duration = 500; repeatCount = 5; startDelay = 400; start()
        }
        android.animation.ObjectAnimator.ofFloat(introJumpBtn, "scaleY", 1f, 1.12f, 1f).apply {
            duration = 500; repeatCount = 5; startDelay = 400; start()
        }
    }

    private fun stopIntroJumpPulse() {
        introJumpPulse?.cancel(); introJumpPulse = null
        introJumpBtn.scaleX = 1f; introJumpBtn.scaleY = 1f
    }

    /**
     * 뒤로(마이크 버튼 더블탭): 채점 화면이면 검색으로 닫고 true.
     * 노래 재생 중이면 실수로 곡이 꺼지지 않게 무시하고 true(소비만).
     */
    fun remoteBack(): Boolean {
        if (!isShowing) return false
        if (scoreOverlay.visibility == View.VISIBLE) close() // 채점 → 검색
        return true
    }

    /** 노래(채점 화면 아님)가 진행 중인지 — 매핑된 음성검색이 곡을 방해하지 않게 하는 판별용. */
    val isPlayingSong: Boolean get() = isShowing && scoreOverlay.visibility != View.VISIBLE

    private var remoteMuted = false

    /** 반주 음소거 토글(목소리 마이크는 그대로). 재생 중일 때만. */
    fun remoteMuteToggle() {
        if (!isPlayingSong) return
        remoteMuted = !remoteMuted
        player?.setVolume(if (remoteMuted) 0f else 1f)
        statusView.text = if (remoteMuted) "🔇 반주 음소거 (한 번 더 누르면 해제)" else ""
    }

    /** 일시정지/재생 토글. 재생 중일 때만. */
    fun remotePauseToggle() {
        if (!isPlayingSong) return
        if (player?.isPlaying() == true) player?.pause() else player?.play()
        publishSnapshot()   // 태블릿에 일시정지/재개 즉시 반영
    }

    /** 녹음함/랭킹에서 저장된 녹음을 임베드로 다시 듣기(채점·녹음 없이, 영상은 음소거). */
    fun replayRecording(item: RecordingItem) {
        overlay.visibility = View.VISIBLE
        cancelCountdown()
        stopMediaPlayer()
        player?.release()
        currentVideoId = item.videoId
        titleView.text = item.title
        recordStarted = false; scored = true; playLogged = true; replaying = false; fullscreen = false
        applySystemBars()   // 전체화면 상태에서 넘어와도 시스템 바 복원
        lastRecording = File(item.path)
        scoreOverlay.visibility = View.GONE
        replayBtn.visibility = View.GONE
        nextBtn.visibility = View.GONE
        retryBtn.visibility = View.GONE
        introJumpWrap.visibility = View.GONE; stopIntroJumpPulse(); introJumpSec = null
        seekRow.visibility = View.GONE
        tuneRow.visibility = View.GONE   // 다시듣기 — 키·속도·종료 숨김
        stopBtn.visibility = View.GONE
        bottom.visibility = View.VISIBLE
        fullscreenBtn.visibility = View.VISIBLE
        fullscreenTap.visibility = View.GONE
        queueSide.visibility = View.GONE
        val file = lastRecording
        if (file == null || !file.exists()) { statusView.text = "녹음 파일이 없습니다"; return }
        // 영상(음소거·가사)만 화면용으로, 소리는 저장된 믹스(MediaPlayer)로 재생.
        val cb = PlayerCallbacks(
            onPlaying = {}, onEnded = {}, onTime = {},
            onError = { statusView.text = "▶ 저장된 노래 재생 (영상 없이)" },
        )
        player = StreamPlayer(activity, container, activity.lifecycleScope, cb, null, lowRes = true)
        keySemitones = 0; speedRate = 1.0f; applyTune()   // 저장된 녹음 재생은 원본 속도·키로
        player?.setVolume(0f)
        if (currentVideoId.isNotBlank()) player?.load(currentVideoId)
        replaying = true
        replayVideoAligned = false; replaySeekCooldown = 0
        mediaPlayer = MediaPlayer().apply {
            runCatching {
                setDataSource(file.absolutePath)
                setOnCompletionListener { endReplay() }
                prepare(); start()
                replaySeek.max = duration; replaySeek.progress = 0
                replayRow.visibility = View.VISIBLE
                replayPlay.text = "⏸ 정지"
                statusView.text = "▶ 저장된 노래 재생 중"
                restartTicker(replayTicker)
            }.onFailure { statusView.text = "재생 실패: ${it.message}"; endReplay() }
        }
        restartTicker(queuePoll)
    }

    fun close() {
        // 튕김 추적: 어떤 경로가 close 를 불렀는지 기록
        runCatching {
            val caller = Throwable().stackTrace.drop(1).take(3).joinToString(" < ") { "${it.methodName}:${it.lineNumber}" }
            CrashLog.event(activity, "player.close < $caller")
        }
        cancelCountdown()
        ui.removeCallbacks(songTicker); ui.removeCallbacks(queuePoll); ui.removeCallbacks(replayTicker)
        micStartRunnable?.let { ui.removeCallbacks(it) }; micStartRunnable = null
        audioDeviceCb?.let { cb ->
            runCatching {
                (activity.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager)
                    .unregisterAudioDeviceCallback(cb)
            }
        }
        audioDeviceCb = null
        cancelAutoHide()
        bottom.visibility = View.VISIBLE
        stopMediaPlayer()
        recorder?.let { if (it.isRecording) it.stop() }
        recorder = null
        player?.release(); player = null
        container.removeAllViews()
        // 반주·목소리 PCM 버퍼(수십 MB)는 재생 화면을 떠나면 돌려준다.
        MixRecorder.releaseBuffers()
        scoreOverlay.visibility = View.GONE
        if (fullscreen) toggleFullscreen()
        overlay.visibility = View.GONE
        // 세컨드스크린 세션 중이면 곡 사이·검색 중에도 프로세스가 회수되지 않게 FGS 를 유지한다.
        if (!SecondScreenState.enabled) com.cseini.byd.karaoke.media.KeepAliveService.stop(activity)
        SecondScreenState.publishPlay(SecondScreenState.PlaySnap())   // 태블릿엔 idle 로
        onClose()
    }
}

/** 임베드 예약 목록 어댑터(item_queue_side 재사용). */
private class EmbedQueueAdapter(
    val onPlay: (QueueItem) -> Unit,
    val onDelete: (QueueItem) -> Unit,
) : RecyclerView.Adapter<EmbedQueueAdapter.VH>() {
    private val items = ArrayList<QueueItem>()
    fun submit(list: List<QueueItem>) { items.clear(); items.addAll(list); notifyDataSetChanged() }
    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.q_title)
        val delete: TextView = v.findViewById(R.id.q_delete)
    }
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_queue_side, parent, false))
    override fun getItemCount() = items.size
    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.title.text = "${position + 1}. ${item.title}"
        holder.title.setOnClickListener { onPlay(item) }
        holder.delete.setOnClickListener { onDelete(item) }
    }
}
