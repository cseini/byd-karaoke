// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke

import com.cseini.byd.karaoke.ui.themeColor
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Filter
import android.widget.LinearLayout
import android.widget.TextView
import com.cseini.byd.karaoke.data.SearchHistoryStore

/**
 * 검색창 최근 검색어 드롭다운 — 줄마다 ↖(검색창에 불러와 수정) + ✕(개별 삭제), 맨 아래 "모두 지우기".
 * 목록은 앱이 직접 채우므로 필터는 아무것도 거르지 않는다(기본 필터는 따로 복사본을 들고 있어 새 목록이 안 보인다).
 */
class SearchHistoryAdapter(private val ctx: Context) :
    ArrayAdapter<String>(ctx, android.R.layout.simple_dropdown_item_1line) {

    companion object { const val CLEAR_ALL = "\u0000CLEAR_ALL" }

    /** ↖ — 검색창에 글자만 채운다. */
    var onFill: ((String) -> Unit)? = null

    private val passthrough = object : Filter() {
        override fun performFiltering(constraint: CharSequence?): FilterResults =
            FilterResults().apply { count = this@SearchHistoryAdapter.count }

        override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
            notifyDataSetChanged()
        }
    }

    override fun getFilter(): Filter = passthrough

    fun replace(items: List<String>) {
        setNotifyOnChange(false)
        clear()
        addAll(items.filter { it.isNotBlank() })
        if (items.isNotEmpty()) add(CLEAR_ALL)
        notifyDataSetChanged()
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val item = getItem(position) ?: return View(ctx)
        val d = ctx.resources.displayMetrics.density
        fun pad(v: View, h: Int, vv: Int) = v.setPadding((h * d).toInt(), (vv * d).toInt(), (h * d).toInt(), (vv * d).toInt())
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * d).toInt(), 0, 0, 0)
            minimumHeight = (48 * d).toInt()
        }
        val tv = TextView(ctx).apply {
            text = if (item == CLEAR_ALL) "최근 검색어 모두 지우기" else item
            textSize = 16f
            setTextColor(ctx.themeColor(if (item == CLEAR_ALL) R.attr.tj_text_hint else R.attr.tj_text_primary))
        }
        row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (item != CLEAR_ALL) {
            row.addView(TextView(ctx).apply {
                text = "↖"; textSize = 18f; setTextColor(ctx.themeColor(R.attr.tj_text_secondary))
                gravity = Gravity.CENTER; pad(this, 14, 10)
                setOnClickListener { onFill?.invoke(item) }
            })
            row.addView(TextView(ctx).apply {
                text = "✕"; textSize = 16f; setTextColor(ctx.themeColor(R.attr.tj_text_hint))
                gravity = Gravity.CENTER; pad(this, 14, 10)
                setOnClickListener {
                    SearchHistoryStore.remove(ctx, item)
                    replace(SearchHistoryStore.recent(ctx))
                }
            })
        }
        return row
    }
}
