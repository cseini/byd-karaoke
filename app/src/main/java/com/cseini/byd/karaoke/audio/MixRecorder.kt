// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.cseini.byd.karaoke.data.SettingsStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * 반주(ExoPlayer 오디오)와 마이크 목소리를 한 트랙으로 합성 녹음한다.
 *
 * 핵심: 반주 PCM 을 재생 시작(곡 0초)부터 시간순으로 담고(accompBuffer[k] = 곡 k/rate 초),
 * 녹음은 시작 시점의 재생 위치(startPosMs)에서 반주를 읽기 시작해 마이크와 함께 순차 진행한다.
 * ExoPlayer 의 디코딩 앞섬(버퍼)과 무관하게 정확히 정렬된다.
 *
 * 오디오 콜백(queueInput)에서는 모노 변환 + 녹음 레이트로 솎아내기만 한다(할당 없음).
 */
@UnstableApi
class MixRecorder(
    private val context: Context,
    private val settings: SettingsStore,
) {
    companion object {
        private const val MAX_SECONDS = 360
        private const val ACCOMP_ADVANCE_MS = 36 // 실측: 반주가 36ms 늦어 그만큼 당겨 보정

        // 반주·목소리 PCM 버퍼는 곡당 십수 MB 라, 곡마다 새로 잡으면 헤드유닛 힙이 매번 출렁이고
        // 그 순간 다른 화면이 열리면 프로세스가 회수될 수 있다. 한 벌만 만들어 곡 사이에 재사용하고
        // 재생 화면을 닫을 때 반납한다.
        private var pooledAccomp: ShortArray? = null
        private var pooledVoice: ShortArray? = null

        // 직전 녹음에서 잰 마이크 시간축 보정 배율. 다음 녹음의 첫 1.5초(아직 못 잰 구간)에 쓴다.
        @Volatile private var lastCorr = 1.0
        private const val CORR_MEASURE_AFTER_S = 0.4
        private const val CORR_MIN = 1.15   // 이보다 작으면 정상으로 보고 보정하지 않는다
        private const val CORR_MAX = 4.0

        private fun obtain(pooled: ShortArray?, n: Int): ShortArray =
            if (pooled != null && pooled.size == n) pooled
            else runCatching { ShortArray(n) }.getOrDefault(ShortArray(0))

        /** 재생 화면을 닫을 때 호출 — 큰 PCM 버퍼를 시스템에 돌려준다. */
        fun releaseBuffers() {
            pooledAccomp = null
            pooledVoice = null
        }
    }

    // 녹음·저장 레이트(설정). 낮을수록 용량↓·채점↑빠름. 반주 버퍼도 이 레이트로 담는다.
    private val rate = settings.recordRateHz

    @Volatile private var recording = false
    private var worker: Thread? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    var outputFile: File? = null
        private set
    val isRecording: Boolean get() = recording

    // 반주 PCM(모노, 녹음 rate 기준)을 곡 시간순으로 저장. 재생 시작(onConfigure) 때 리셋/할당.
    private var accompBuffer = ShortArray(0)
    private val accompWrite = AtomicInteger(0)
    // 다운샘플 상태(오디오 콜백 스레드 전용): 읽은 원본 프레임 수 / 다음에 담을 원본 위치.
    private var accompSrcPos = 0L
    private var accompNextSrc = 0.0
    private var accompStep = 1.0

    // 곡 중 위치 이동·일시정지·버퍼링을 녹음이 따라가기 위한 상태.
    @Volatile private var playing = false
    @Volatile private var heard = 0      // 녹음 중 지금까지 들린 반주 위치
    @Volatile private var flushes = 0
    // 씨라이언7 계열처럼 BYD 가 마이크를 쥔 기기인지 — start() 성공 뒤에 정해진다.
    var bydOwnsMic = false
        private set

    fun setPlaying(isPlaying: Boolean) { playing = isPlaying }

    /** 재생 장치가 비워질 때(재생 스레드) — 녹음 중이면 안 들린 반주를 버린다. */
    fun onSinkFlush() {
        if (!recording) return
        accompWrite.set(flushAccompWrite(accompWrite.get(), heard))
        flushes++
    }

    // 채점용 목소리(마이크 원음, rate 기준). 믹스가 아니라 목소리만 채점해 반주로 인한 고득점을 막는다.
    private var voiceBuffer = ShortArray(0)
    @Volatile private var voiceWrite = 0
    @Volatile private var accompRate = 44100
    @Volatile private var accompCh = 2
    @Volatile private var accompPcm16 = true
    // 진단: 마지막 조회 이후 디코딩된 반주 PCM 의 최대 진폭(0~32768). 0 이면 소스 자체가 무음, 크면 출력단 문제.
    @Volatile private var accompPeak = 0

    fun takeAccompPeak(): Int { val p = accompPeak; accompPeak = 0; return p }

    /** ExoPlayer 오디오 체인에 넣어 반주 PCM 을 재생 시작부터 담는다(패스스루). */
    val accompProcessor: AudioProcessor = object : BaseAudioProcessor() {
        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            accompRate = inputAudioFormat.sampleRate
            accompCh = if (inputAudioFormat.channelCount > 0) inputAudioFormat.channelCount else 2
            accompPcm16 = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT
            // 새 재생 시작 → 반주 버퍼 리셋(곡 0초부터 다시 담는다). 녹음 중 재구성이면 쌓은 반주를 지킨다.
            if (!recording) accompWrite.set(0)
            accompSrcPos = 0L
            accompNextSrc = 0.0
            accompStep = accompRate.toDouble() / rate
            val want = rate * MAX_SECONDS
            if (accompBuffer.size != want) {
                accompBuffer = obtain(pooledAccomp, want)
                pooledAccomp = accompBuffer.takeIf { it.isNotEmpty() }
            }
            return inputAudioFormat
        }

        override fun queueInput(inputBuffer: ByteBuffer) {
            val remaining = inputBuffer.remaining()
            if (remaining == 0) return
            if (accompBuffer.isNotEmpty()) appendAccomp(inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN))
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
        }
    }

    /**
     * 오디오 콜백: 모노 변환 + 녹음 레이트로 솎아내기(할당 없음). 16bit·float 모두 처리.
     * 48kHz 원본을 그대로 담으면 6분에 34MB 지만, 믹스도 채점도 녹음 레이트 이하만 쓰므로
     * 여기서 줄여 담는다(읽는 쪽이 하던 최근접 샘플링을 쓰는 쪽으로 옮긴 것이라 음질은 같다).
     */
    private fun appendAccomp(bb: ByteBuffer) {
        var w = accompWrite.get()
        val ch = accompCh
        val buf = accompBuffer
        val size = buf.size
        val step = accompStep
        var src = accompSrcPos
        var next = accompNextSrc
        var pk = accompPeak
        if (accompPcm16) {
            while (bb.remaining() >= 2 * ch && w < size) {
                var sum = 0
                for (c in 0 until ch) sum += bb.short.toInt()
                if (src >= next) {
                    val m = sum / ch
                    buf[w++] = m.toShort(); next += step
                    val a = if (m < 0) -m else m
                    if (a > pk) pk = a
                }
                src++
            }
        } else {
            while (bb.remaining() >= 4 * ch && w < size) {
                var sum = 0f
                for (c in 0 until ch) sum += bb.float
                if (src >= next) {
                    var v = (sum / ch * 32767f).toInt()
                    if (v > 32767) v = 32767 else if (v < -32768) v = -32768
                    buf[w++] = v.toShort()
                    next += step
                    val a = if (v < 0) -v else v
                    if (a > pk) pk = a
                }
                src++
            }
        }
        accompPeak = pk
        accompWrite.set(w)
        accompSrcPos = src
        accompNextSrc = next
    }

    /**
     * startPosMs = 녹음 시작 시점의 재생 위치(ms). 여기서부터 반주를 읽는다.
     * speed = 재생 속도(1.0 기본). 반주 버퍼는 Sonic 뒤에서 따오므로 '들린 시간' 기준이라,
     * 재생위치(곡 시간)를 속도로 나눠 버퍼 위치로 환산한다(속도 1.0 이면 기존과 동일).
     */
    @SuppressLint("MissingPermission")
    fun start(outFile: File, startPosMs: Long, speed: Float = 1f, onLevel: ((Float) -> Unit)? = null): String? {
        if (recording) return "이미 녹음 중"
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return "AudioRecord 버퍼 계산 실패($minBuf)"
        // USB 마이크 있으면 그걸, 없으면 차량 내장 통화 마이크로 폴백해서 연다. 사용자가 소스를 강제했으면 그걸 우선.
        // AUTO 기본은 MIC — 가장 호환성 좋은 소스라 유닛별 무음 문제(씨라 등 VOICE_RECOGNITION 무음)를 피한다.
        val opened = MicRouting.open(
            context, rate, minBuf * 2,
            settings.forcedMicSource(), android.media.MediaRecorder.AudioSource.MIC, settings.preferUsbMic
        ) ?: return "마이크를 열 수 없습니다(장치·권한 확인)"
        android.util.Log.d(
            "KaraokeMic",
            "model=${android.os.Build.MODEL} mfr=${android.os.Build.MANUFACTURER} " +
                "src=${settings.micSourceName} usb=${MicRouting.hasUsbMic(context)} builtin=${opened.builtin}",
        )
        val record = opened.record
        bydOwnsMic = opened.bydOwnsMic
        // 내장(통화) 마이크는 스피커 반주가 섞여 들어오므로 에코·잡음 제거를 켠다(믹스 이중 반주 방지).
        if (opened.builtin && !opened.bydOwnsMic) {   // 씨라이언7: HAL 효과가 BYD 마이크 경로를 건드릴 수 있어 끈다
            val sid = record.audioSessionId
            if (AcousticEchoCanceler.isAvailable())
                aec = runCatching { AcousticEchoCanceler.create(sid)?.apply { enabled = true } }.getOrNull()
            if (NoiseSuppressor.isAvailable())
                ns = runCatching { NoiseSuppressor.create(sid)?.apply { enabled = true } }.getOrNull()
        }

        // 채점용 목소리 버퍼 준비(rate 기준, 최대 MAX_SECONDS).
        val wantVoice = rate * MAX_SECONDS
        if (voiceBuffer.size != wantVoice) {
            voiceBuffer = obtain(pooledVoice, wantVoice)
            pooledVoice = voiceBuffer.takeIf { it.isNotEmpty() }
        }
        voiceWrite = 0

        // 저장 위치를 못 열면(외장 볼륨 빠짐 등 FileNotFoundException) 앱이 죽지 않게 — 이미 연 마이크·효과를 풀고 오류 문구로 돌려준다(FB#540).
        val writer = try {
            WavIo.Writer(outFile, rate)
        } catch (t: Throwable) {
            runCatching { record.release() }
            runCatching { aec?.release() }; aec = null
            runCatching { ns?.release() }; ns = null
            android.util.Log.w("KaraokeMic", "녹음 파일 열기 실패 path=${outFile.absolutePath}: $t")
            return "녹음 파일을 만들 수 없어요(저장 위치 확인): ${t.javaClass.simpleName}"
        }
        outputFile = outFile
        record.startRecording()
        val s0 = if (speed > 0.05f) speed.toDouble() else 1.0
        heard = (startPosMs / s0 * rate / 1000.0).toInt()
        flushes = 0
        recording = true

        worker = thread(name = "mix-recorder") {
            val buf = ShortArray(minBuf)
            val rs = ShortArray(minBuf * 4 + 8)    // 시간축 보정 후 목소리(최대 CORR_MAX 배)
            val out = ShortArray(minBuf * 4 + 8)
            // 녹음 시작 위치 + 실측 보정 + 사용자 싱크 보정(마이크/재생 시스템 지연은 기기마다 다름).
            // 반주 버퍼가 이미 녹음 레이트라 인덱스는 샘플 1:1 로 전진한다.
            val s = if (speed > 0.05f) speed.toDouble() else 1.0
            val reader = AccompReader(((startPosMs / s + ACCOMP_ADVANCE_MS + settings.syncOffsetMs) * rate / 1000.0).toInt())
            val offset = ((ACCOMP_ADVANCE_MS + settings.syncOffsetMs) * rate / 1000.0).toInt()
            // 목소리 처리: 명료도(고음 강조 pre-emphasis) + 에코(리버브)
            // 녹음 믹스 음량: 목소리(기본 1.0)와 반주(기본 0.6)를 설정으로 조절.
            val voiceGain = settings.voiceGainPct / 100.0
            val accompGain = settings.accompGainPct / 100.0
            val clarity = settings.voiceClarity / 100.0 * 0.9
            val echoDecay = settings.voiceEcho / 100.0 * 0.55
            val echoLen = (rate * 130 / 1000).coerceAtLeast(1)   // ~130ms 지연
            val echo = FloatArray(echoLen)
            var echoIdx = 0
            var prevX = 0.0
            var lastLevelNs = 0L
            var totalWritten = 0L
            var outWritten = 0L
            var corr = lastCorr
            var firstReadNs = 0L
            var firstN = 0
            var rsPos = 0.0
            var rsLast = 0
            val startNs = System.nanoTime()
            try {
                while (recording) {
                    val nIn = record.read(buf, 0, buf.size)
                    if (nIn > 0) {
                        val nowNs = System.nanoTime()
                        if (firstReadNs == 0L) { firstReadNs = nowNs; firstN = nIn }
                        totalWritten += nIn
                        // 일부 차량(씨라7 BUS 마이크)은 요청한 레이트의 절반만 샘플을 준다(FB4762).
                        // 파일 헤더는 요청 레이트라 목소리만 빨라지므로, 실시간 시계 기준으로 잰 유효 레이트로
                        // 목소리를 늘려 반주와 같은 시간축에 맞춘다. 정상(15% 이내)이면 그대로 통과.
                        // 첫 읽기 시점부터 재서 시작 지연이 섞이지 않게 한다.
                        val elapsedNow = (nowNs - firstReadNs) / 1_000_000_000.0
                        if (elapsedNow >= CORR_MEASURE_AFTER_S) {
                            val ratio = rate / ((totalWritten - firstN) / elapsedNow)
                            corr = if (ratio in CORR_MIN..CORR_MAX) ratio else 1.0
                            lastCorr = corr
                        }
                        val n: Int
                        if (corr > 1.0) {
                            val step = 1.0 / corr
                            var m = 0
                            while (rsPos < nIn - 1 && m < rs.size) {
                                val i = Math.floor(rsPos).toInt()
                                val a = if (i < 0) rsLast else buf[i].toInt()
                                val b = buf[i + 1].toInt()
                                rs[m++] = (a + (b - a) * (rsPos - i)).toInt().toShort()
                                rsPos += step
                            }
                            rsPos -= nIn
                            rsLast = buf[nIn - 1].toInt()
                            n = m
                        } else {
                            System.arraycopy(buf, 0, rs, 0, nIn)
                            rsPos = 0.0
                            rsLast = buf[nIn - 1].toInt()
                            n = nIn
                        }
                        val live = playing
                        // 채점용 목소리 원음 저장(반주 섞기 전). 반주와 같은 시각끼리 비교하므로 멈춘 동안은 담지 않는다.
                        if (live && voiceBuffer.isNotEmpty()) {
                            val room = voiceBuffer.size - voiceWrite
                            val cnt = if (n < room) n else room
                            if (cnt > 0) {
                                System.arraycopy(rs, 0, voiceBuffer, voiceWrite, cnt)
                                voiceWrite += cnt
                            }
                        }
                        val wlimit = accompWrite.get()
                        for (i in 0 until n) {
                            val x = rs[i].toDouble()
                            var v = x + clarity * (x - prevX)    // 명료: 고음 강조
                            prevX = x
                            if (echoDecay > 0.0) {               // 에코
                                v += echoDecay * echo[echoIdx]
                                echo[echoIdx] = v.toFloat()
                                echoIdx = (echoIdx + 1) % echoLen
                            }
                            val acc = reader.next(accompBuffer, wlimit, live)
                            var m = (v * voiceGain).toInt() + (acc * accompGain).toInt()
                            if (m > 32767) m = 32767 else if (m < -32768) m = -32768
                            out[i] = m.toShort()
                        }
                        heard = reader.pos - offset
                        writer.write(out, n)
                        outWritten += n
                        // 입력 레벨 표시는 사람이 읽는 숫자라 ~6Hz 면 충분하다. 버퍼마다 올리면
                        // 오디오 스레드가 float 배열을 새로 만들고 메인 스레드가 초당 수십 번 다시 그린다.
                        if (onLevel != null) {
                            if (nowNs - lastLevelNs >= 160_000_000L) {
                                lastLevelNs = nowNs
                                onLevel(rmsDbOf(buf, nIn))
                            }
                        }
                    } else if (nIn < 0) break
                }
            } catch (t: Throwable) {
                // 디스크 풀·SD 제거, 그리고 녹음 중 마이크가 시스템에 회수될 때의 AudioRecord 예외까지.
                // 워커 스레드의 uncaught 예외는 곧 앱 강제종료다 — 여기서 반드시 삼키고 정리만 한다.
                com.cseini.byd.karaoke.CrashLog.event(context, "mixrec 워커 중단 ${t::class.java.simpleName}: ${t.message}")
            } finally {
                recording = false
                // 진단(FB2407 씨라7 다시듣기 빨리감기): 마이크가 실제로 준 유효 레이트와 라우팅을 한 줄로.
                // record 해제 전에 실제 샘플레이트·경로를 읽는다. events.log → LogUploader/FeedbackSender 로 서버에 실린다.
                runCatching {
                    val elapsedS = (System.nanoTime() - startNs) / 1_000_000_000.0
                    val micRate = record.sampleRate
                    val routed = if (android.os.Build.VERSION.SDK_INT >= 24) record.routedDevice else null
                    val routedStr = if (routed != null) "type=${routed.type} name=${routed.productName}" else "none"
                    val effHz = if (elapsedS > 0.1) totalWritten / elapsedS else 0.0
                    com.cseini.byd.karaoke.CrashLog.event(
                        context,
                        "mixrec done elapsed=%.2fs written=%d effHz=%.0f corr=%.3f out=%d reqRate=%d micRate=%d accompRate=%d routed[%s] builtin=%b bydMic=%b accMiss=%.2fs held=%.2fs flush=%d"
                            .format(
                                elapsedS, totalWritten, effHz, corr, outWritten, rate, micRate, accompRate, routedStr, opened.builtin, opened.bydOwnsMic,
                                reader.missed.toDouble() / rate, reader.held.toDouble() / rate, flushes,
                            ),
                    )
                }
                runCatching { record.stop() }
                runCatching { record.release() }
                runCatching { aec?.release() }; aec = null
                runCatching { ns?.release() }; ns = null
                runCatching { writer.close() }
            }
        }
        return null
    }

    fun stop(): File? {
        if (!recording) return outputFile
        recording = false
        worker?.join(1500)
        worker = null
        return outputFile
    }

    /** 채점용 목소리(마이크 원음). 추출하면서 바로 ≤12kHz 로 다운샘플해 메모리를 아낀다. */
    fun voiceForScoring(): Pair<FloatArray, Int> {
        val nSamp = voiceWrite.coerceAtMost(voiceBuffer.size)
        return decimateToFloat(voiceBuffer, nSamp, rate)
    }

    /** 반주(모노) 를 곡 시작부터, ≤12kHz 다운샘플. 4초 미만이면 비트 추정 불가 → null. */
    fun accompForScoring(): Pair<FloatArray, Int>? {
        val n = accompWrite.get().coerceAtMost(accompBuffer.size)
        if (n < rate * 4) return null
        return decimateToFloat(accompBuffer, n, rate)
    }

    /** 입력 레벨(dBFS) — 표시용이라 float 사본 없이 PCM16 에서 바로 계산한다. */
    private fun rmsDbOf(buf: ShortArray, n: Int): Float {
        if (n <= 0) return -120f
        var sum = 0.0
        for (i in 0 until n) {
            val v = buf[i] / 32768.0
            sum += v * v
        }
        return (20.0 * Math.log10(Math.sqrt(sum / n) + 1e-9)).toFloat()
    }

    /** PCM16 → 평균 데시메이션 float. 전체 해상도 float 복사(수십 MB)를 만들지 않는다. */
    private fun decimateToFloat(src: ShortArray, n: Int, rate: Int): Pair<FloatArray, Int> {
        val factor = Math.ceil(rate / 12000.0).toInt().coerceAtLeast(1)
        val outN = n / factor
        val out = FloatArray(outN)
        var i = 0
        for (k in 0 until outN) {
            var acc = 0
            for (j in 0 until factor) acc += src[i++]
            out[k] = acc / (32768f * factor)
        }
        return out to rate / factor
    }

}
