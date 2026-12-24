// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.cseini.byd.karaoke.data.PlayHistoryItem

/** 최근 부른 노래 앨범 카드(썸네일·곡명·가수·점수·날짜). 누르면 바로 부르기. */
class HistoryAdapter(
    val onPlay: (PlayHistoryItem) -> Unit,
    val onScore: (PlayHistoryItem) -> Unit,
    val onDelete: ((PlayHistoryItem) -> Unit)? = null,   // 길게 누르면 삭제(있을 때만)
    private val ranked: Boolean = false,   // true=순위·제목·점수 한 줄(랭킹)
) : RecyclerView.Adapter<HistoryAdapter.VH>() {

    private val items = ArrayList<PlayHistoryItem>()

    /** 카드 그림 높이(px) — 칸 수에 맞춰 16:9 로 계산해 넣는다. */
    var thumbHeight: Int = 0

    /** 계절 테마의 썸네일 테두리(없으면 null). */
    private var frame: com.cseini.byd.karaoke.ui.CardFrame? = null

    override fun onAttachedToRecyclerView(rv: RecyclerView) {
        frame = com.cseini.byd.karaoke.ui.Season.current(rv.context).decor?.frame
    }

    fun submit(list: List<PlayHistoryItem>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView? = v.findViewById(R.id.tile_thumb)
        val score: TextView = v.findViewById(R.id.tile_score)
        val rank: TextView? = v.findViewById(R.id.row_rank)
        val title: TextView? = v.findViewById(R.id.row_title)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(if (ranked) R.layout.item_ranking_row else R.layout.item_history_tile, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.thumb?.load("https://img.youtube.com/vi/${item.videoId}/mqdefault.jpg")
        holder.rank?.text = "${position + 1}"
        holder.title?.text = item.title
        if (item.score >= 0) {
            holder.score.visibility = View.VISIBLE
            holder.score.text = if (ranked) "${item.score}점" else "👍 ${item.score}점"
            holder.score.setOnClickListener { onScore(item) }
        } else {
            holder.score.visibility = View.GONE
        }
        holder.itemView.setOnClickListener { onPlay(item) }
        holder.itemView.setOnLongClickListener { onDelete?.invoke(item); onDelete != null }
        holder.thumb?.let { t -> t.layoutParams = t.layoutParams.apply { height = thumbHeight } }
        if (!ranked) frame?.let { f ->
            holder.itemView.foreground = f.drawable(holder.itemView.context, position)
            // 테두리 장식이 썸네일 속 제목을 가리지 않게 그림을 안쪽으로 들인다.
            val pad = thumbHeight / 12
            holder.thumb?.setPadding(pad, pad, pad, pad)
            (holder.score.layoutParams as ViewGroup.MarginLayoutParams).setMargins(pad * 3 / 2, pad * 3 / 2, 0, 0)
        }
    }
}
