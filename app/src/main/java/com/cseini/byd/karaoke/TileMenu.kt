// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import coil.load

/** [picture] 가 있으면 아이콘 대신 그림(앱 안의 그림이나 인터넷 주소)을 보여준다. 그림을 못 읽으면 아이콘으로 돌아간다. */
class Tile(val icon: String, val label: String, val sub: String = "", val picture: String? = null, val onClick: () -> Unit)

/** 고를 동작을 큼직한 네모 단추로 보여준다 — 차 화면에서는 글자 줄 목록이 누르기 어렵다. */
fun tileMenu(ctx: Context, title: CharSequence, tiles: List<Tile>, negative: String? = null, onCancel: (() -> Unit)? = null) {
    val builder = AlertDialog.Builder(ctx).setTitle(title)
    val themed = builder.context
    val d = themed.resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val ink = TypedValue().let { v ->
        themed.theme.resolveAttribute(android.R.attr.textColorPrimary, v, true)
        if (v.resourceId != 0) themed.getColor(v.resourceId) else v.data
    } and 0x00FFFFFF
    val gap = dp(12)
    // 화면 분할로 좁아진 창에서도 잘리지 않게, 지금 창 너비에 맞춰 열 수와 단추 크기를 정한다.
    val room = dp(themed.resources.configuration.screenWidthDp - 96)
    val fit = ((room + gap) / (dp(120) + gap)).coerceIn(2, 4)
    var cols = if (tiles.size <= 4) tiles.size else (tiles.size + 1) / 2
    cols = minOf(cols, fit)
    if (tiles.size == 4 && cols == 3) cols = 2
    cols = cols.coerceAtLeast(1)
    val size = minOf(dp(140), (room - gap * (cols - 1)) / cols)

    var dialog: AlertDialog? = null
    val grid = LinearLayout(themed).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(16), dp(12), dp(16), dp(8))
    }
    tiles.chunked(cols).forEachIndexed { r, rowTiles ->
        val row = LinearLayout(themed).apply { orientation = LinearLayout.HORIZONTAL }
        rowTiles.forEachIndexed { c, tile ->
            val box = LinearLayout(themed).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                val shape = GradientDrawable().apply {
                    cornerRadius = 16 * d
                    setColor(ink or 0x1A000000)
                    setStroke(dp(1), ink or 0x55000000)
                }
                background = RippleDrawable(ColorStateList.valueOf(ink or 0x40000000), shape, null)
                isClickable = true
                isFocusable = true
                setOnClickListener { dialog?.dismiss(); tile.onClick() }
            }
            fun line(text: String, sp: Float, alpha: Int) = TextView(themed).apply {
                this.text = text
                textSize = sp
                gravity = Gravity.CENTER
                setTextColor(ink or (alpha shl 24))
                maxLines = 3
            }
            val icon = if (tile.icon.isNotEmpty()) line(tile.icon, 36f, 0xFF).also { box.addView(it) } else null
            if (tile.picture != null) {
                val w = size - dp(12)
                val image = ImageView(themed).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, 10 * d)
                    }
                    clipToOutline = true
                }
                box.addView(image, 0, LinearLayout.LayoutParams(w, w * 9 / 16).apply { bottomMargin = dp(4) })
                icon?.visibility = View.GONE
                image.load(tile.picture) { listener(onError = { _, _ -> image.visibility = View.GONE; icon?.visibility = View.VISIBLE }) }
            }
            box.addView(line(tile.label, if (tile.icon.isEmpty()) 20f else 15f, 0xFF))
            if (tile.sub.isNotEmpty()) box.addView(line(tile.sub, 11f, 0xB0))
            row.addView(box, LinearLayout.LayoutParams(size, size).apply { if (c > 0) marginStart = gap })
        }
        grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (r > 0) topMargin = gap })
    }
    builder.setView(ScrollView(themed).apply { addView(grid) })
    if (negative != null) builder.setNegativeButton(negative) { _, _ -> onCancel?.invoke() }
    if (onCancel != null) builder.setOnCancelListener { onCancel() }
    dialog = builder.create()
    dialog.show()
    val need = cols * size + gap * (cols - 1) + dp(80)
    dialog.window?.setLayout(maxOf(need, minOf(dp(420), room + dp(48))), ViewGroup.LayoutParams.WRAP_CONTENT)
}
