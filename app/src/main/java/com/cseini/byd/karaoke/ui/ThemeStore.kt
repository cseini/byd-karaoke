// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.ui

import android.content.Context
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.MonthDay
import java.util.zip.ZipInputStream

/** 테마 목록의 한 줄. url 이 있으면 내려받는 테마다. */
class ThemeEntry(
    val id: String, val name: String, val icon: String, val palette: String,
    val from: MonthDay?, val to: MonthDay?,
    val ver: Int, val size: Int, val sha256: String, val url: String, val preview: String,
) {
    companion object {
        private val ID = Regex("[a-z][a-z0-9_]{1,30}")
        private val URL = Regex("/themes/[a-z0-9_-]+\\.zip")
        private val PREVIEW = Regex("/themes/[a-z0-9_-]+\\.webp")

        /** 목록 파일 → (보여 줄 테마, 숨길 테마). 이 앱에 없는 색 묶음을 쓰는 테마는 건너뛴다. */
        fun list(json: String): Pair<List<ThemeEntry>, Set<String>> {
            val o = JSONObject(json)
            require(o.getInt("format") == 1) { "모르는 형식" }
            fun day(e: JSONObject, k: String) = if (e.isNull(k)) null else MonthDay.parse("--" + e.getString(k))
            val list = o.getJSONArray("themes").objects().filter { ID.matches(it.getString("id")) && it.getString("palette") in Season.PALETTES }.map {
                ThemeEntry(
                    it.getString("id"), it.getString("name"), it.getString("icon"), it.getString("palette"), day(it, "from"), day(it, "to"),
                    it.optInt("ver"), it.optInt("size"), it.optString("sha256"), it.optString("url").takeIf(URL::matches) ?: "",
                    it.optString("preview").takeIf(PREVIEW::matches) ?: "",
                )
            }
            return list to o.getJSONArray("hidden").strings().toSet()
        }
    }
}

/**
 * 테마 목록과 내려받은 테마 보관. 목록은 서버(테마 보관함)에서 받아 두고, 받은 적이 없으면 앱에 든 목록(assets/themes/index.json)을 쓴다.
 * 내려받은 테마는 files/themes/<id>-<ver>/ 에 둔다. 검사를 통과한 것만 그 이름으로 옮기므로, 폴더가 있으면 온전한 테마다.
 */
object ThemeStore {
    private const val BASE = "https://byd.cseini.co.kr"
    private const val APP = "karaoke"
    private const val MAX_ZIP = 4 * 1024 * 1024
    private const val MAX_FILES = 8 * 1024 * 1024
    private const val MAX_SIDE = 2600
    private val FILE = Regex("([a-z0-9_]+\\.webp|manifest\\.json)")
    private val DIR = Regex("([a-z][a-z0-9_]{1,30})-(\\d{1,6})")

    private lateinit var inside: List<ThemeEntry>
    @Volatile private var index: Pair<List<ThemeEntry>, Set<String>>? = null
    private val loaded = HashMap<String, Season>()

    private fun root(c: Context) = File(c.filesDir, "themes")

    /** 처음 부를 때 한 번 — 앱에 든 목록과 받아 둔 목록을 읽고, 덮어쓴 옛 판과 받다 만 것을 지운다. */
    @Synchronized
    private fun ready(c: Context): Pair<List<ThemeEntry>, Set<String>> {
        index?.let { return it }
        inside = ThemeEntry.list(c.assets.open("themes/index.json").bufferedReader().use { it.readText() }).first
        val dirs = root(c).listFiles().orEmpty().filter { it.isDirectory }
        val keep = dirs.mapNotNull { d -> DIR.matchEntire(d.name)?.let { Triple(it.groupValues[1], it.groupValues[2].toInt(), d) } }.groupBy { it.first }.map { (_, v) -> v.maxByOrNull { it.second }!!.third }
        (dirs - keep.toSet()).forEach { it.deleteRecursively() }
        val saved = File(root(c), "index.json")
        val list = if (saved.exists()) runCatching { ThemeEntry.list(saved.readText()) }.getOrNull() else null
        return merge(list).also { index = it }
    }

