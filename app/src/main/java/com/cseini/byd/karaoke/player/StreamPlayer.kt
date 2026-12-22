// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.cseini.byd.karaoke.audio.MixRecorder
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamExtractor
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.IOException

/**
 * 오디오 체인: [Sonic(키·속도)] → [반주 탭]. 기본 체인과 달리 탭을 Sonic 뒤에 두어
 * 녹음/채점이 실제 들린 소리와 일치한다(키·속도 0/1.0 이면 Sonic 은 비활성 = 기존과 동일).
 */
@UnstableApi
private class ShiftThenTapChain(tap: AudioProcessor) : DefaultAudioSink.AudioProcessorChain {
    private val sonic = SonicAudioProcessor()
    private val processors = arrayOf(sonic, tap)
    override fun getAudioProcessors(): Array<AudioProcessor> = processors
    override fun applyPlaybackParameters(p: PlaybackParameters): PlaybackParameters {
        sonic.setSpeed(p.speed)
        sonic.setPitch(p.pitch)
        return p
    }
    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean): Boolean = false
    override fun getMediaDuration(playoutDuration: Long): Long = sonic.getMediaDuration(playoutDuration)
    override fun getSkippedOutputFrameCount(): Long = 0L
}

/**
 * 재생 방식 B — NewPipe 로 유튜브 스트림을 추출해 네이티브 ExoPlayer 로 직접 재생.
 * 광고·로그인 없음, 임베드 차단과 무관하게 공개 영상이면 재생된다.
 * 유튜브가 추출 방식을 바꾸면 NewPipeExtractor 버전 업데이트가 필요할 수 있다.
 */
