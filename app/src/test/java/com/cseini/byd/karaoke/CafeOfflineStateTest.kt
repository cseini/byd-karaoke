package com.cseini.byd.karaoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CafeOfflineStateTest {
    private val day = 24L * 3600 * 1000
    private val now = 100 * day
    private val enforced = now - 10 * day

    private fun state(hasTok: Boolean, last: String?, passAt: Long = 0L, enforceAt: Long = enforced) =
        CafeAuthSync.offlineState(hasTok, last, "제목", "본문", enforceAt, passAt, now)

    @Test fun 중지였던_기기는_통신이_안_돼도_중지_안내() {
        val st = state(true, "paused", passAt = now - day)
        assertFalse(st.pass)
        assertTrue(st.paused)
        assertTrue(st.offline)
        assertEquals("제목", st.pauseTitle)
        assertEquals("본문", st.pauseBody)
    }

    @Test fun 통과였던_기기는_오래_지나도_통과() {
        assertTrue(state(true, "pass", passAt = now - 30 * day).pass)
    }

    @Test fun 저장된_답이_없는_인증_기기는_막지_않는다() {
        val st = state(true, null)
        assertTrue(st.pass)
        assertFalse(st.paused)
        assertTrue(st.offline)
    }

    @Test fun 거절됐던_기기는_제한_시각_뒤_막는다() {
        assertFalse(state(true, "deny", passAt = now - day).pass)
        assertTrue(state(true, "deny", enforceAt = now + day).pass)
    }

    @Test fun 인증한_적_없는_기기는_예전과_같다() {
        assertFalse(state(false, null).pass)
        assertTrue(state(false, null, passAt = now - day).pass)
        assertTrue(state(false, null, enforceAt = now + day).pass)
        assertTrue(state(false, null, enforceAt = 0L).pass)
        assertFalse(state(false, "paused").paused)
    }

    @Test fun 중지_안내를_닫은_날은_한국_자정에_바뀐다() {
        val beforeMidnight = 1_798_037_999_000L   // 2026-12-23 23:59:59 KST
        assertEquals("20261223", CafeGate.dayKey(beforeMidnight))
        assertEquals("20261224", CafeGate.dayKey(beforeMidnight + 1000))
    }
}
