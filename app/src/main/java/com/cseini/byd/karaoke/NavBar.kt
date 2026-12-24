// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke

import android.widget.Button
import com.cseini.byd.karaoke.ui.NavBarView

/** 공용 메뉴(홈·검색·녹음함·설정) 배선. 현재 화면 버튼은 강조. */
object NavBar {

    /**
     * 모든 화면(검색/녹음함/랭킹/설정)은 MainActivity 창 안의 오버레이라, 하단바는 Activity 를
     * 띄우지 않고 호스트가 화면만 바꾼다(차량 런처의 분할화면 유지).
     * current 는 "search"|"recordings"|"ranking"|"settings".
     */
    fun wireEmbedded(root: android.view.View, current: String, go: (String) -> Unit) {
        fun bindOne(id: Int, target: String) {
            val btn = root.findViewById<Button>(id) ?: return
            btn.setOnClickListener { if (target != current) go(target) }
        }
        // 홈은 이미 검색화면이어도(current=="search") 항상 눌려야 한다 — "어떤 상황에서든 검색
        // 대기 상태로" 리셋하는 버튼이라, "현재 화면과 같으면 무시"하는 bindOne 규칙을 안 따른다.
        root.findViewById<Button>(R.id.nav_home)?.setOnClickListener { go("home") }
        // 홈에서 누르면 검색창을 열어 준다(호스트가 처리).
        root.findViewById<Button>(R.id.nav_search)?.setOnClickListener { go("search") }
        bindOne(R.id.nav_recordings, "recordings")
        bindOne(R.id.nav_settings, "settings")
        val selected = when (current) {
            "recordings" -> R.id.nav_recordings
            "settings" -> R.id.nav_settings
            else -> R.id.nav_home
        }
        root.findViewById<NavBarView>(R.id.navbar).select(selected)
    }
}
