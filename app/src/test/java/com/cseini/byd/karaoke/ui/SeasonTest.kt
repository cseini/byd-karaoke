package com.cseini.byd.karaoke.ui

import java.time.MonthDay
import org.junit.Assert.assertEquals
import org.junit.Test

class SeasonTest {
    private fun auto(m: Int, d: Int) = Season.pick(Season.AUTO, MonthDay.of(m, d))

    @Test fun 날짜에_맞는_테마를_고른다() {
        assertEquals(Season.BASIC, auto(11, 30))
        assertEquals(Season.CHRISTMAS, auto(12, 1))
        assertEquals(Season.CHRISTMAS, auto(12, 31))
        assertEquals(Season.WINTER, auto(1, 1))
        assertEquals(Season.WINTER, auto(2, 28))
        assertEquals(Season.WINTER, auto(2, 29))
        assertEquals(Season.BASIC, auto(3, 1))
    }

    @Test fun 직접_고른_테마가_날짜보다_우선한다() {
        assertEquals(Season.BASIC, Season.pick("basic", MonthDay.of(12, 25)))
        assertEquals(Season.CHRISTMAS, Season.pick("christmas", MonthDay.of(7, 1)))
    }

    @Test fun 기간이_없는_테마는_직접_고를_때만_나온다() {
        val year = (0L..365L).map { java.time.LocalDate.of(2028, 1, 1).plusDays(it) }.map { Season.pick(Season.AUTO, MonthDay.from(it)) }.toSet()
        assertEquals(setOf(Season.CHRISTMAS, Season.WINTER, Season.BASIC), year)
        assertEquals(Season.FROZEN, Season.pick("frozen", MonthDay.of(12, 25)))
        assertEquals(Season.HEARTH, Season.pick("hearth", MonthDay.of(7, 1)))
    }

    @Test fun 없어진_테마를_골라_뒀으면_자동으로_돌아간다() {
        assertEquals(Season.WINTER, Season.pick("옛테마", MonthDay.of(1, 10)))
    }
}
