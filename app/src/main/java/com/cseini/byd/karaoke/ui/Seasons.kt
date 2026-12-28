// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.ui

import android.content.Context
import android.util.TypedValue
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt
import com.cseini.byd.karaoke.R
import com.cseini.byd.karaoke.data.SettingsStore
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneId

/** 화면 색 묶음에서 지금 테마의 색을 꺼낸다. */
@ColorInt
fun Context.themeColor(@AttrRes attr: Int): Int =
    TypedValue().also { check(theme.resolveAttribute(attr, it, true)) { "테마에 없는 색" } }.data

/** 테마의 꾸밈 묶음. 그림(season_*.webp)과 전구 자리(SeasonLights)는 테마 보관함(link-themes)에서 내보낸다. */
class Decor(
    /** 메뉴·목록 뒤 배경 풍경. */
    val scene: Scene,
    /** 최근곡 썸네일 테두리. */
    val frame: CardFrame,
    /** 검색창 테두리. */
    val searchFrame: CardFrame,
    /** 메뉴 가장자리에 두르는 가지 장식. */
    val strip: GarlandStrip,
    /** 묶음 제목 앞 작은 그림. */
    val titleIcon: Int,
    /** 왼쪽 메뉴 위에 매다는 그림들. */
    val hanging: List<Int>,
)

private val NO_LIGHTS = FloatArray(0)

/**
 * 계절·특별한 날 테마. 사용자가 '계절 자동'을 골랐으면 오늘 날짜가 기간에 든 첫 테마를 쓴다(앞에 있을수록 우선).
 * 기간이 없는 테마는 설정에서 직접 고를 때만 쓴다.
 * 새 테마 = 테마 보관함(link-themes)에서 색 묶음·그림을 내보내고 + 여기 한 줄(+ 꾸미고 싶으면 Decor).
 */
enum class Season(
    val id: String,
    val label: String,
    val icon: String,
    val style: Int,
    private val from: MonthDay?,
    private val to: MonthDay?,
    val decor: Decor?,
) {
    CHRISTMAS(
        "christmas", "크리스마스", "🎄", R.style.Season_Christmas, MonthDay.of(12, 1), MonthDay.of(12, 31),
        Decor(
            Scene(
                Photo(R.drawable.season_xmas_wide, 1f, SeasonLights.XMAS_WIDE, listOf(Sprite(R.drawable.season_sleigh, 0.86f, 0.3f, 0.23f))),
                Photo(R.drawable.season_xmas_tall, 1f, SeasonLights.XMAS_TALL, listOf(Sprite(R.drawable.season_sleigh, 0.6f, 0.53f, 0.42f))),
            ),
            GarlandFrame(R.drawable.season_frame_xmas, SeasonLights.FRAME_XMAS),
            TubeFrame(25, 0xFFCF2F38.toInt(), 0xFFFFFFFF.toInt()),
            GarlandStrip(R.drawable.season_strip_xmas),
            R.drawable.season_holly,
            listOf(R.drawable.season_ball_red, R.drawable.season_ball_gold, R.drawable.season_ball_green),
        ),
    ),
    WINTER(
        "winter", "겨울", "❄️", R.style.Season_Winter, MonthDay.of(1, 1), MonthDay.of(2, 29),
        Decor(
            Scene(
                Photo(R.drawable.season_winter_wide, 0.5f, NO_LIGHTS),
                Photo(R.drawable.season_winter_wide, 0.97f, NO_LIGHTS),
            ),
            GarlandFrame(R.drawable.season_frame_winter, SeasonLights.FRAME_WINTER),
            TubeFrame(25, 0xFF8AD0F7.toInt(), 0xFFF4FAFD.toInt()),
            GarlandStrip(R.drawable.season_strip_winter),
            R.drawable.season_snowman,
            emptyList(),
        ),
    ),
    FROZEN(
        "frozen", "꽁꽁 얼음", "🧊", R.style.Season_Frozen, null, null,
        Decor(
            Scene(
                Photo(R.drawable.season_frozen_bg_wide, 1f, SeasonLights.FROZEN_WIDE),
                Photo(R.drawable.season_frozen_bg_tall, 1f, SeasonLights.FROZEN_TALL),
            ),
            GarlandFrame(R.drawable.season_frozen_frame, SeasonLights.FRAME_FROZEN),
            TubeFrame(25, 0xFF8FE6F7.toInt(), 0xFFF4FDFF.toInt()),
            GarlandStrip(R.drawable.season_frozen_strip),
            R.drawable.season_frozen_crystal,
            listOf(R.drawable.season_frozen_snowflake, R.drawable.season_frozen_icicle, R.drawable.season_frozen_ball),
        ),
    ),
    HEARTH(
        "hearth", "벽난로 산장", "🔥", R.style.Season_Hearth, null, null,
        Decor(
            Scene(
                Photo(R.drawable.season_hearth_bg_wide, 1f, SeasonLights.HEARTH_WIDE),
                Photo(R.drawable.season_hearth_bg_tall, 1f, SeasonLights.HEARTH_TALL),
            ),
            GarlandFrame(R.drawable.season_hearth_frame, SeasonLights.FRAME_HEARTH),
            TubeFrame(25, 0xFFA83226.toInt(), 0xFFF1E2CC.toInt()),
            GarlandStrip(R.drawable.season_hearth_strip),
            R.drawable.season_hearth_cocoa,
            listOf(R.drawable.season_hearth_lantern, R.drawable.season_hearth_pinecone, R.drawable.season_hearth_mitten),
        ),
    ),
    BASIC("basic", "기본", "🎤", 0, null, null, null);

    /** 해를 넘기는 기간(예: 12월 20일~1월 5일)도 된다. */
    fun covers(day: MonthDay): Boolean {
        if (from == null || to == null) return false
        return if (from <= to) day in from..to else day >= from || day <= to
    }

    companion object {
        const val AUTO = "auto"
        private val KOREA = ZoneId.of("Asia/Seoul")

        fun pick(choice: String, today: MonthDay): Season =
            entries.firstOrNull { if (choice == AUTO) it.covers(today) else it.id == choice } ?: BASIC

        fun current(c: Context): Season = pick(SettingsStore(c).season, MonthDay.from(LocalDate.now(KOREA)))
    }
}
