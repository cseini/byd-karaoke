// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.children
import androidx.core.widget.TextViewCompat
import com.cseini.byd.karaoke.R
import com.google.android.material.button.MaterialButton

/**
 * 창 모양 판정. 키보드가 올라와 화면이 줄어도 모양이 뒤집히지 않게 실제 뷰 크기가 아니라 창 구성값으로 정한다.
 * (액티비티가 크기 변경을 직접 처리하므로 구성값은 항상 지금 창의 것이다)
 */
object WindowShape {
    fun width(c: Context) = c.resources.configuration.screenWidthDp
    fun height(c: Context) = c.resources.configuration.screenHeightDp

    /** 세로로 길거나, 런처 분할의 작은 칸처럼 폭이 좁거나, 왼쪽 메뉴 네 개가 다 안 들어갈 만큼 낮은 창. */
    fun stacked(c: Context) = width(c) < 500 || height(c) > width(c) || height(c) < 350

    fun narrow(c: Context) = width(c) < 500

    /** 영상 옆에 조작 패널을 세울 만큼 넓은 창. */
    fun wide(c: Context) = !stacked(c) && width(c) >= 900 && width(c) * 2 >= height(c) * 3
}

private fun View.dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
/** 메뉴와 본문이 맞닿은 가장자리에 두르는 장식의 두께(dp). 메뉴 칸은 이 자리를 비운다. */
private const val STRIP = 16

private fun exactly(px: Int) = View.MeasureSpec.makeMeasureSpec(px.coerceAtLeast(0), View.MeasureSpec.EXACTLY)

/** 메뉴(첫째 자식)와 본문(둘째 자식) — 가로로 넓으면 메뉴를 왼쪽 세로줄로, 아니면 맨 아래 줄로 놓는다. */
class NavShell @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : ViewGroup(c, a) {
    private var stacked = false
    private var navSize = 0
    private val scene = Season.current(c).decor?.scene

    init { setWillNotDraw(scene == null) }

    /** 불빛 반짝임 — 이 화면이 보일 때만, 1초에 두 번쯤. 노래하는 동안(재생 화면이 덮은 동안)은 쉰다. */
    private val twinkle = object : Runnable {
        override fun run() {
            if (isShown && rootView.findViewById<View>(R.id.embed_overlay)?.visibility != VISIBLE) { Twinkle.advance(); invalidate() }
            postDelayed(this, 450)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        removeCallbacks(twinkle)
        if (scene != null && visibility == VISIBLE) post(twinkle)
    }

    override fun onDraw(canvas: Canvas) {
        scene?.draw(context, canvas, width, height - paddingBottom - if (stacked) navSize else 0)
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val height = MeasureSpec.getSize(h)
        setMeasuredDimension(width, height)
        val innerW = width - paddingLeft - paddingRight
        val innerH = height - paddingTop - paddingBottom
        stacked = WindowShape.stacked(context)
        val nav = getChildAt(0) as NavBarView
        val roomy = !stacked && WindowShape.width(context) >= 900
        navSize = dp(nav.strip + if (stacked) 62 else if (roomy) 88 else 72)
        nav.arrange(stacked, roomy)
        if (stacked) {
            nav.measure(exactly(innerW), exactly(navSize))
            getChildAt(1).measure(exactly(innerW), exactly(innerH - navSize))
        } else {
            nav.measure(exactly(navSize), exactly(innerH))
            getChildAt(1).measure(exactly(innerW - navSize), exactly(innerH))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val nav = getChildAt(0)
        val body = getChildAt(1)
        val x = paddingLeft
        val y = paddingTop
        if (stacked) {
            body.layout(x, y, x + body.measuredWidth, y + body.measuredHeight)
            nav.layout(x, y + body.measuredHeight, x + nav.measuredWidth, y + body.measuredHeight + nav.measuredHeight)
        } else {
            nav.layout(x, y, x + nav.measuredWidth, y + nav.measuredHeight)
            body.layout(x + nav.measuredWidth, y, x + nav.measuredWidth + body.measuredWidth, y + body.measuredHeight)
        }
    }
}

/** 카드 오른쪽 위 구석에 테마 장식을 매단다(그림만, 누를 수 없음). */
fun View.hangCorner(pic: Pic) {
    val art = Art.get(context, pic)
    val d = object : android.graphics.drawable.Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = 0xFFD9B45A.toInt(); strokeWidth = resources.displayMetrics.density }
        override fun draw(canvas: Canvas) {
            val h = dp(36).toFloat(); val w = h * art.width / art.height
            val x = width - dp(34) - w; val top = dp(8).toFloat()
            canvas.drawLine(x + w / 2, 0f, x + w / 2, top + dp(2), paint)
            canvas.drawBitmap(art, null, RectF(x, top, x + w, top + h), paint)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: android.graphics.ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }
    overlay.add(d)
    addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ -> d.setBounds(0, 0, r - l, b - t) }
}

