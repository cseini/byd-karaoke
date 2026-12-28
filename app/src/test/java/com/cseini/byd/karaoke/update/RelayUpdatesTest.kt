// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RelayUpdatesTest {
    @Test
    fun relayTakesOverOnlyWhenItSaysSo() {
        assertEquals(true, RelayUpdates.centralIn("""{"relay_ver":1513,"upd_center":1}"""))
        assertEquals(false, RelayUpdates.centralIn("""{"relay_ver":1513,"upd_center":0}"""))
        assertEquals(false, RelayUpdates.centralIn("""{"relay_ver":1510}"""))
    }

    @Test
    fun otherServersAreNotRelay() {
        assertNull(RelayUpdates.centralIn("{}"))
        assertNull(RelayUpdates.centralIn("<html></html>"))
        assertNull(RelayUpdates.centralIn("""{"upd_center":1}"""))
    }
}
