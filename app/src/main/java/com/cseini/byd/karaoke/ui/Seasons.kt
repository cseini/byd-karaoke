// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.TypedValue
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt
import com.cseini.byd.karaoke.R
import com.cseini.byd.karaoke.data.SettingsStore
import com.cseini.byd.karaoke.update.UpdateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneId

/** 화면 색 묶음에서 지금 테마의 색을 꺼낸다. */
@ColorInt
fun Context.themeColor(@AttrRes attr: Int): Int =
    TypedValue().also { check(theme.resolveAttribute(attr, it, true)) { "테마에 없는 색" } }.data

/** 테마 그림 한 장. 앱에 든 테마면 assets 안의 자리, 내려받은 테마면 파일 자리다. */
data class Pic(val path: String, val inside: Boolean) {
    fun load(c: Context): Bitmap =
        checkNotNull((if (inside) c.assets.open(path) else File(path).inputStream()).use { BitmapFactory.decodeStream(it) }) { "그림을 풀 수 없음: $path" }
}

/** 빈자리에 놓는 장식. hang 이면 위에서 끈으로 매단다. */
class Prop(val pic: Pic, val hang: Boolean)

/** 테마의 꾸밈 묶음. 내용은 테마 보관함(link-themes)이 만드는 manifest.json 에 있다. */
class Decor(
    /** 메뉴·목록 뒤 배경 풍경. */
    val scene: Scene,
    /** 최근곡 썸네일 테두리. */
    val frame: CardFrame,
    /** 검색창 테두리. */
    val searchFrame: CardFrame,
    /** 묶음 제목 앞 작은 그림 — 제목마다 차례로 쓴다. */
    val titles: List<Pic>,
    /** 메뉴 가장자리에 두르는 가지 장식. */
    val strip: GarlandStrip,
    /** 왼쪽 메뉴 위에 매다는 그림들. */
    val hanging: List<Pic>,
    /** 왼쪽 메뉴 맨 아래 빈자리에 놓는 그림. */
    val corner: Pic?,
    /** 분류 단추 오른쪽 빈자리에 늘어놓는 장식. */
    val shelf: List<Prop>,
)

/** 화면 테마 하나. 앱에 든 것과 내려받은 것이 같은 형식(manifest.json)을 쓴다. 목록·내려받기는 [ThemeStore]. */
class Season(val id: String, val label: String, val icon: String, val style: Int, val decor: Decor?) {
    companion object {
        /** 날짜에 맞춰 자동 — 사용자가 골랐을 때만. */
        const val AUTO = "auto"
        val BASIC = Season("basic", "기본", "🎤", 0, null)

        /** 앱에 든 색 묶음(themes_season.xml). 내려받은 테마도 이 중에서 고른다. */
        val PALETTES = mapOf(
            "christmas" to R.style.Season_Christmas, "winter" to R.style.Season_Winter, "frozen" to R.style.Season_Frozen, "hearth" to R.style.Season_Hearth,
            "blossom" to R.style.Season_Blossom, "ocean" to R.style.Season_Ocean, "autumn" to R.style.Season_Autumn, "halloween" to R.style.Season_Halloween,
        )

        /** 해를 넘기는 기간(예: 12월 20일~1월 5일)도 된다. */
        fun covers(from: MonthDay, to: MonthDay, day: MonthDay): Boolean = if (from <= to) day in from..to else day >= from || day <= to

        private fun today() = MonthDay.from(LocalDate.now(ZoneId.of("Asia/Seoul")))

        fun current(c: Context): Season = ThemeStore.current(c, SettingsStore(c).season, today())

        /** '와이파이에서만 업데이트'를 켰는데 와이파이가 아니면 테마도 받지 않는다. */
        fun downloadBlocked(c: Context): Boolean = UpdateFlow.wifiBlocked(c)

        private var checkedAt = 0L

        /** 테마 목록을 새로 받는다 — 화면이 보일 때 부르고, 한 시간에 한 번만 실제로 받는다. */
        fun refresh(c: Context) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (checkedAt != 0L && now - checkedAt < 3_600_000L) return
            checkedAt = now
            val app = c.applicationContext
            Thread { ThemeStore.sync(app, SettingsStore(app).season, today(), !downloadBlocked(app)) }.start()
        }

        /** manifest.json → 테마. 이 앱이 모르는 형식이면 예외. [pic] 은 그림 이름을 자리로 바꾼다. */
        fun parse(m: JSONObject, pic: (String) -> Pic): Season {
            require(m.getInt("format") == 1) { "모르는 형식" }
            val files = m.getJSONArray("files").strings().toSet()
            val lights = m.getJSONObject("lights")
            fun lightsOf(name: String): FloatArray {
                val a = lights.optJSONArray(name) ?: return FloatArray(0)
                return FloatArray(a.length() * 3) { a.getJSONArray(it / 3).getDouble(it % 3).toFloat() }
            }
            fun photo(shape: String): Photo {
                val name = if ("bg_$shape" in files) "bg_$shape" else "bg_wide"
                val items = m.getJSONObject("items").getJSONArray(shape).objects().map {
                    Sprite(pic(it.getString("pic")), it.getDouble("x").toFloat(), it.getDouble("y").toFloat(), it.getDouble("w").toFloat(), it.getBoolean("stand"))
                }
                return Photo(pic(name), m.getJSONObject("focus").getJSONArray("bg_$shape").getDouble(0).toFloat(), lightsOf(name), items)
            }
            fun color(i: Int) = (0xFF000000 or m.getJSONArray("tube").getString(i).removePrefix("#").toLong(16)).toInt()
            return Season(
                m.getString("id"), m.getString("name"), m.getString("icon"), PALETTES.getValue(m.getString("palette")),
                Decor(
                    Scene(photo("wide"), photo("tall")),
                    GarlandFrame(pic("frame"), lightsOf("frame")),
                    TubeFrame(SEARCH_RADIUS, color(0), color(1)),
                    m.getJSONArray("titles").strings().filter { it in files }.map(pic),
                    GarlandStrip(pic("strip")),
                    m.getJSONArray("hang").strings().map(pic),
                    m.optString("corner").takeIf { it in files }?.let(pic),
                    m.getJSONArray("shelf").objects().filter { it.getString("pic") in files }.map { Prop(pic(it.getString("pic")), it.optBoolean("hang")) },
                ),
            )
        }

        private const val SEARCH_RADIUS = 25
    }
}

internal fun JSONArray.strings() = List(length()) { getString(it) }
internal fun JSONArray.objects() = List(length()) { getJSONObject(it) }
