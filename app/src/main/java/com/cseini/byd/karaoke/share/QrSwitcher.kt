// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.share

import android.widget.ImageView
import android.widget.TextView

/**
 * QR + 접속 주소 표시. 서버는 모든 인터페이스에 바인딩되므로 차의 어떤 IP로도 접속되는데,
 * 유닛(DiLink 3/5 등)마다 인터페이스 구성이 달라 자동 선택이 틀릴 수 있다.
 * → 주소나 QR을 탭하면 다음 후보 주소로 바꿔가며 시도할 수 있게 한다.
 */
object QrSwitcher {

    /** @return 후보 개수(0이면 네트워크 없음).
     * @param tokenParam 쿼리 문자열(예: "?t=abc123"). 없으면 빈 문자열. */
    fun bind(qr: ImageView, urlView: TextView, hint: TextView?, port: Int, tokenParam: String = ""): Int {
        // 이름 주소(byd-karaoke.local)를 맨 앞에 — IP 가 바뀌어도 같고 홈 화면 추가에도 안전하다. 안 열리면 주소를 눌러 IP 로 넘어간다.
        val ips = localIpCandidates(qr.context)
        val cands = if (ips.isEmpty()) ips else (ReserveServer.nameHost()?.let { listOf(LocalIp(it, "이름 주소")) }.orEmpty() + ips)
        if (cands.isEmpty()) return 0
        var idx = 0

        fun render() {
            val c = cands[idx]
            val url = "http://${hostForUrl(c.ip)}:$port/$tokenParam"
            urlView.text = url
            qr.setImageBitmap(qrBitmap(url, 480))
            hint?.text = if (c.iface == "이름 주소") {
                "이름 주소입니다. 일부 태블릿은 열리지 않아요 — 안 열리면 위 주소나 QR을 눌러 IP 주소로 바꿔서 접속하세요 (1/${cands.size})"
            } else if (cands.size > 1) {
                "IP 주소 ${idx + 1}/${cands.size} (${c.iface}) · 연결이 안 되면 주소를 눌러 다른 주소로 바꿔보세요"
            } else {
                "접속이 안 되면 차와 폰이 같은 WiFi(핫스팟)에 있는지 확인하세요"
            }
            // 홈 화면에 추가할 땐 IP 가 바뀌어도 되는 단축 주소로(서버 등록이 확인된 때만 표시).
            GoLink.shortUrl(qr.context)?.let { hint?.append("\n홈 화면에 추가할 땐 이 주소로: $it\n단축 주소용 기기 LAN 주소는 24시간만 보관합니다 (byd.cseini.co.kr/go/privacy)") }
        }

        val next = {
            if (cands.size > 1) { idx = (idx + 1) % cands.size; render() }
        }
        urlView.setOnClickListener { next() }
        qr.setOnClickListener { next() }
        render()
        return cands.size
    }

    /** "http://1.2.3.4:8080/" 에서 포트만 추출(실패 시 기본값). */
    fun portOf(url: String?, def: Int): Int =
        // 뒤에 경로·쿼리(?t=토큰)가 붙어도 포트를 찾는다 — 공유 서버는 랜덤 포트라 기본값으로 떨어지면 QR 이 틀린다.
        Regex(":(\\d+)(?:/.*)?$").find(url.orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: def
}
