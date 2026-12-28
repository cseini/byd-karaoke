package com.cseini.byd.karaoke.ui

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.MonthDay
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SeasonTest {
    private val assets = File("src/main/assets/themes")
    private val inside = ThemeEntry.list(File(assets, "index.json").readText()).first
    private fun auto(m: Int, d: Int) = ThemeStore.today(inside, MonthDay.of(m, d)).map { it.id }

    @Test fun 날짜에_맞는_테마를_고른다() {
        assertEquals(emptyList<String>(), auto(11, 30))
        assertEquals(listOf("christmas"), auto(12, 1))
        assertEquals(listOf("christmas"), auto(12, 31))
        assertEquals(listOf("winter"), auto(1, 1))
        assertEquals(listOf("winter"), auto(2, 29))
        assertEquals(emptyList<String>(), auto(3, 1))
    }

    @Test fun 해를_넘기는_기간() {
        fun on(m: Int, d: Int) = Season.covers(MonthDay.of(12, 20), MonthDay.of(1, 5), MonthDay.of(m, d))
        assertTrue(on(12, 20)); assertTrue(on(1, 5)); assertFalse(on(1, 6)); assertFalse(on(12, 19))
    }

    @Test fun 앱에_든_테마는_색_묶음과_그림이_모두_있다() {
        assertEquals(listOf("christmas", "winter", "frozen", "hearth"), inside.map { it.id })
        for (e in inside) {
            val m = JSONObject(File(assets, "${e.id}/manifest.json").readText())
            assertEquals(1, m.getInt("format"))
            assertEquals(e.id, m.getString("id"))
            assertTrue(m.getString("palette") in Season.PALETTES)
            val files = m.getJSONArray("files").strings()
            for (n in files + "preview") assertTrue("${e.id}/$n", File(assets, "${e.id}/$n.webp").exists())
            for (n in listOf("bg_wide", "frame", "strip", m.getString("corner")) + m.getJSONArray("hang").strings()) assertTrue("${e.id}/$n", n in files)
            for (shape in listOf("wide", "tall")) for (i in m.getJSONObject("items").getJSONArray(shape).objects()) assertTrue(i.getString("pic") in files)
        }
    }

    private fun entry(more: String) = """{"id":"cherry","name":"봄","icon":"i","palette":"blossom","from":null,"to":null,"ver":3,"size":10,"sha256":"aa","url":"/themes/cherry-3.zip","preview":"/themes/cherry-3.webp"$more}"""
    private fun index(vararg t: String) = """{"ok":true,"format":1,"themes":[${t.joinToString()}],"hidden":["winter"]}"""

    @Test fun 서버_목록을_읽는다() {
        val (list, hidden) = ThemeEntry.list(index(entry("")))
        assertEquals("/themes/cherry-3.zip", list.single().url)
        assertEquals(setOf("winter"), hidden)
        assertEquals("/themes/cherry-3.webp", list.single().preview)
    }

    @Test fun 모르는_색_묶음이나_이상한_주소는_받지_않는다() {
        assertTrue(ThemeEntry.list(index(entry("").replace("blossom", "neon"))).first.isEmpty())
        assertTrue(ThemeEntry.list(index(entry("").replace("cherry\",\"name", "../x\",\"name"))).first.isEmpty())
        assertEquals("", ThemeEntry.list(index(entry("").replace("/themes/cherry-3.zip", "https://example.com/a.zip"))).first.single().url)
        assertThrows(Exception::class.java) { ThemeEntry.list(index().replace("\"format\":1", "\"format\":2")) }
        assertThrows(Exception::class.java) { ThemeEntry.list("<html>") }
    }

    private fun zip(vararg f: Pair<String, ByteArray>) = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> for ((n, b) in f) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } } }.toByteArray()

    @Test fun 묶음은_정해진_이름과_크기만_푼다() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            ThemeStore.unpack(zip("manifest.json" to "{}".toByteArray(), "bg_wide.webp" to ByteArray(9)), dir)
            assertEquals(setOf("manifest.json", "bg_wide.webp"), dir.list()!!.toSet())
            for (bad in listOf("../a.webp", "a/b.webp", "/etc/a.webp", "a.sh", "A.webp")) assertThrows(bad, Exception::class.java) { ThemeStore.unpack(zip(bad to ByteArray(1)), dir) }
            assertThrows(Exception::class.java) { ThemeStore.unpack(zip("a.webp" to ByteArray(5_000_000), "b.webp" to ByteArray(5_000_000)), dir) }
        } finally { dir.deleteRecursively() }
    }
}
