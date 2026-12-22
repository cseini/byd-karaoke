// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.share

import android.content.Context
import com.cseini.byd.karaoke.CrashLog
import com.cseini.byd.karaoke.data.QueueItem
import com.cseini.byd.karaoke.data.QueueStore
import com.cseini.byd.karaoke.data.SettingsStore
import com.cseini.byd.karaoke.data.youtube.YouTubeRepository
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * 폰(리모컨)용 예약 서버. 승객 휴대폰이 같은 네트워크(핫스팟)에서 브라우저로 접속해
 * 노래를 검색하고 예약하면 차량 대기열(QueueStore)에 쌓인다. 앱이 켜져 있는 동안 상시 동작.
 */
object ReserveServer {

    /**
     * 폰/태블릿이 프록시를 쓰면 브라우저가 절대 URL("http://ip:port/search")로 요청 줄을 보낸다.
     * 그대로 두면 "/search" 매칭이 실패해 HTML 페이지가 반환되고, 폰에서 JSON 파싱 오류
     * (Unexpected token '<')가 난다. 경로만 남기도록 정규화한다.
     */
    internal fun normalizePath(uri: String): String {
        val u = uri.trim()
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) return u
        val afterScheme = u.indexOf("//").let { if (it >= 0) it + 2 else 0 }
        val slash = u.indexOf('/', afterScheme)
        return if (slash >= 0) u.substring(slash) else "/"
    }

    /** 뒷좌석 태블릿의 원격 명령(지금재생·일시정지·다음곡·정지·음소거·음성검색)을 헤드유닛에서 실행. */
    interface Host {
        fun runCommand(action: String, videoId: String, title: String)
    }

    private var server: Http? = null
    private var responder: NameResponder? = null
    private var host: Host? = null
    var url: String? = null
        private set

    /** 앱이 직접 응답하는 이름 주소(mDNS). IP 가 바뀌어도 같다. 응답기가 돌 때만 값이 있다. */
    const val NAME_HOST = "byd-karaoke.local"
    fun nameHost(): String? = if (responder != null) NAME_HOST else null

    // 접속 이벤트 콜백(헤드유닛 UI가 등록) — 폰/태블릿이 각자의 "연결하기" 게이트 버튼을 누르면
    // 즉시 불려서 QR 다이얼로그를 자동으로 닫고 토스트를 띄운다. NanoHTTPD 콜백은 백그라운드
    // 스레드에서 오므로 메인스레드로 넘겨(notifyConnected) 호출한다.
    var onReserveConnected: (() -> Unit)? = null
    var onScreenConnected: (() -> Unit)? = null

    // 마지막 폴링 요청 시각(연결 "유지" 여부 판단용) — 새 하트비트를 만들지 않고, 이미 도는
    // 폴링(예약페이지 /queue 3초 간격, 세컨드스크린 /now 재생 중 계속)의 트래픽을 그대로 재사용한다.
    @Volatile var lastReserveAt: Long = 0
        private set
    @Volatile var lastScreenAt: Long = 0
        private set

    private fun notifyConnected(cb: (() -> Unit)?) {
        if (cb == null) return
        android.os.Handler(android.os.Looper.getMainLooper()).post { cb() }
    }

    /** 서버 시작(idempotent) — 앱이 떠 있는 동안 상시 가동. 성공하면 접속 URL(끝에 `/`), 네트워크가 없으면 null.
     *  host 는 원격 명령 라우팅용. */
    fun start(context: Context, host: Host? = null): String? {
        if (host != null) this.host = host
        if (server != null) return url
        val ip = localIpAddress(context) ?: return null
        val app = context.applicationContext
        // 8080/8090 은 다른 플레이어·프록시가 자주 선점해 경합(무한로딩) 원인 → 거의 안 쓰는 8770대 사용.
        for (port in intArrayOf(8770, 8771, 8772)) {
            val s = Http(app, port) { this.host }
            // 검색은 차가 대신 수행하므로 기본 5초(SOCKET_READ_TIMEOUT)로는 부족하다.
            // 차 네트워크가 느리면 연결이 끊겨 폰에 "검색 실패"만 뜨므로 넉넉히 잡는다.
            if (runCatching { s.start(60_000, false) }.isSuccess) {
                server = s
                url = "http://${hostForUrl(ip)}:$port/"
                responder = NameResponder(app, NAME_HOST,
                    { localIpCandidates(app).map { it.ip }.filter { ':' !in it } },
                    { CrashLog.event(app, it) }).also { it.start() }
                GoLink.start(app, port)
                return url
            }
        }
        return null
    }

    /** 세컨드스크린 기능 켜기. 서버 자체는 이미 상시 가동 중이라 상태 플래그만 세우고 start() 는 보험. */
    fun enableScreen(context: Context, host: Host): String? {
        SecondScreenState.enabled = true
        return start(context, host)
    }

    /** 세컨드스크린 기능 끄기 — 서버(예약 서버도 같은 HTTP 데몬)는 내리지 않고, 세컨드스크린만 비활성 표시. */
    fun disableScreen() {
        SecondScreenState.enabled = false
    }

    /** 세컨드스크린 접속용 태블릿 화면 URL(…/screen). 서버가 안 떠 있으면 null. */
    fun screenUrl(): String? = url?.let { it.trimEnd('/') + "/screen" }

    private class Http(
        private val ctx: Context,
        port: Int,
        private val hostSupplier: () -> Host?,
    ) : NanoHTTPD(port) {
        private val queue = QueueStore(ctx)
        private val repo = YouTubeRepository()
        private val settings = SettingsStore(ctx)

        override fun serve(session: IHTTPSession): Response {
            val uri = normalizePath(session.uri)
            val p = session.parameters
            fun q(k: String): String = p[k]?.firstOrNull()?.trim().orEmpty()
            return when {
                // 게이트 화면의 "연결하기" 버튼이 보내는 명시적 접속 이벤트 — /reserve, /screen 보다
                // 먼저 매칭돼야 한다(그것들이 접두 매칭이라 순서가 중요).
                uri.startsWith("/manifest.webmanifest") -> {
                    val screen = q("p") == "screen"
                    json(Response.Status.OK, "application/manifest+json; charset=utf-8",
                        if (screen) WebApp.manifestJson("링크 노래방 뒷좌석 화면", "노래방 화면", "/screen")
                        else WebApp.manifestJson("링크 노래방 예약", "노래방 예약", "/"))
                }
                uri.startsWith("/appicon.png") -> WebApp.iconPng(ctx)?.let {
                    newFixedLengthResponse(Response.Status.OK, "image/png", java.io.ByteArrayInputStream(it), it.size.toLong())
                        .apply { addHeader("Cache-Control", "public, max-age=86400") }
                } ?: json(Response.Status.NOT_FOUND, "text/plain", "no icon")
                uri.startsWith("/reserve-connected") -> handleReserveConnected()
                uri.startsWith("/screen-connected") -> handleScreenConnected()
                uri.startsWith("/search") -> handleSearch(q("q"))
                uri.startsWith("/reserve") -> handleReserve(q("videoId"), q("title"), q("channel"))
                uri.startsWith("/cancel") -> handleCancel(q("videoId"))
                uri.startsWith("/queue") -> { lastReserveAt = System.currentTimeMillis(); handleQueue() }
                uri.startsWith("/recent") -> handleRecent()
                uri.startsWith("/ranking") -> handleRanking()
                uri.startsWith("/now") -> { lastScreenAt = System.currentTimeMillis(); handleNow() }
                uri.startsWith("/vid") -> handleVid(session, q("v"))
                uri.startsWith("/cmd") -> handleCmd(q("action"), q("videoId"), q("title"))
                uri.startsWith("/screen") -> json(Response.Status.OK, "text/html; charset=utf-8", SecondScreenPage.HTML)
                    .apply { addHeader("Cache-Control", "no-store, must-revalidate") }   // 태블릿이 항상 최신 페이지를 받게(캐시 잔상 방지)
                else -> json(Response.Status.OK, "text/html; charset=utf-8", PAGE)
            }
        }

        /** 예약페이지 게이트("연결하기 ▶")가 보내는 명시적 접속 이벤트. */
        private fun handleReserveConnected(): Response {
            lastReserveAt = System.currentTimeMillis()
            notifyConnected(onReserveConnected)
            return jsonBody("{\"ok\":true}")
        }

        /** 세컨드스크린 게이트("화면 켜기 ▶")가 보내는 명시적 접속 이벤트. */
        private fun handleScreenConnected(): Response {
            lastScreenAt = System.currentTimeMillis()
            notifyConnected(onScreenConnected)
            return jsonBody("{\"ok\":true}")
        }

        /** 뒷좌석 태블릿 싱크용 현재 상태. 라이브 위치는 서버-상대 시간으로 보간해 내려준다. */
        private fun handleNow(): Response {
            val s = SecondScreenState.play
            val live = SecondScreenState.livePositionMs(s, System.nanoTime())
            val o = JSONObject()
                .put("videoId", s.videoId)
                .put("title", s.title)
                .put("streamUrl", s.streamUrl ?: JSONObject.NULL)
                .put("enabled", SecondScreenState.enabled)
                .put("live", live)
                .put("duration", s.durationMs)
                .put("playing", s.isPlaying)
                .put("speed", s.speed.toDouble())
                .put("phase", s.phase)
                .put("score", s.score)
                .put("breakdown", s.breakdown)
                .put("countdown", s.countdown)
                .put("voice", SecondScreenState.voice)
                .put("hasIntroJump", s.hasIntroJump)
            return jsonBody(o.toString())
        }

        // 스트림 프록시용 — 태블릿이 차 핫스팟(인터넷 없음)에 붙어도 영상이 나오게, 헤드유닛이 중계한다.
        private val proxyClient by lazy {
            okhttp3.OkHttpClient.Builder()
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        }

        /**
         * 현재 재생 영상 스트림을 헤드유닛이 유튜브에서 받아 태블릿에 그대로 중계(Range 지원).
         * 태블릿은 인터넷 없이 로컬(/vid)로 영상을 받는다. 추출과 같은 egress 라 403 도 회피.
         */
        private fun handleVid(session: IHTTPSession, videoId: String): Response {
            val snap = SecondScreenState.play
            // 프록시 중계는 저화질 URL 우선(헤드유닛 LTE 로 자기 재생분과 동시에 나가 대역폭이 2배라 끊김 방지).
            val url = snap.streamUrlLow ?: snap.streamUrl
            if (url.isNullOrBlank() || (videoId.isNotBlank() && snap.videoId != videoId)) {
                return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "no stream")
            }
            val range = session.headers["range"]
            val rb = okhttp3.Request.Builder().url(url)
                .header("User-Agent", com.cseini.byd.karaoke.player.YouTubeDownloader.USER_AGENT)
            if (!range.isNullOrBlank()) rb.header("Range", range)
            val up = runCatching { proxyClient.newCall(rb.build()).execute() }.getOrElse {
                CrashLog.event(ctx, "vid proxy 실패: ${it.message}")
                return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "upstream fail")
            }
            val body = up.body
            if (!up.isSuccessful || body == null) {
                val code = up.code; up.close()
                return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "upstream $code")
            }
            val mime = body.contentType()?.toString() ?: "video/mp4"
            val len = body.contentLength()
            val status = if (up.code == 206) Response.Status.PARTIAL_CONTENT else Response.Status.OK
            val resp = if (len >= 0) newFixedLengthResponse(status, mime, body.byteStream(), len)
            else newChunkedResponse(status, mime, body.byteStream())
            up.header("Content-Range")?.let { resp.addHeader("Content-Range", it) }
            resp.addHeader("Accept-Ranges", "bytes")
            return resp
        }

        /** 태블릿 리모컨 명령 → 헤드유닛에서 실행(호스트가 메인스레드로 넘김). */
        private fun handleCmd(action: String, videoId: String, title: String): Response {
            if (action.isNotBlank()) runCatching { hostSupplier()?.runCommand(action, videoId, title) }
            return jsonBody("{\"ok\":true}")
        }

        private fun handleSearch(query: String): Response {
            if (query.isBlank()) return jsonBody("{\"items\":[]}")
            // 실패해도 반드시 JSON 으로 이유를 돌려준다(폰에 "검색 실패"만 뜨지 않도록).
            val result = runCatching {
                runBlocking {
                    repo.search(query, settings.youtubeApiKey, System.currentTimeMillis(), settings.keylessSearch, settings.generalYoutube)
                }
            }.getOrElse { e ->
                // 원본 exception은 서버 로그에만, 폰에는 일반 메시지만 반환
                CrashLog.event(ctx, "Search failed: ${e.message ?: e::class.java.simpleName}")
                return jsonBody(
                    JSONObject().put("items", JSONArray())
                        .put("error", "차에서 검색 실패: 네트워크를 확인하세요").toString()
                )
            }
            val arr = JSONArray()
            val obj = JSONObject()
            when (result) {
                is YouTubeRepository.Result.Ok -> result.items.take(20).forEach {
                    arr.put(JSONObject().put("videoId", it.videoId).put("title", it.title).put("channel", it.channel))
                }
                is YouTubeRepository.Result.Error -> obj.put("error", "차에서 검색 실패: ${result.message}")
            }
            return jsonBody(obj.put("items", arr).toString())
        }

        private fun handleReserve(videoId: String, title: String, channel: String): Response {
            if (videoId.isBlank()) return jsonBody("{\"ok\":false}")
            queue.add(QueueItem(videoId, title.ifBlank { "예약곡" }, channel))
            return jsonBody("{\"ok\":true}")
        }

        private fun handleCancel(videoId: String): Response {
            if (videoId.isNotBlank()) queue.removeByVideoId(videoId)
            return jsonBody("{\"ok\":true}")
        }

        private fun handleQueue(): Response {
            queue.reload()
            val arr = JSONArray()
            queue.all().forEach { arr.put(JSONObject().put("videoId", it.videoId).put("title", it.title)) }
            return jsonBody(JSONObject().put("items", arr).toString())
        }

        /** 최근 부른 노래(재생 이력, 중복 곡은 최신 1개). 태블릿 검색화면 표시용. */
        private fun handleRecent(): Response {
            val ph = com.cseini.byd.karaoke.data.PlayHistoryStore(ctx).also { it.reload() }
            val arr = JSONArray()
            ph.all().filter { it.general == settings.generalYoutube }
                .sortedByDescending { it.at }.distinctBy { it.videoId }.take(30).forEach {
                arr.put(JSONObject().put("videoId", it.videoId).put("title", it.title).put("score", it.score))
            }
            return jsonBody(JSONObject().put("items", arr).toString())
        }

        /** 랭킹(채점된 녹음, 점수 내림차순, 곡별 최고점 1개). */
        private fun handleRanking(): Response {
            val rs = com.cseini.byd.karaoke.data.RecordingStore(ctx)
            val arr = JSONArray()
            rs.all().filter { it.score >= 0 }.sortedByDescending { it.score }.distinctBy { it.videoId }.take(30).forEach {
                arr.put(JSONObject().put("videoId", it.videoId).put("title", it.title).put("score", it.score))
            }
            return jsonBody(JSONObject().put("items", arr).toString())
        }

        private fun jsonBody(s: String) = json(Response.Status.OK, "application/json; charset=utf-8", s)
        private fun json(status: Response.Status, mime: String, body: String): Response =
            newFixedLengthResponse(status, mime, body)
    }

    // 폰 브라우저용 예약 페이지 (자체 완결 HTML/CSS/JS)
    private val PAGE = """
<!doctype html><html lang="ko"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>링크 노래방 예약</title>
<meta name="mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-title" content="노래방 예약">
<meta name="theme-color" content="#7c3aed">
<link rel="manifest" href="/manifest.webmanifest">
<link rel="apple-touch-icon" href="/appicon.png">
<style>
 body{font-family:-apple-system,sans-serif;margin:0;background:#0b0b16;color:#eee}
 header{padding:16px;background:#12122a;font-size:20px;font-weight:bold;color:#41e0ff;position:sticky;top:0}
 .wrap{padding:14px}
 .row{display:flex;gap:8px;margin-bottom:12px}
 input{flex:1;padding:14px;border-radius:10px;border:none;font-size:16px}
 button{padding:14px 16px;border:none;border-radius:10px;font-size:16px;font-weight:bold;background:#2b6cff;color:#fff}
 .item{background:#1a1a2e;border-radius:10px;padding:12px;margin-bottom:8px;display:flex;align-items:center;gap:10px}
 .item .t{flex:1;font-size:15px;line-height:1.3}
 .item .c{font-size:12px;color:#8ab}
 .res{background:#ff3b8b}
 h3{color:#ffcf3f;margin:18px 0 8px}
 .q{background:#141428;border-left:4px solid #41e0ff;border-radius:8px;padding:8px 12px;margin-bottom:6px;font-size:15px;display:flex;align-items:center;gap:8px}
 .q .qt{flex:1}
 .cx{background:#33334a;color:#ffb3b3;padding:8px 12px;font-size:13px}
 .empty{color:#889;font-size:14px;padding:8px 0}
 .num{display:inline-block;min-width:22px;color:#41e0ff;font-weight:bold}
 #gate{position:fixed;inset:0;z-index:20;background:#0b0b16;display:flex;flex-direction:column;justify-content:center;align-items:center;text-align:center;padding:24px}
 #gate h1{color:#41e0ff;font-size:26px;margin:0 0 10px}
 #gate p{color:#9ab;font-size:16px;line-height:1.5;max-width:440px}
 #gate button{margin-top:24px;border:none;border-radius:14px;background:#2b6cff;color:#fff;font-size:19px;font-weight:800;padding:16px 34px}
</style></head><body>

<div id="gate">
  <h1>🎤 예약 리모컨 연결</h1>
  <p>여기서 노래를 검색하고 예약하면 차량 화면에 바로 반영됩니다.</p>
  <button onclick="startGate()">연결하기 ▶</button>
</div>

<div id="app" style="display:none">
<header>🎤 노래 예약</header>
<div class="wrap">
 <div class="row">
   <input id="q" placeholder="노래 제목·가수 검색" enterkeyhint="search">
   <button onclick="doSearch()">검색</button>
 </div>
 <div id="results"></div>
 <h3>🎫 예약된 곡</h3>
 <div id="queue"><div class="empty">아직 예약된 곡이 없어요.</div></div>
</div>
</div>
<script>
 function esc(s){return (s||'').replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;')}
 async function doSearch(){
   var q=document.getElementById('q').value.trim(); if(!q)return;
   var r=document.getElementById('results'); r.innerHTML='<div class="empty">검색 중…</div>';
   try{
     var res=await fetch('/search?q='+encodeURIComponent(q));
     if(!res.ok){r.innerHTML='<div class="empty">차와 통신 실패 (HTTP '+res.status+')</div>';return}
     var d=await res.json();
     if(d.error){r.innerHTML='<div class="empty">'+esc(d.error)+'<br><small>차의 인터넷 연결을 확인하세요.</small></div>';return}
     if(!d.items.length){r.innerHTML='<div class="empty">결과가 없어요.</div>';return}
     r.innerHTML=d.items.map(function(it){
       return '<div class="item"><div class="t">'+esc(it.title)+'<div class="c">'+esc(it.channel)+'</div></div>'+
         '<button class="res" onclick="reserve(this,\''+it.videoId+'\',\''+esc(it.title).replace(/\'/g,"&#39;")+'\')">예약</button></div>';
     }).join('');
   }catch(e){r.innerHTML='<div class="empty">차에 연결하지 못했습니다 ('+e+')<br><small>차 화면에서 예약 서버가 켜져 있는지, 같은 WiFi인지 확인하세요.</small></div>'}
 }
 async function reserve(btn,vid,title){
   btn.disabled=true; btn.textContent='예약됨';
   try{ await fetch('/reserve?videoId='+encodeURIComponent(vid)+'&title='+encodeURIComponent(title)); loadQueue(); }
   catch(e){ btn.disabled=false; btn.textContent='예약'; }
 }
 async function loadQueue(){
   try{
     var res=await fetch('/queue'); var d=await res.json();
     var q=document.getElementById('queue');
     if(!d.items.length){q.innerHTML='<div class="empty">아직 예약된 곡이 없어요.</div>';return}
     q.innerHTML=d.items.map(function(it,i){return '<div class="q"><span class="num">'+(i+1)+'</span><span class="qt">'+esc(it.title)+'</span><button class="cx" onclick="cancelRes(\''+it.videoId+'\')">취소</button></div>'}).join('');
   }catch(e){}
 }
 async function cancelRes(vid){
   try{ await fetch('/cancel?videoId='+encodeURIComponent(vid)); loadQueue(); }catch(e){}
 }
 document.getElementById('q').addEventListener('keydown',function(e){if(e.key==='Enter')doSearch()});
 function startGate(){
   document.getElementById('gate').style.display='none';
   document.getElementById('app').style.display='';
   fetch('/reserve-connected').catch(function(){});
   loadQueue(); setInterval(loadQueue,3000);
 }
</script></body></html>
""".trimIndent()
}
