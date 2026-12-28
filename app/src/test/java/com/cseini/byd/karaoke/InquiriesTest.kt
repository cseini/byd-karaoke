// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InquiriesTest {
    private val now = 1_800_000_000_000L
    private fun q(secret: String, ts: Long) = Inquiry(secret, 1, "버그", listOf(InquirySent("글", ts)), emptyList())

    @Test
    fun hashMatchesServer() {
        // 서버 zp/reply-thread.js 의 threadHash 로 계산한 값
        assertEquals("9313621d0a528e5a2dc15956d4c805070c7f6a9c201a433a783b8bfb2e87ca95", Inquiries.threadHash("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"))
    }

    @Test
    fun followUpStaysInSameInquiry() {
        val a = Inquiries.addSent(emptyList(), "s1", 10, "오류", "처음", now)
        val b = Inquiries.addSent(a, "s1", 11, "오류", "이어서", now + 1)
        assertEquals(1, b.size)
        assertEquals(10L, b[0].num)
        assertEquals(listOf("처음", "이어서"), b[0].sent.map { it.body })
    }

    @Test
    fun mergeFollowsIndexAndSkipsKnown() {
        val list = listOf(q("a", now), q("b", now))
        val messages = JSONArray("""[{"i":0,"id":"m1","body":"b 답장","ts":5,"read":false},{"i":0,"id":"m2","body":"또","ts":4,"read":true}]""")
        val once = Inquiries.merge(list, listOf("b", "a"), messages)
        assertTrue(once[0].replies.isEmpty())
        assertEquals(listOf("m2", "m1"), once[1].replies.map { it.id })
        assertEquals(1, once[1].unread)
        assertEquals(2, Inquiries.merge(once, listOf("b", "a"), messages)[1].replies.size)
    }

    @Test
    fun keepsRecentTwentyWithinNinetyDays() {
        val list = (0 until 25).map { q("s$it", now - it) } + q("old", now - Inquiries.TTL_MS)
        val kept = Inquiries.prune(list, now)
        assertEquals(Inquiries.CAP, kept.size)
        assertEquals("s0", kept[0].secret)
    }

    @Test
    fun saveAndRead() {
        val src = listOf(Inquiry("s", 7, "건의", listOf(InquirySent("줄\n바꿈", 1)), listOf(InquiryReply("m", "답", 2, false, true))))
        val back = Inquiries.read(Inquiries.write(src)).single()
        assertEquals("줄\n바꿈", back.sent[0].body)
        assertEquals(1, back.unread)
        assertTrue(back.replies[0].noticed)
    }
}