    /** 서버 목록에 아직 없는(더 옛날 목록) 앱 안의 테마도 보이게 한다. */
    private fun merge(list: Pair<List<ThemeEntry>, Set<String>>?): Pair<List<ThemeEntry>, Set<String>> {
        if (list == null) return inside to emptySet()
        val (shown, hidden) = list
        return (shown.filter { isInside(it.id) || it.url.isNotEmpty() } + inside.filter { b -> b.id !in hidden && shown.none { it.id == b.id } }) to hidden
    }

    private fun isInside(id: String) = inside.any { it.id == id }

    private fun installed(c: Context, id: String): File? =
        root(c).listFiles().orEmpty().filter { DIR.matchEntire(it.name)?.groupValues?.get(1) == id }.maxByOrNull { it.name.substringAfterLast('-').toInt() }

    /** 지금 바로 쓸 수 있는 테마(앱에 들었거나 내려받아 둔 것). 없으면 null. */
    @Synchronized
    private fun season(c: Context, id: String): Season? = loaded[id] ?: when {
        id == Season.BASIC.id -> Season.BASIC
        isInside(id) -> Season.parse(JSONObject(c.assets.open("themes/$id/manifest.json").bufferedReader().use { it.readText() })) { Pic("themes/$id/$it.webp", true) }
        else -> installed(c, id)?.let { d -> runCatching { Season.parse(JSONObject(File(d, "manifest.json").readText())) { Pic(File(d, "$it.webp").path, false) } }.getOrNull() }
    }?.also { loaded[id] = it }

    /** 오늘이 기간에 든 테마들(목록 순서). */
    fun today(list: List<ThemeEntry>, day: MonthDay) = list.filter { it.from != null && it.to != null && Season.covers(it.from, it.to, day) }

    fun current(c: Context, choice: String, day: MonthDay): Season {
        val (list, _) = ready(c)
        return if (choice == Season.AUTO) today(list, day).firstNotNullOfOrNull { season(c, it.id) } ?: Season.BASIC else season(c, choice) ?: Season.BASIC
    }

    /** 고르는 창의 한 칸. entry 가 있으면 먼저 내려받아야 한다. preview 는 작은 그림의 자리(없으면 null). */
    class Choice(val id: String, val label: String, val icon: String, val entry: ThemeEntry? = null, val preview: String? = null)

    private fun preview(e: ThemeEntry): String? =
        if (isInside(e.id)) "file:///android_asset/themes/${e.id}/preview.webp" else e.preview.takeIf { it.isNotEmpty() }?.let { BASE + it }

    /** 계절 자동 + 목록 + 기본. 쓰고 있는 테마는 목록에서 빠졌어도 보인다. */
    fun choices(c: Context, using: String): List<Choice> {
        val (list, _) = ready(c)
        val shown = list.map { Choice(it.id, it.name, it.icon, it.takeIf { e -> !isInside(e.id) && installed(c, e.id) == null }, preview(it)) }
        val extra = if (using == Season.AUTO || using == Season.BASIC.id || shown.any { it.id == using }) null else season(c, using)?.let { Choice(it.id, it.label, it.icon) }
        return listOf(Choice(Season.AUTO, "계절 자동", "🗓")) + shown + listOfNotNull(extra) + Choice(Season.BASIC.id, Season.BASIC.label, Season.BASIC.icon)
    }

