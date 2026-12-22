// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.share

/**
 * 뒷좌석 태블릿용 세컨드스크린 페이지(자체완결 HTML/CSS/JS). ReserveServer 의 /screen 에서 서빙.
 * 헤드유닛이 지금 트는 영상을 무음으로 동기화 재생(소리는 차량 스피커)하고, 점수·음성검색 상태 표시,
 * 검색·예약·재생·일시정지·다음곡·음성검색을 원격 조작한다.
 *
 * 주의: Kotlin 삼중따옴표는 `$` 를 문자열 템플릿으로 해석하므로 JS 는 백틱 템플릿 없이 문자열 결합으로 쓰고
 * `$` 문자를 쓰지 않는다.
 */
object SecondScreenPage {
    val HTML = """
<!doctype html><html lang="ko"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>링크 노래방 뒷좌석 화면</title>
<meta name="mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-status-bar-style" content="black-translucent">
<meta name="apple-mobile-web-app-title" content="노래방 화면">
<meta name="theme-color" content="#000000">
<link rel="manifest" href="/manifest.webmanifest?p=screen">
<link rel="apple-touch-icon" href="/appicon.png">
<style>
 *{box-sizing:border-box}
 html,body{margin:0;height:100%;background:#000;color:#eee;font-family:-apple-system,'Noto Sans KR',sans-serif;overflow:hidden}
 #v{position:fixed;inset:0;width:100%;height:100%;object-fit:contain;background:#000}
 .toast{position:fixed;left:50%;transform:translateX(-50%);background:rgba(0,0,0,.72);padding:10px 18px;border-radius:22px;font-size:18px;font-weight:700;z-index:5;white-space:nowrap}
 #title{top:14px;color:#41e0ff;max-width:80%;overflow:hidden;text-overflow:ellipsis}
 #voice{top:64px;color:#ffd23f;display:none}
 /* 하단 리모컨 바 */
 #bar{position:fixed;left:0;right:0;bottom:0;display:flex;gap:10px;justify-content:center;align-items:center;padding:12px;z-index:6;
      background:linear-gradient(to top,rgba(0,0,0,.6),rgba(0,0,0,0));opacity:.15;transition:opacity .25s}
 #bar.show{opacity:1}
 .btn{border:none;border-radius:14px;background:#1d2740;color:#fff;font-size:26px;min-width:64px;height:60px;font-weight:700}
 .btn:active{background:#2b6cff}
 .btn.wide{font-size:18px;padding:0 16px}
 /* 우상단 설정(오프셋) */
 #gear{position:fixed;top:12px;right:12px;z-index:6;background:rgba(0,0,0,.5);border:none;color:#fff;font-size:24px;width:52px;height:52px;border-radius:12px;opacity:.4}
 #offbox{position:fixed;top:70px;right:12px;z-index:7;background:#12162a;border:1px solid #2a3350;border-radius:14px;padding:14px 16px;width:280px;display:none}
 #offbox h4{margin:0 0 6px;color:#41e0ff;font-size:15px}
 #offbox .hint{font-size:12px;color:#8ab;line-height:1.4;margin-bottom:8px}
 #off{width:100%}
 #offval{color:#ffd23f;font-weight:700}
 /* 검색·예약 패널 */
 /* 대기모드 검색화면 = 풀스크린. 재생 중 검색은 .slide(영상 옆 오른쪽 패널). */
 #panel{position:fixed;inset:0;background:#0b0f1d;z-index:8;display:none;flex-direction:column}
 #panel.show{display:flex}
 #panel.slide{left:auto;width:min(480px,88%);box-shadow:-8px 0 30px rgba(0,0,0,.55)}
 #panel header{padding:16px 20px;background:#12162a;font-size:20px;font-weight:800;color:#41e0ff;display:flex;align-items:center;gap:10px}
 #panel header .x{margin-left:auto;background:#33334a;border:none;color:#fff;border-radius:10px;height:48px;padding:0 16px;font-size:18px;white-space:nowrap;line-height:48px}
 .pwrap{padding:16px 20px;overflow-y:auto;flex:1}
 .srow{display:flex;gap:10px;margin-bottom:14px;position:sticky;top:0;background:#0b0f1d;padding-bottom:4px;z-index:2}
 .srow input{flex:1;padding:16px;border:none;border-radius:12px;font-size:18px}
 .srow button{border:none;border-radius:12px;background:#2b6cff;color:#fff;font-size:18px;font-weight:700;padding:0 24px}
 .lists{display:grid;grid-template-columns:repeat(auto-fit,minmax(280px,1fr));gap:18px;align-items:start}
 .lists section{background:#0d1120;border-radius:14px;padding:12px}
 .item{background:#161c30;border-radius:12px;padding:12px;margin-bottom:8px}
 .item .t{font-size:15px;line-height:1.35;margin-bottom:8px}
 .item .c{font-size:12px;color:#8ab}
 .item .row{display:flex;gap:8px}
 .item .row button{flex:1;border:none;border-radius:10px;padding:12px;font-size:15px;font-weight:700}
 .play{background:#00b368;color:#fff}
 .res{background:#ff3b8b;color:#fff}
 .badge{display:inline-block;background:#2a3350;color:#ffd23f;border-radius:8px;padding:2px 8px;font-size:12px;font-weight:800;margin-left:6px}
 h3{color:#ffcf3f;margin:4px 0 10px;font-size:17px}
 .empty{color:#889;font-size:14px;padding:8px 0}
 .num{display:inline-block;min-width:22px;color:#41e0ff;font-weight:800}
 /* 점수 오버레이 */
 #score{position:fixed;inset:0;z-index:9;background:rgba(6,8,18,.92);display:none;flex-direction:column;justify-content:center;align-items:center;text-align:center;padding:24px}
 #score .n{font-size:120px;font-weight:900;color:#ffd23f;line-height:1}
 #score .g{font-size:30px;font-weight:800;margin:8px 0 14px}
 #score .d{font-size:17px;color:#cdd;white-space:pre-line;line-height:1.6}
 /* 음성검색 화면(헤드유닛 미러) */
 @keyframes vpulse{0%,100%{transform:scale(1);opacity:1}50%{transform:scale(1.15);opacity:.7}}
 #voicescreen{position:fixed;inset:0;z-index:15;background:rgba(6,8,18,.93);display:none;flex-direction:column;justify-content:center;align-items:center;text-align:center;padding:24px}
 #voicescreen .vi{font-size:110px;line-height:1;animation:vpulse 1.1s ease-in-out infinite}
 #voicescreen .vt{font-size:36px;font-weight:900;color:#ffd23f;margin:16px 0 8px}
 #voicescreen .vs{font-size:19px;color:#9ab}
 /* 자동재생 카운트다운(헤드유닛 미러) */
 #countdown{position:fixed;left:50%;bottom:96px;transform:translateX(-50%);background:rgba(0,0,0,.78);color:#41e0ff;padding:12px 26px;border-radius:26px;font-size:22px;font-weight:800;z-index:10;display:none;white-space:nowrap}
 /* '지금 재생' 후 헤드유닛이 영상 준비할 때까지 로딩 화면 */
 #loading{position:fixed;inset:0;z-index:12;background:#000;display:none;flex-direction:column;justify-content:center;align-items:center;color:#9ab}
 #loading .li{font-size:66px;animation:vpulse 1.1s ease-in-out infinite}
 #loading .lt{font-size:26px;font-weight:800;color:#41e0ff;margin-top:16px}
 /* 헤드유닛에서 세컨드스크린이 꺼져 있을 때 안내 */
 #disabled{position:fixed;inset:0;z-index:15;background:#06080f;display:none;flex-direction:column;justify-content:center;align-items:center;text-align:center;padding:24px;color:#9ab}
 #disabled .di{font-size:66px}
 #disabled .dt{font-size:28px;font-weight:900;color:#ffd23f;margin:14px 0 10px}
 #disabled .ds{font-size:18px;line-height:1.6;max-width:560px}
 /* 시작 게이트 */
 #gate{position:fixed;inset:0;z-index:20;background:#06080f;display:flex;flex-direction:column;justify-content:center;align-items:center;text-align:center;padding:24px}
 #gate h1{color:#41e0ff;font-size:34px;margin:0 0 10px}
 #gate p{color:#9ab;font-size:17px;line-height:1.5;max-width:520px}
 #gate button{margin-top:26px;border:none;border-radius:16px;background:#2b6cff;color:#fff;font-size:22px;font-weight:800;padding:18px 40px}
</style></head><body>
<video id="v" muted playsinline webkit-playsinline></video>
<div id="title" class="toast">연결 중…</div>
<div id="voice" class="toast"></div>

<button id="gear">⚙</button>
<div id="offbox">
  <h4>영상 ↔ 소리 맞추기</h4>
  <div class="hint">세컨드스크린은 헤드유닛보다 <b>항상 조금 느려요.</b><br>영상이 소리보다 <b>더 늦으면 숫자를 더 내리세요(−쪽 = 영상 앞당김).</b></div>
  <input id="off" type="range" min="-400" max="0" step="10">
  <div style="text-align:center;margin-top:6px">보정 <span id="offval">0</span> ms</div>
</div>

<div id="bar">
  <button class="btn" onclick="cmd('pause')" title="재생/일시정지">⏯</button>
  <button class="btn" onclick="stopToSearch()" title="정지·검색으로">⏹</button>
  <button class="btn" onclick="cmd('mute')" title="반주 음소거">🔇</button>
  <button class="btn wide" id="btnIntroJump" style="display:none;position:relative" onclick="introJumpClick()">간주점프<span id="introJumpBadge" style="position:absolute;top:-6px;right:-6px;background:#d9645a;color:#fff;font-size:10px;font-weight:800;padding:1px 5px;border-radius:8px">NEW</span></button>
  <button class="btn" onclick="cmd('voice')" title="음성검색">🎤</button>
  <button class="btn wide" onclick="togglePanel()">🔎 검색·예약</button>
</div>

<div id="panel">
  <header>🎤 노래 검색<button class="x" onclick="hidePanel()">✕ 닫기</button></header>
  <div class="pwrap">
    <div class="srow">
      <input id="q" placeholder="노래 제목·가수 검색" enterkeyhint="search">
      <button onclick="cmd('voice')" title="음성검색">🎤</button>
      <button onclick="doSearch()">검색</button>
    </div>
    <div id="results"></div>
    <div class="lists">
      <section><h3>🎫 예약된 곡</h3><div id="queue"><div class="empty">아직 예약된 곡이 없어요.</div></div></section>
      <section><h3>🕘 최근 부른 노래</h3><div id="recent"><div class="empty">아직 없어요.</div></div></section>
      <section><h3>🏆 랭킹</h3><div id="ranking"><div class="empty">아직 없어요.</div></div></section>
    </div>
  </div>
</div>

<div id="score"><div class="n" id="sn">0</div><div class="g" id="sg"></div><div class="d" id="sd"></div></div>

<div id="voicescreen"><div class="vi" id="vi">🎙</div><div class="vt" id="vt"></div><div class="vs" id="vs"></div></div>
<div id="countdown"></div>
<div id="loading"><div class="li">⏳</div><div class="lt">로딩 중…</div></div>
<div id="disabled"><div class="di">📴</div><div class="dt">헤드유닛에서 뒷좌석 화면이 꺼져 있어요</div><div class="ds">헤드유닛 노래방 앱에서 <b>연결 → 🖥 세컨드스크린</b>을 누른 뒤, 이 화면은 <b>자동으로 다시 연결</b>됩니다.</div></div>

<div id="gate">
  <h1>🎤 뒷좌석 링크 노래방 화면</h1>
  <p>화면을 누르면 헤드유닛이 지금 트는 영상이 여기서 재생됩니다.<br>소리는 차량 스피커로 나오고, 영상만 여기에 맞춰 보여줘요.</p>
  <button onclick="startGate()">화면 켜기 ▶</button>
</div>

<script>
 var video=document.getElementById('v');
 var elTitle=document.getElementById('title'), elVoice=document.getElementById('voice');
 var elScore=document.getElementById('score'), elSN=document.getElementById('sn'), elSG=document.getElementById('sg'), elSD=document.getElementById('sd');
 var offInput=document.getElementById('off'), offVal=document.getElementById('offval');
 var panel=document.getElementById('panel'), manualHide=false, scoreDismissed=false, loadingPlay=false, loadingAt=0;
 function showLoading(){ document.getElementById('loading').style.display='flex'; }
 function hideLoading(){ document.getElementById('loading').style.display='none'; }
 var curVid='', started=false, rtt=[], barTimer=null, lastTarget=0, videoProxyTried=false, videoLoadTimer=null;
 // 곡이 바뀌어 새 스트림을 load() 한 직후엔 메타데이터가 없어 seek 이 버려진다 → 준비되면 마지막 target 으로 한 번 더.
 video.addEventListener('loadedmetadata',function(){ try{ video.currentTime=lastTarget/1000; }catch(e){} });
 // 직접 재생이 실패하거나(에러) 몇 초 안에 시작 못하면(에러 없이 멈춤 — 차 핫스팟이라 태블릿 인터넷 없음) 헤드유닛 중계(프록시)로 자동 폴백.
 function toProxy(){
   if(videoProxyTried || !curVid) return;
   videoProxyTried=true; if(videoLoadTimer){clearTimeout(videoLoadTimer);videoLoadTimer=null;}
   video.src='/vid?v='+encodeURIComponent(curVid); video.muted=true; video.load(); if(started) video.play().catch(function(){});
 }
 video.addEventListener('error',toProxy);
 // 직접재생이 데이터 로드에 성공하면 타임아웃 폴백 취소(인터넷 있는 환경).
 video.addEventListener('loadeddata',function(){ if(videoLoadTimer){clearTimeout(videoLoadTimer);videoLoadTimer=null;} });

 // 보정값(로컬 저장). 세컨드는 항상 헤드유닛보다 느리므로 음수만 쓴다(더 낮출수록 영상을 앞당겨 따라잡음).
 var userOffset=parseInt(localStorage.getItem('ss_offset')||'-200',10);
 userOffset=Math.max(-400,Math.min(0,userOffset));   // 이전에 저장된 양수/범위밖 값 보정
 offInput.value=userOffset; offVal.textContent=userOffset;
 offInput.addEventListener('input',function(){ userOffset=parseInt(offInput.value,10); offVal.textContent=userOffset; localStorage.setItem('ss_offset',String(userOffset)); });
 document.getElementById('gear').onclick=function(){ var b=document.getElementById('offbox'); b.style.display=b.style.display==='block'?'none':'block'; };

 function startGate(){
   started=true;
   document.getElementById('gate').style.display='none';
   fetch('/screen-connected').catch(function(){});
   video.play().catch(function(){});
   var r=document.documentElement; if(r.requestFullscreen) r.requestFullscreen().catch(function(){});
   showPanel(false);   // 실행 시 검색화면을 메인으로(재생 중이면 다음 tick 이 닫고 영상으로 전환)
 }
 // 화면 아무 곳이나 탭하면 하단 리모컨 바를 잠깐 보여준다.
 document.addEventListener('click',function(){ var bar=document.getElementById('bar'); bar.classList.add('show'); if(barTimer)clearTimeout(barTimer); barTimer=setTimeout(function(){bar.classList.remove('show')},3500); });

 function esc(s){return (s||'').replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;')}
 function cmd(a,vid,title){ var u='/cmd?action='+encodeURIComponent(a); if(vid)u+='&videoId='+encodeURIComponent(vid); if(title)u+='&title='+encodeURIComponent(title); fetch(u).catch(function(){}); }
 function introJumpUsed(){ try{ return localStorage.getItem('ss_intro_jump_used')==='1'; }catch(e){ return false; } }
 function introJumpClick(){ try{ localStorage.setItem('ss_intro_jump_used','1'); }catch(e){} document.getElementById('introJumpBadge').style.display='none'; cmd('introjump'); }
 // 중지 → 헤드유닛도 검색화면으로(close), 태블릿도 검색화면으로.
 function stopToSearch(){ cmd('close'); loadingPlay=false; hideLoading(); hideScore(); manualHide=false; showPanel(false); }

 // 싱크 결정(헤드유닛 SecondScreenState.syncDecision 미러링)
 function syncDecision(targetMs,videoMs,speed,changed){
   if(changed || Math.abs(targetMs-videoMs)>1000) return {seek:true,rate:speed};
   var adj=Math.max(-0.03,Math.min(0.03,(targetMs-videoMs)/2000));
   return {seek:false,rate:speed*(1+adj)};
 }

 function showScore(d){
   elSN.textContent=d.score;
   elSG.textContent = d.score>=95?'🏆 완벽한 무대!':d.score>=88?'✨ 명 가수!':d.score>=80?'🔥 열창!':'👏 잘했어요!';
   elSD.textContent=d.breakdown||'';
   elScore.style.display='flex';
 }
 function hideScore(){ elScore.style.display='none'; }
 // 점수화면 아무 데나 터치 → 헤드유닛도 같이 스킵(검색으로, 카운트다운 취소) + 태블릿도 검색화면.
 elScore.addEventListener('click',function(){
   scoreDismissed=true; hideScore();
   cmd('back');                                            // 헤드유닛: 채점화면 닫고 검색으로(카운트다운 취소)
   document.getElementById('countdown').style.display='none';
   manualHide=false; showPanel(false);
 });

 // 헤드유닛 음성검색을 태블릿에 미러링. 결과(q:)가 오면 태블릿에서 자동 검색해 결과를 보여줘 뒷좌석이 고르게 한다.
 var lastVoiceQ='';
 function applyVoice(v){
   var el=document.getElementById('voicescreen');
   if(!v||v==='idle'){ el.style.display='none'; lastVoiceQ=''; return; }
   if(v.indexOf('q:')===0){   // 인식 결과 → 태블릿 검색화면에 결과 표시
     el.style.display='none';
     var q=v.slice(2);
     if(q && q!==lastVoiceQ){ lastVoiceQ=q; manualHide=false; showPanel(false); document.getElementById('q').value=q; doSearch(); }
     return;
   }
   var vi=document.getElementById('vi'), vt=document.getElementById('vt'), vs=document.getElementById('vs');
   if(v==='listening'){ vi.textContent='🎙'; vt.textContent='말씀하세요'; vs.textContent='노래 제목이나 가수를 말하면 검색해요'; }
   else if(v==='processing'){ vi.textContent='🌀'; vt.textContent='인식 중…'; vs.textContent='잠시만 기다려주세요'; }
   else if(v.indexOf('e:')===0){ vi.textContent='⚠️'; vt.textContent='음성 검색 실패'; vs.textContent=v.slice(2); }
   else { vi.textContent='🔎'; vt.textContent=v; vs.textContent=''; }
   el.style.display='flex';
 }

 async function tick(){
   var t0=performance.now(), d;
   // 안전장치는 fetch 앞에 — /now 폴링이 계속 실패해도(연결 끊김·엉뚱한 서버) 20초 뒤 로딩을 풀어 무한로딩을 막는다.
   if(loadingPlay && Date.now()-loadingAt>20000){ loadingPlay=false; hideLoading(); }
   try{ var r=await fetch('/now',{cache:'no-store'}); d=await r.json(); }catch(e){ return; }
   if(d.enabled===false){ loadingPlay=false; hideLoading(); document.getElementById('disabled').style.display='flex'; return; }
   document.getElementById('disabled').style.display='none';
   var ms=performance.now()-t0; rtt.push(ms); if(rtt.length>8)rtt.shift();
   var minRtt=Math.min.apply(null,rtt);

   elTitle.textContent = d.title || (d.phase==='idle'?'헤드유닛에서 곡을 고르세요':'연결됨');
   applyVoice(d.voice);
   var cd=document.getElementById('countdown');
   if(d.countdown){ cd.textContent=d.countdown; cd.style.display='block'; } else cd.style.display='none';
   if(d.phase==='scoring' && d.score>=0){ if(!scoreDismissed) showScore(d); }
   else { hideScore(); scoreDismissed=false; }
   document.getElementById('btnIntroJump').style.display=(d.hasIntroJump && d.phase==='playing')?'':'none';
   document.getElementById('introJumpBadge').style.display=introJumpUsed()?'none':'';

   // 곡이 바뀌었으면 새 스트림 로드
   var changed=false;
   if(d.videoId && d.streamUrl && curVid!==d.videoId){
     curVid=d.videoId; changed=true;
     loadingPlay=false; hideLoading();   // 영상 준비됨 → 로딩 끝
     panel.classList.remove('show'); manualHide=false;   // 곡 시작 → 검색화면 닫고 영상
     videoProxyTried=false;
     if(videoLoadTimer){clearTimeout(videoLoadTimer);videoLoadTimer=null;}
     video.src=d.streamUrl; video.muted=true;   // 우선 직접 재생(기존 와이파이·태블릿 인터넷 있으면 그대로)
     video.load(); if(started) video.play().catch(function(){});
     // 인터넷 없는 태블릿은 직접재생이 에러 없이 멈추기만 함 → 4초 내 데이터 못 받으면 프록시로 전환.
     (function(vid0){ videoLoadTimer=setTimeout(function(){ if(curVid===vid0 && !videoProxyTried && video.readyState<3) toProxy(); },4000); })(curVid);
   }
   // 헤드유닛에서 곡을 끄면(idle) 세컨드도 멈추고, 대기모드=풀스크린 검색화면을 띄운다.
   if(!d.videoId){
     if(loadingPlay){ hideScore(); showLoading(); return; }   // '지금 재생' 후 헤드유닛 준비 전 — 로딩 유지, 검색화면 안 띄움
     if(curVid!=='' || video.getAttribute('src')){ curVid=''; if(!video.paused)video.pause(); video.removeAttribute('src'); video.load(); }
     hideScore();
     if(!manualHide && !panel.classList.contains('show')) showPanel(false);   // 대기모드 = 풀스크린
     return;
   }
   if(!d.streamUrl){ if(loadingPlay) showLoading(); else elTitle.textContent=(d.title||'')+' — 불러오는 중…'; return; }

   if(d.playing && d.phase==='playing'){
     var speed=d.speed||1;
     var target=d.live + (minRtt/2)*speed - userOffset;   // 소리 지연만큼 영상을 맞춤
     if(d.duration>0) target=Math.max(0,Math.min(target,d.duration-200));
     lastTarget=target;   // loadedmetadata 재seek 용
     var vms=video.currentTime*1000;
     var dec=syncDecision(target,vms,speed,changed);
     if(dec.seek){ try{ video.currentTime=target/1000; }catch(e){} }
     else video.playbackRate=dec.rate;
     if(started && video.paused) video.play().catch(function(){});
   } else {
     if(!video.paused) video.pause();
   }
 }
 setInterval(tick,1000); tick();

 // ── 풀스크린 검색화면(헤드유닛 검색화면처럼) ──
 // slide=true → 재생 중 영상 옆 오른쪽 패널, false → 대기모드 풀스크린.
 function showPanel(slide){ panel.classList.add('show'); if(slide) panel.classList.add('slide'); else panel.classList.remove('slide'); loadHome(); }
 function hidePanel(){ panel.classList.remove('show'); manualHide=true; }
 function togglePanel(){ if(panel.classList.contains('show')) hidePanel(); else { manualHide=false; showPanel(!!curVid); } }
 function loadHome(){ loadQueue(); loadRecent(); loadRanking(); }

 // 공용 곡 카드(지금 재생 / 예약). score>=0 이면 점수 배지.
 function card(vid,title,sub,score){
   var t=esc(title), v=esc(vid), ta=t.replace(/\'/g,"&#39;");
   var badge=(score!=null&&score>=0)?'<span class="badge">'+score+'점</span>':'';
   var subhtml=sub?'<div class="c">'+esc(sub)+'</div>':'';
   return '<div class="item"><div class="t">'+t+badge+subhtml+'</div>'+
     '<div class="row"><button class="play" onclick="playNow(\''+v+'\',\''+ta+'\')">지금 재생</button>'+
     '<button class="res" onclick="reserve(this,\''+v+'\',\''+ta+'\')">예약</button></div></div>';
 }
 async function doSearch(){
   var q=document.getElementById('q').value.trim(); if(!q)return;
   var el=document.getElementById('results'); el.innerHTML='<div class="empty">검색 중…</div>';
   try{
     var res=await fetch('/search?q='+encodeURIComponent(q)); var d=await res.json();
     if(d.error){ el.innerHTML='<div class="empty">'+esc(d.error)+'</div>'; return; }
     if(!d.items.length){ el.innerHTML='<div class="empty">결과가 없어요.</div>'; return; }
     el.innerHTML='<h3>🔎 검색 결과</h3>'+d.items.map(function(it){ return card(it.videoId,it.title,it.channel,-1); }).join('');
   }catch(e){ el.innerHTML='<div class="empty">차에 연결하지 못했습니다.</div>'; }
 }
 function playNow(vid,title){ loadingPlay=true; loadingAt=Date.now(); cmd('play',vid,title); panel.classList.remove('show'); manualHide=false; showLoading(); }
 async function reserve(btn,vid,title){ btn.disabled=true; btn.textContent='예약됨'; try{ await fetch('/reserve?videoId='+encodeURIComponent(vid)+'&title='+encodeURIComponent(title)); loadQueue(); }catch(e){ btn.disabled=false; btn.textContent='예약'; } }
 async function loadQueue(){
   try{
     var res=await fetch('/queue'); var d=await res.json(); var el=document.getElementById('queue');
     if(!d.items.length){ el.innerHTML='<div class="empty">아직 예약된 곡이 없어요.</div>'; return; }
     el.innerHTML=d.items.map(function(it,i){ return '<div class="item"><div class="t"><span class="num">'+(i+1)+'</span> '+esc(it.title)+'</div><div class="row"><button class="res" style="background:#33334a" onclick="cancelRes(\''+esc(it.videoId)+'\')">취소</button></div></div>'; }).join('');
   }catch(e){}
 }
 async function loadRecent(){
   try{ var d=await (await fetch('/recent')).json(); var el=document.getElementById('recent');
     el.innerHTML = d.items.length ? d.items.map(function(it){ return card(it.videoId,it.title,'',it.score); }).join('') : '<div class="empty">아직 없어요.</div>';
   }catch(e){}
 }
 async function loadRanking(){
   try{ var d=await (await fetch('/ranking')).json(); var el=document.getElementById('ranking');
     el.innerHTML = d.items.length ? d.items.map(function(it){ return card(it.videoId,it.title,'',it.score); }).join('') : '<div class="empty">아직 없어요.</div>';
   }catch(e){}
 }
 async function cancelRes(vid){ try{ await fetch('/cancel?videoId='+encodeURIComponent(vid)); loadQueue(); }catch(e){} }
 document.getElementById('q').addEventListener('keydown',function(e){ if(e.key==='Enter')doSearch(); });
 setInterval(function(){ if(panel.classList.contains('show')) loadQueue(); },3000);
</script></body></html>
""".trimIndent()
}