/** 홈·검색·녹음함·설정 메뉴. 놓이는 방향은 [NavShell] 이 정한다. */
class NavBarView @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : LinearLayout(c, a) {
    private var stacked: Boolean? = null
    private var roomy = false
    private val decor = Season.current(c).decor
    val strip = if (decor != null) STRIP else 0
    private val cord = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = 0xFFD9B45A.toInt() }

    init {
        setWillNotDraw(false)
        gravity = Gravity.CENTER
        setBackgroundColor(c.themeColor(R.attr.nav_bg))
    }

    fun arrange(stacked: Boolean, roomy: Boolean) {
        if (this.stacked == stacked && this.roomy == roomy) return
        this.stacked = stacked
        this.roomy = roomy
        orientation = if (stacked) HORIZONTAL else VERTICAL
        val side = if (stacked) 0 else dp(8)
        val edge = dp(strip)
        setPadding(side, if (stacked) edge else 0, if (stacked) 0 else side + edge, 0)
        for (v in children) {
            v.layoutParams = if (stacked) LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            else LayoutParams(LayoutParams.MATCH_PARENT, dp(76)).apply { topMargin = dp(3); bottomMargin = dp(3) }
            v as MaterialButton
            v.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (roomy) 16f else 13f)
            v.iconSize = dp(if (roomy) 32 else 25)
        }
    }

    /** 테마 장식 — 본문과 맞닿은 가장자리에 가지를 두르고, 왼쪽 메뉴면 위 빈자리에 방울을 매달고 아래 빈자리에 장식을 놓는다. */
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = decor ?: return
        val thick = dp(STRIP).toFloat()
        if (stacked != false) { d.strip.draw(context, canvas, width.toFloat(), thick); return }
        canvas.save()
        canvas.translate(width.toFloat(), 0f); canvas.rotate(90f)
        d.strip.draw(context, canvas, height.toFloat(), thick)
        canvas.restore()
        d.corner?.let { pic ->
            // 메뉴 아래 빈자리가 넉넉할 때만 놓는다.
            val space = height - (children.lastOrNull { it.visibility != GONE }?.bottom ?: 0) - dp(20)
            val art = Art.get(context, pic)
            val h = minOf(space, dp(96), (width - dp(STRIP + 12)) * art.height / art.width)
            if (space >= dp(40)) {
                val w = h.toFloat() * art.width / art.height
                val cx = (width - dp(STRIP)) / 2f
                canvas.drawBitmap(art, null, RectF(cx - w / 2, (height - dp(8) - h).toFloat(), cx + w / 2, (height - dp(8)).toFloat()), cord)
            }
        }
        val room = if (childCount > 0) getChildAt(0).top else 0
        if (d.hanging.isEmpty() || room < dp(96)) return
        val area = width - dp(18)
        d.hanging.forEachIndexed { i, pic ->
            val art = Art.get(context, pic)
            val w = dp(20).toFloat(); val h = w * art.height / art.width
            val cx = dp(2) + area * (2 * i + 1) / (2f * d.hanging.size)
            val bottom = (room - dp(10)).coerceAtMost(dp(130)) * floatArrayOf(0.66f, 1f, 0.8f)[i % 3]
            cord.strokeWidth = resources.displayMetrics.density
            canvas.drawLine(cx, 0f, cx, bottom - h + dp(2), cord)
            canvas.drawBitmap(art, null, RectF(cx - w / 2, bottom - h, cx + w / 2, bottom), cord)
        }
    }

    fun select(id: Int) {
        for (v in children) {
            val b = v as MaterialButton
            val on = b.id == id
            val color = ColorStateList.valueOf(context.themeColor(if (on) R.attr.tj_gold else R.attr.tj_text_secondary))
            b.setTextColor(color)
            b.iconTint = color
            b.backgroundTintList = ColorStateList.valueOf(if (on) context.themeColor(R.attr.nav_selected) else Color.TRANSPARENT)
        }
    }
}