    /**
     * 서버 목록을 새로 받고, 쓰고 있는 테마의 새 판이나 오늘 날짜의 계절 테마가 있으면 내려받아 둔다(다음에 화면을 만들 때 쓴다).
     * 오래 걸리므로 다른 스레드에서 부른다. 인터넷이 안 되면 받아 둔 목록을 그대로 쓴다. [mayDownload] 는 테마 파일을 받아도 되는지(와이파이에서만 받기).
     */
    fun sync(c: Context, choice: String, day: MonthDay, mayDownload: Boolean) {
        ready(c)
        try {
            val body = open("/themes/index.json?app=$APP").use { it.readBytes(256 * 1024) }.toString(Charsets.UTF_8)
            val list = ThemeEntry.list(body)
            root(c).mkdirs()
            val tmp = File(root(c), "index.new")
            tmp.writeText(body)
            if (!tmp.renameTo(File(root(c), "index.json"))) throw IOException("목록을 저장하지 못함")
            index = merge(list)
            if (!mayDownload) return
            val want = if (choice == Season.AUTO) today(ready(c).first, day).firstOrNull() else ready(c).first.firstOrNull { it.id == choice }
            if (want == null || isInside(want.id) || (installed(c, want.id)?.name?.substringAfterLast('-')?.toInt() ?: 0) >= want.ver) return
            install(c, want) {}
        } catch (e: Exception) {
            android.util.Log.w("THEME", "테마 목록·새 판 받기 실패: $e")
        }
    }

    /** 내려받아 검사한 뒤 보관한다. 하나라도 어긋나면 예외를 내고 아무것도 남기지 않는다. */
    @Throws(Exception::class)
    fun install(c: Context, e: ThemeEntry, onProgress: (Int) -> Unit) {
        require(e.url.isNotEmpty() && e.size in 1..MAX_ZIP) { "테마 정보 오류" }
        val zip = open(e.url).use { it.readBytes(e.size, onProgress) }
        val sha = MessageDigest.getInstance("SHA-256").digest(zip).joinToString("") { "%02x".format(it) }
        if (zip.size != e.size || !sha.equals(e.sha256, ignoreCase = true)) throw IOException("받은 파일이 손상됐습니다")
        val work = File(root(c), ".new-${e.id}")
        work.deleteRecursively()
        if (!work.mkdirs()) throw IOException("저장할 자리를 만들지 못함")
        try {
            unpack(zip, work)
            val m = JSONObject(File(work, "manifest.json").readText())
            require(m.getString("id") == e.id && m.getInt("ver") == e.ver) { "다른 테마의 파일" }
            for (n in m.getJSONArray("files").strings()) {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(File(work, "$n.webp").path, o)
                require(o.outWidth in 1..MAX_SIDE && o.outHeight in 1..MAX_SIDE) { "그림 오류: $n" }
            }
            Season.parse(m) { n -> Pic(File(work, "$n.webp").also { require(it.exists()) { "그림 없음: $n" } }.path, false) }
            val dir = File(root(c), "${e.id}-${e.ver}")
            dir.deleteRecursively()
            if (!work.renameTo(dir)) throw IOException("저장하지 못함")
        } finally {
            work.deleteRecursively()
        }
    }

    /** 정해진 이름의 파일만, 정해진 크기까지만 푼다. */
    internal fun unpack(zip: ByteArray, dir: File) {
        var left = MAX_FILES
        ZipInputStream(zip.inputStream()).use { z ->
            while (true) {
                val n = z.nextEntry ?: break
                require(FILE.matches(n.name)) { "모르는 파일: ${n.name}" }
                val data = z.readBytes(left)
                left -= data.size
                File(dir, n.name).writeBytes(data)
            }
        }
    }

    private fun open(path: String): java.io.InputStream {
        val u = URL(BASE + path).openConnection() as HttpURLConnection
        u.connectTimeout = 8000
        u.readTimeout = 20000
        u.instanceFollowRedirects = false
        if (u.responseCode != 200) { u.disconnect(); throw IOException("서버 응답 ${u.responseCode}") }
        return u.inputStream
    }

    /** [max] 바이트를 넘으면 예외. onProgress 는 max 에 대한 백분율. */
    private fun java.io.InputStream.readBytes(max: Int, onProgress: (Int) -> Unit = {}): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        while (true) {
            val n = read(buf)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > max) throw IOException("파일이 너무 큽니다")
            out.write(buf, 0, n)
            onProgress((out.size() * 100L / max).toInt())
        }
    }
}