@UnstableApi
class StreamPlayer(
    context: Context,
    container: FrameLayout,
    private val scope: CoroutineScope,
    private val cb: PlayerCallbacks,
    private val recorder: MixRecorder? = null,
    // 다시듣기 전용: 가사 화면만 필요하므로 가장 가벼운 저화질 영상만 재생(구형 헤드유닛 끊김 방지).
    private val lowRes: Boolean = false,
) : KaraokePlayer {

    companion object {
        /** 재생 화질 상한(p). 차량 화면 크기 대비 그 이상은 디코딩 부담만 커진다. */
        private const val MAX_RESOLUTION = 720
    }

    private val appContext = context.applicationContext
    private val playerView = PlayerView(context)

    // 오디오 포커스를 명시적으로 요청·처리한다 — 이전엔 이게 없어서(ExoPlayer 기본값은
    // handleAudioFocus=false) 다른 앱이 오디오 스트림을 가져가도 우리는 통보를 못 받고
    // "재생 중"으로 착각한 채 무음이 되는 문제가 있었다(헤드유닛 재부팅 전까지 복구 안 됨,
    // 사용자 제보: "다른 프로그램 실행 후 노래방 소리가 안 남"). exo 초기화보다 먼저 선언
    // 해야 한다(buildExo 안에서 참조).
    private val audioAttrs = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    private val exo = buildExo(context, recorder)

    private fun buildExo(context: Context, rec: MixRecorder?): ExoPlayer {
        if (rec == null) return ExoPlayer.Builder(context)
            .setAudioAttributes(audioAttrs, /* handleAudioFocus= */ true)
            .build()
        // 반주 오디오를 합성 녹음(MixRecorder)에 넘기기 위해 오디오 처리 체인에 프로세서를 끼운다.
        // 키(피치)·속도 변경은 Sonic 이 처리하며, 우리 탭을 Sonic '뒤'에 두어
        // 녹음·채점이 실제로 들린 소리(키·속도 반영)와 같아지게 한다.
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = object : ForwardingAudioSink(
                DefaultAudioSink.Builder(context)
                    .setAudioProcessorChain(ShiftThenTapChain(rec.accompProcessor))
                    .build(),
            ) {
                override fun flush() {
                    rec.onSinkFlush()
                    super.flush()
                }
            }
        }
        // 재생 시작 전 버퍼를 고정(2.5초)해 디코딩 앞섬(반주 지터)을 매번 일정하게 한다.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                2500,
                2500,
            )
            .build()
        return ExoPlayer.Builder(context, renderers)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, /* handleAudioFocus= */ true)
            .build()
    }
    private val handler = Handler(Looper.getMainLooper())
    private var loadToken = 0

    // ExoPlayer 는 메인 스레드에서만 접근 가능하므로, 재생 위치를 여기서 캐시하고
    // 녹음 스레드(MixRecorder)는 캐시값+경과시간 보간으로 읽는다.
    // 두 값을 원자적으로 갱신하기 위해 하나의 Pair 로 통합(비원자 읽기 방지).
    @Volatile private var cached: Pair<Long, Long> = 0L to 0L  // (cachedPositionMs, cachedAtNanos)

    // 뒷좌석 태블릿 세컨드스크린에 넘길 progressive 스트림 URL. 추출 스레드(IO)에서 쓰고 티커(메인)에서 읽는다.
    @Volatile private var tabletUrl: String? = null      // 직접재생용(고화질)
    @Volatile private var tabletUrlLow: String? = null   // 프록시 중계용(저화질)

    private val ticker = object : Runnable {
        override fun run() {
            if (exo.isPlaying) {
                val pos = exo.currentPosition
                val nanos = System.nanoTime()
                cached = pos to nanos
                cb.onTime(pos / 1000f)
            }
            handler.postDelayed(this, 200)
        }
    }

    // ── 운행 중 헤드유닛 화면 숨김(반주와 태블릿 싱크용 재생은 계속) ──
    @Volatile private var hostHidden = false
    private val hostCover = android.widget.TextView(context).apply {
        setTextColor(0xFFFFFFFF.toInt()); setBackgroundColor(0xFF000000.toInt())
        textSize = 18f; gravity = android.view.Gravity.CENTER; setPadding(40, 40, 40, 40)
        visibility = android.view.View.GONE
        isClickable = true
    }

    /** 운행 중 영상 화면 가림 켜기/끄기 — 메인 스레드에서만 부른다. 가려도 재생(반주)·녹음은 그대로다. */
    fun setHostHidden(hidden: Boolean, text: String = "") {
        if (hidden && hostCover.text.toString() != text) hostCover.text = text
        if (hostHidden == hidden) return
        hostHidden = hidden
        hostCover.visibility = if (hidden) android.view.View.VISIBLE else android.view.View.GONE
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, hidden)
            .build()
    }

    init {
        com.cseini.byd.karaoke.DrivingGuard.attach(context, this)
        YouTubeDownloader.ensureInit()
        // 노래 부를 땐 앱 버튼(정지 등)만 쓰므로 ExoPlayer 기본 재생 컨트롤(앞/뒤·멈춤)은 숨긴다.
        playerView.useController = false
        // 영상을 컨테이너 영역 안에 비율 그대로 맞춘다(짧은 쪽 기준 fit — 크롭 없이 전부 보이게).
        playerView.resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
        container.addView(
            playerView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        container.addView(
            hostCover,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        playerView.player = exo
        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                recorder?.setPlaying(isPlaying)
                if (isPlaying) cb.onPlaying()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_BUFFERING || state == Player.STATE_READY) {
                    com.cseini.byd.karaoke.CrashLog.event(context, "exo state=$state pos=${exo.currentPosition} buf=${exo.totalBufferedDuration}")
                }
                if (state != Player.STATE_ENDED) return
                // 실제로 곡 끝까지 재생됐을 때만 종료 처리. 어라운드뷰(후진·컨시그널)나 외부
                // 오디오 개입으로 재생이 중간에 끊겨 ENDED 로 와도, 위치가 끝이 아니면 무시한다.
                val dur = exo.duration
                val pos = exo.currentPosition
                // logcat 은 헤드유닛에서 볼 수 없으므로 파일 로그(설정>이벤트 로그)에 남긴다.
                if (dur <= 0 || pos >= dur - 3000) {
                    com.cseini.byd.karaoke.CrashLog.event(context, "ENDED 처리 pos=$pos/$dur")
                    cb.onEnded()
                } else {
                    com.cseini.byd.karaoke.CrashLog.event(context, "가짜 ENDED 무시 pos=$pos/$dur")
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                com.cseini.byd.karaoke.CrashLog.event(context, "exo playWhenReady=$playWhenReady reason=$reason")
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                com.cseini.byd.karaoke.CrashLog.event(context, "exo suppress=$playbackSuppressionReason")
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                com.cseini.byd.karaoke.CrashLog.event(context, "exo audioSession=$audioSessionId")
            }

            override fun onPlayerError(error: PlaybackException) {
                com.cseini.byd.karaoke.CrashLog.event(context, "재생오류 ${error.errorCodeName} pos=${exo.currentPosition}")
                cb.onError("재생 오류: ${error.errorCodeName}")
            }
        })
        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData,
                error: IOException,
                wasCanceled: Boolean,
            ) {
                // 주소 전체에는 접속 정보가 들어 있어 종류(영상/소리)만 남긴다.
                com.cseini.byd.karaoke.CrashLog.event(
                    context,
                    "받기오류 ${loadEventInfo.uri.getQueryParameter("mime")} ${error.javaClass.simpleName} " +
                        "pos=${exo.currentPosition} bytes=${loadEventInfo.bytesLoaded} ms=${loadEventInfo.loadDurationMs}",
                )
            }
        })
        handler.postDelayed(ticker, 500)
    }

    override fun load(videoId: String) {
        com.cseini.byd.karaoke.DrivingGuard.applyTo(this)
        val token = ++loadToken
        tabletUrl = null  // 곡이 바뀌면 이전 URL 을 태블릿에 넘기지 않는다
        scope.launch {
            val source = withContext(Dispatchers.IO) {
                runCatching { buildMediaSource(videoId) }.getOrNull()
            }
            if (token != loadToken) return@launch  // 그 사이 다른 곡으로 바뀌었으면 버린다
            if (source == null) {
                cb.onError("영상 스트림을 불러오지 못했습니다.\n네트워크를 확인하거나 다른 곡으로 시도해보세요.")
                return@launch
            }
            try {
                exo.setMediaSource(source)
                exo.prepare()
                exo.playWhenReady = true
            } catch (e: Exception) {
                cb.onError("재생 준비 실패: ${e.message}")
            }
        }
    }

    private fun buildMediaSource(videoId: String): MediaSource {
        val url = "https://www.youtube.com/watch?v=$videoId"
        val extractor: StreamExtractor = try {
            ServiceList.YouTube.getStreamExtractor(url).also { it.fetchPage() }
        } catch (e: Exception) {
            if (!YouTubeDownloader.isAnonBlocked(e)) throw e
            // 유튜브가 이 회선의 IPv6 대역을 봇차단(로그인 요구)한 경우 — IPv4 로 다시 붙으면 풀린다.
            com.cseini.byd.karaoke.CrashLog.event(appContext, "yt IPv6 봇차단 감지 → IPv4 재시도 vid=$videoId")
            ServiceList.YouTube.getStreamExtractor(url).also {
                YouTubeDownloader.withIpv4 { it.fetchPage() }
            }
        }
        // 유튜브는 긴 단일 요청을 조이거나 멈춰 곡 초반이 10초쯤 서므로 조각(range)으로 나눠 받는다.
        val dsf = ChunkedDataSource.Factory(DefaultHttpDataSource.Factory().setUserAgent(YouTubeDownloader.USER_AGENT))

        // 뒷좌석 태블릿엔 <video> 로 재생 가능한 단일 progressive URL 하나만 넘긴다(무음 재생).
        if (!lowRes) { tabletUrl = pickTabletStream(extractor); tabletUrlLow = pickTabletStreamLow(extractor) }

        // 다시듣기(lowRes): 소리는 녹음 파일로 나가므로 오디오 트랙 없이 가장 낮은 화질 영상만.
        // 단일 트랙 progressive 라 병합(MergingMediaSource)·고화질 디코딩 부담이 없어 훨씬 부드럽다.
        if (lowRes) {
            val muxedLow = extractor.videoStreams
                .filter { it.content.isNotEmpty() && resolutionValue(it.resolution) > 0 }
                .minByOrNull { resolutionValue(it.resolution) }
            if (muxedLow != null) {
                return ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(muxedLow.content))
            }
            val videoLow = extractor.videoOnlyStreams
                .filter { it.content.isNotEmpty() && resolutionValue(it.resolution) > 0 }
                .minByOrNull { resolutionValue(it.resolution) }
            if (videoLow != null) {
                return ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(videoLow.content))
            }
            // 영상 스트림이 없으면 아래 일반 경로로 폴백
        }

        // 1) muxed(영상+소리 한 트랙)가 있으면 상한 이하 최고 화질로 단순 재생
        val muxedList = extractor.videoStreams.filter { it.content.isNotEmpty() }
        val muxed = pickCapped(muxedList) ?: muxedList.firstOrNull()
        if (muxed != null) {
            return ProgressiveMediaSource.Factory(dsf)
                .createMediaSource(MediaItem.fromUri(muxed.content))
        }
        // 2) 없으면 video-only + audio 를 합쳐 재생(요즘 유튜브 고화질은 대부분 이 경로)
        val videoList = extractor.videoOnlyStreams.filter { it.content.isNotEmpty() }
        val video = pickCapped(videoList) ?: videoList.firstOrNull()
        val audio = extractor.audioStreams
            .filter { it.content.isNotEmpty() }
            .maxByOrNull { it.averageBitrate }
        if (video != null && audio != null) {
            val v = ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(video.content))
            val a = ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(audio.content))
            return MergingMediaSource(v, a)
        }
        // 3) 소리라도 재생
        if (audio != null) {
            return ProgressiveMediaSource.Factory(dsf).createMediaSource(MediaItem.fromUri(audio.content))
        }
        throw IllegalStateException("재생 가능한 스트림 없음")
    }

    /**
     * 태블릿 <video> 는 단일 트랙 progressive URL 만 재생할 수 있다(DASH 분할·병합 불가).
     * muxed(영상+소리) progressive 를 화질 상한 이하로 고르고, 없으면 video-only progressive.
     * 소리는 태블릿에서 muted 로 버리고 차량 스피커로 듣는다.
     */
    // 직접재생용(WiFi·폰 핫스팟, 태블릿 인터넷 있음): 720p 이하 최고화질.
    private fun pickTabletStream(extractor: StreamExtractor): String? = pickTabletStreamBy(extractor, false)
    // 프록시 중계용(차 핫스팟, 헤드유닛 LTE 로 자기 재생분과 2배 대역폭): 가장 낮은 화질(보통 360p) → 끊김 방지.
    private fun pickTabletStreamLow(extractor: StreamExtractor): String? = pickTabletStreamBy(extractor, true)

    private fun pickTabletStreamBy(extractor: StreamExtractor, lowest: Boolean): String? {
        val muxed = runCatching { extractor.videoStreams }.getOrNull().orEmpty()
            .filter { it.content.isNotEmpty() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        (pick(muxed, lowest) ?: muxed.firstOrNull())?.let { return it.content }
        val videoOnly = runCatching { extractor.videoOnlyStreams }.getOrNull().orEmpty()
            .filter { it.content.isNotEmpty() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        (pick(videoOnly, lowest) ?: videoOnly.firstOrNull())?.let { return it.content }
        return null
    }

    private fun pick(list: List<VideoStream>, lowest: Boolean): VideoStream? =
        if (lowest) list.filter { resolutionValue(it.resolution) > 0 }.minByOrNull { resolutionValue(it.resolution) }
        else pickCapped(list)

    /** "720p60" 같은 문자열에서 화질 숫자만 뽑아 비교용으로. */
    private fun resolutionValue(res: String?): Int =
        res?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 0

    /**
     * 화질 상한 이하에서 가장 좋은 것, 그런 게 없으면 가장 낮은 것.
     * 헤드유닛은 1080p 이상을 소프트 디코딩하다 끊기기 쉽고, 차량 화면에선 720p 면 충분하다.
     */
    private fun pickCapped(list: List<VideoStream>): VideoStream? {
        val known = list.filter { resolutionValue(it.resolution) > 0 }
        return known.filter { resolutionValue(it.resolution) <= MAX_RESOLUTION }
            .maxByOrNull { resolutionValue(it.resolution) }
            ?: known.minByOrNull { resolutionValue(it.resolution) }
    }

    override fun pause() { exo.pause() }
    override fun play() { exo.play() }
    override fun setVolume(v: Float) { exo.volume = v }
    override fun seekTo(ms: Long) { runCatching { exo.seekTo(ms.coerceAtLeast(0)) } }
    override fun isPlaying(): Boolean = exo.isPlaying
    override fun audioDiag(): String =
        "exo vol=${exo.volume} playing=${exo.isPlaying} state=${exo.playbackState} pwr=${exo.playWhenReady} " +
            "suppress=${exo.playbackSuppressionReason} sess=${exo.audioSessionId} pos=${exo.currentPosition}"

    /** 키(반음)·속도 적용. 반음 n → 주파수비 2^(n/12). 속도는 음정에 영향 없음(Sonic 타임스트레치). */
    override fun setKeySpeed(semitones: Int, speed: Float) {
        val pitch = Math.pow(2.0, semitones / 12.0).toFloat()
        exo.playbackParameters = PlaybackParameters(speed.coerceIn(0.5f, 1.5f), pitch)
    }
    override fun durationMs(): Long = exo.duration.let { if (it > 0) it else 0L }
    override fun clock(): Pair<Long, Long> = cached
    override fun speed(): Float = exo.playbackParameters.speed
    override fun tabletStreamUrl(): String? = tabletUrl
    override fun tabletStreamUrlLow(): String? = tabletUrlLow
    override fun currentPositionMs(): Long {
        val (pos, at) = cached
        if (at == 0L) return pos
        val elapsed = (System.nanoTime() - at) / 1_000_000L
        return pos + elapsed
    }

    override fun release() {
        com.cseini.byd.karaoke.DrivingGuard.detach(this)
        loadToken++
        handler.removeCallbacks(ticker)
        runCatching { exo.release() }
        // 곡마다 새 StreamPlayer 를 만들므로, 여기서 자기 뷰를 떼지 않으면 죽은 PlayerView
        // (SurfaceView 포함)가 곡 수만큼 화면 트리에 쌓인다.
        runCatching {
            playerView.player = null
            (playerView.parent as? ViewGroup)?.removeView(playerView)
        }
    }
}