/**
 * 보이는 자식만 같은 폭으로 [columns] 칸씩 채우는 격자. 마지막 줄이 덜 차면 그 줄 안에서 폭을 나눠 채운다.
 * tag 가 "wide" 인 자식은 [wideRow] 일 때 한 줄을 혼자 쓴다.
 */
class TileGrid @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : ViewGroup(c, a) {
    var columns = 2
        set(v) { if (field != v) { field = v; requestLayout() } }
    var wideRow = true
        set(v) { if (field != v) { field = v; requestLayout() } }
    var rowHeight = 0
        set(v) { if (field != v) { field = v; requestLayout() } }
    private val gap: Int
    private val maxWidth: Int

    init {
        val t = c.obtainStyledAttributes(a, R.styleable.TileGrid)
        columns = t.getInt(R.styleable.TileGrid_tileColumns, 2)
        rowHeight = t.getDimensionPixelSize(R.styleable.TileGrid_tileHeight, dp(52))
        gap = t.getDimensionPixelSize(R.styleable.TileGrid_tileGap, dp(8))
        maxWidth = t.getDimensionPixelSize(R.styleable.TileGrid_maxWidth, Int.MAX_VALUE)
        t.recycle()
    }

    /** 글꼴을 크게 쓰거나 칸이 좁아도 글자가 잘리지 않게, 칸 안의 단추 글자는 들어갈 만큼 줄인다. */
    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        fun fit(v: View) {
            if (v is Button) TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(v, dp(9), v.textSize.toInt(), 1, TypedValue.COMPLEX_UNIT_PX)
            else if (v is ViewGroup) for (c in v.children) fit(c)
        }
        fit(child)
    }

    private fun rows(): List<List<View>> {
        val out = ArrayList<List<View>>()
        var row = ArrayList<View>()
        fun flush() { if (row.isNotEmpty()) { out += row; row = ArrayList() } }
        for (v in children) {
            if (v.visibility == GONE) continue
            if (wideRow && v.tag == "wide") { flush(); out += listOf(v); continue }
            row += v
            if (row.size == columns) flush()
        }
        flush()
        return out
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = minOf(MeasureSpec.getSize(w), maxWidth)
        val inner = width - paddingLeft - paddingRight
        val rows = rows()
        for (row in rows) {
            val cell = (inner - gap * (row.size - 1)) / row.size
            row.forEach { it.measure(exactly(cell), exactly(rowHeight)) }
        }
        val height = paddingTop + paddingBottom + rows.size * rowHeight + (rows.size - 1).coerceAtLeast(0) * gap
        setMeasuredDimension(width, resolveSize(height, h))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var y = paddingTop
        for (row in rows()) {
            var x = paddingLeft
            for (v in row) {
                v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
                x += v.measuredWidth + gap
            }
            y += rowHeight + gap
        }
    }
}

/**
 * 재생 화면: 다음곡 배너 · 영상 · 조작 패널. 넓으면 패널을 영상 오른쪽에, 아니면 영상 아래에 둔다.
 * 패널이 숨으면(GONE) 영상이 그 자리까지 채운다.
 */
