// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke

import android.content.Context

object CafeNick {
    /** 설치할 때 한 번 만든 무작위 8hex 꼬리표(PII 아님) — 기기 고유번호와 무관하고 다른 앱과도 연결되지 않는다. 앱을 지우면 새로 만들어진다. */
    fun deviceTag(ctx: Context): String {
        val p = ctx.applicationContext.getSharedPreferences("device_tag", Context.MODE_PRIVATE)
        p.getString("v", null)?.let { return it }
        val b = ByteArray(4).also { java.security.SecureRandom().nextBytes(it) }
        return b.joinToString("") { "%02x".format(it.toInt() and 0xff) }.also { p.edit().putString("v", it).apply() }
    }
}