class PlayerShell @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : ViewGroup(c, a) {
    var panelOnSide = false
        private set

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val height = MeasureSpec.getSize(h)
        setMeasuredDimension(width, height)
        val (banner, video, panel) = Triple(getChildAt(0), getChildAt(1), getChildAt(2))
        val innerW = width - paddingLeft - paddingRight
        val innerH = height - paddingTop - paddingBottom
        val stacked = WindowShape.stacked(context)
        panelOnSide = WindowShape.wide(context)
        arrangePanel(stacked)

        val shown = panel.visibility != GONE
        val sideW = if (shown && panelOnSide) dp(290) else 0
        if (sideW > 0) panel.measure(exactly(sideW), exactly(innerH))
        val videoW = innerW - sideW
        var bannerH = 0
        if (banner.visibility != GONE) {
            banner.measure(exactly(videoW), MeasureSpec.makeMeasureSpec(innerH, MeasureSpec.AT_MOST))
            bannerH = banner.measuredHeight
        }
        val rest = innerH - bannerH
        var videoH = rest
        if (shown && !panelOnSide) {
            if (stacked) {
                videoH = minOf(innerW * 9 / 16, rest * 45 / 100)
                panel.measure(exactly(innerW), exactly(rest - videoH))
            } else {
                panel.measure(exactly(innerW), MeasureSpec.makeMeasureSpec(rest * 45 / 100, MeasureSpec.AT_MOST))
                videoH = rest - panel.measuredHeight
            }
        }
        video.measure(exactly(videoW), exactly(videoH))
    }

    private fun arrangePanel(stacked: Boolean) {
        val tune = findViewById<TileGrid>(R.id.embed_tune_row)
        val buttons = findViewById<TileGrid>(R.id.embed_buttons)
        val roomy = stacked && !WindowShape.narrow(context)
        tune.columns = if (panelOnSide) 1 else if (stacked) 2 else 3
        tune.rowHeight = dp(if (panelOnSide) 60 else if (roomy) 72 else 52)
        buttons.columns = if (panelOnSide) 2 else if (stacked) 3 else 6
        buttons.rowHeight = dp(if (panelOnSide) 58 else if (roomy) 76 else 52)
        buttons.wideRow = panelOnSide || stacked
        // 폭이 좁으면 제목과 상태를 두 줄로 나눈다. 옆 패널은 런처의 창 단추가 덮는 맨 위도 비운다.
        val title = findViewById<LinearLayout>(R.id.embed_title_row)
        title.setPadding(0, if (panelOnSide) dp(38) else 0, 0, 0)
        val twoLines = panelOnSide || WindowShape.narrow(context)
        val lines = if (panelOnSide) 2 else 1
        (title.getChildAt(0) as TextView).let { if (it.maxLines != lines) it.maxLines = lines }
        val dir = if (twoLines) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (title.orientation != dir) {
            title.orientation = dir
            title.gravity = if (twoLines) Gravity.START else Gravity.CENTER_VERTICAL
            val wrap = LayoutParams.WRAP_CONTENT
            title.getChildAt(0).layoutParams = if (twoLines) LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, wrap) else LinearLayout.LayoutParams(0, wrap, 1f)
            title.getChildAt(1).layoutParams = LinearLayout.LayoutParams(wrap, wrap).apply { marginStart = if (twoLines) 0 else dp(8) }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val (banner, video, panel) = Triple(getChildAt(0), getChildAt(1), getChildAt(2))
        val x = paddingLeft
        var y = paddingTop
        if (banner.visibility != GONE) {
            banner.layout(x, y, x + banner.measuredWidth, y + banner.measuredHeight)
            y += banner.measuredHeight
        }
        video.layout(x, y, x + video.measuredWidth, y + video.measuredHeight)
        if (panel.visibility == GONE) return
        if (panelOnSide) panel.layout(x + video.measuredWidth, paddingTop, x + video.measuredWidth + panel.measuredWidth, paddingTop + panel.measuredHeight)
        else panel.layout(x, y + video.measuredHeight, x + panel.measuredWidth, y + video.measuredHeight + panel.measuredHeight)
    }
}
