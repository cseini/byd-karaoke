// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.cseini.byd.karaoke.ui.WindowShape
import com.cseini.byd.karaoke.data.RecordingItem
import com.cseini.byd.karaoke.data.RecordingStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 녹음함 화면(임베드 오버레이): 다시 듣기 / 공유 / 삭제. */
class RecordingsScreen(private val root: View, private val host: ScreenHost) {

    private val ctx = root.context
    private val activity = ctx as AppCompatActivity
    private val store = RecordingStore(ctx)
    private val empty: TextView = root.findViewById(R.id.empty)
    private val deleteSelectedBtn: Button = root.findViewById(R.id.btn_delete_selected)
    private val selectAllBtn: Button = root.findViewById(R.id.btn_select_all)
    private val adapter = RecordingAdapter(
        onPlay = { host.onReplayRecording(it) },
        onShare = { shareRecording(it) },
        onDelete = { confirmDelete(it) },
        onSelectionChanged = { updateSelectionBar(it) },
    )

    init {
        root.findViewById<Button>(R.id.btn_back).setOnClickListener { host.onScreenBack() }
        selectAllBtn.setOnClickListener { adapter.toggleSelectAll() }
        deleteSelectedBtn.setOnClickListener { confirmDeleteSelected() }
        root.findViewById<RecyclerView>(R.id.recordings).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = this@RecordingsScreen.adapter
        }
        NavBar.wireEmbedded(root, "recordings") { host.onNavigate(it) }
    }

    fun refresh() {
        // store.reload() 는 저장된 녹음 개수만큼 File.exists() 를 하나씩 확인한다 — SD카드가
        // 블랙박스에 점유돼 있으면 특히 느려서, 메인 스레드에서 그대로 부르면 녹음함을 열 때마다
        // 화면이 멈춘 듯 보였다. 먼저 캐시된 목록을 보여주고 확인은 백그라운드에서.
        adapter.submit(store.all())
        updateSelectionBar(0)
        empty.visibility = if (store.all().isEmpty()) View.VISIBLE else View.GONE
        activity.lifecycleScope.launch {
            withContext(Dispatchers.IO) { store.reload() }
            val items = store.all()
            adapter.submit(items)   // 선택 상태 초기화 포함
            updateSelectionBar(0)
            empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    /** 창 크기가 바뀌었다 — 줄 모양을 다시 잡는다. */
    fun arrange() = adapter.notifyDataSetChanged()

    /** 화면을 떠날 때 공유 서버를 반드시 정리(임베드는 onDestroy 가 안 오므로 명시 호출). */
    fun destroy() {
        stopShareServer()
    }

    private fun updateSelectionBar(count: Int) {
        deleteSelectedBtn.isEnabled = count > 0
        deleteSelectedBtn.text = if (count > 0) "선택 삭제 ($count)" else "선택 삭제"
        val total = adapter.itemCount
        selectAllBtn.text = if (count > 0 && count == total) "전체 해제" else "전체 선택"
    }

    private fun confirmDeleteSelected() {
        val sel = adapter.selectedItems()
        if (sel.isEmpty()) return
        AlertDialog.Builder(ctx)
            .setTitle("녹음 삭제")
            .setMessage("선택한 ${sel.size}개 녹음을 삭제할까요?")
            .setPositiveButton("삭제") { _, _ -> store.removeItems(sel); refresh() }
            .setNegativeButton("취소", null)
            .show()
    }

    private var shareServer: com.cseini.byd.karaoke.share.FileShareServer? = null

    /** 차량엔 공유 앱이 없으므로, 앱이 HTTP 서버를 띄우고 QR(로컬 URL)로 휴대폰이 직접 받게 한다. */
    private fun shareRecording(item: RecordingItem) {
        val src = java.io.File(item.path)
        if (!src.exists()) {
            android.widget.Toast.makeText(ctx, "파일이 없습니다", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val ip = com.cseini.byd.karaoke.share.localIpAddress(ctx)
        if (ip == null) {
            android.widget.Toast.makeText(
                ctx, "네트워크에 연결돼 있지 않습니다. 차량 핫스팟을 켜거나 WiFi에 연결하세요.",
                android.widget.Toast.LENGTH_LONG
            ).show()
            return
        }
        stopShareServer()
        try {
            val server = com.cseini.byd.karaoke.share.FileShareServer(src)
            server.start(fi.iki.elonen.NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            shareServer = server
            val baseUrl = "http://${com.cseini.byd.karaoke.share.hostForUrl(ip)}:${server.listeningPort}/"
            val url = server.getPublicUrl(baseUrl)
            showShareDialog(url)
        } catch (e: Exception) {
            android.widget.Toast.makeText(ctx, "공유 서버 시작 실패: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun showShareDialog(url: String) {
        val view = LayoutInflater.from(ctx).inflate(R.layout.dialog_share, null)
        // 주소를 눌러 다른 후보 IP로 전환 가능(유닛마다 인터페이스가 달라 자동 선택이 틀릴 수 있음).
        // 토큰이 있으면 각 후보 IP와 함께 전달 (다운로드는 토큰으로만 가능)
        val tokenParam = if (url.contains("?")) "?" + url.substringAfter("?") else ""
        com.cseini.byd.karaoke.share.QrSwitcher.bind(
            view.findViewById(R.id.share_qr),
            view.findViewById(R.id.share_url),
            view.findViewById(R.id.share_hint),
            com.cseini.byd.karaoke.share.QrSwitcher.portOf(url, 8088),
            tokenParam,
        )
        AlertDialog.Builder(ctx)
            .setView(view)
            .setPositiveButton("닫기", null)
            .setOnDismissListener { stopShareServer() }   // 다이얼로그 닫으면 서버 종료
            .show()
    }

    private fun stopShareServer() {
        shareServer?.let { runCatching { it.stop() } }
        shareServer = null
    }

    private fun confirmDelete(item: RecordingItem) {
        AlertDialog.Builder(ctx)
            .setTitle("녹음 삭제")
            .setMessage("'${item.title}' 녹음을 삭제할까요?")
            .setPositiveButton("삭제") { _, _ -> store.remove(item); refresh() }
            .setNegativeButton("취소", null)
            .show()
    }
}

private class RecordingAdapter(
    val onPlay: (RecordingItem) -> Unit,
    val onShare: (RecordingItem) -> Unit,
    val onDelete: (RecordingItem) -> Unit,
    val onSelectionChanged: (Int) -> Unit,
) : RecyclerView.Adapter<RecordingAdapter.VH>() {

    private val items = ArrayList<RecordingItem>()
    private val selected = HashSet<String>()   // 선택된 항목 path 집합
    private val dateFmt = SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA)

    fun submit(list: List<RecordingItem>) {
        items.clear()
        items.addAll(list)
        selected.clear()
        notifyDataSetChanged()
    }

    fun selectedItems(): List<RecordingItem> = items.filter { it.path in selected }

    /** 전부 선택 ↔ 전부 해제 토글. */
    fun toggleSelectAll() {
        if (selected.size == items.size) selected.clear()
        else { selected.clear(); items.forEach { selected.add(it.path) } }
        notifyDataSetChanged()
        onSelectionChanged(selected.size)
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val check: CheckBox = v.findViewById(R.id.rec_check)
        val title: TextView = v.findViewById(R.id.rec_title)
        val sub: TextView = v.findViewById(R.id.rec_sub)
        val play: Button = v.findViewById(R.id.btn_play)
        val share: Button = v.findViewById(R.id.btn_share)
        val delete: Button = v.findViewById(R.id.btn_delete)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_recording, parent, false))

    override fun getItemCount() = items.size

    /** 좁은 창에서는 단추 세 개를 아랫줄로 내려 제목이 보이게 한다. */
    private fun arrange(row: LinearLayout) {
        val narrow = WindowShape.narrow(row.context)
        val dp = row.resources.displayMetrics.density
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        row.orientation = if (narrow) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        row.findViewById<View>(R.id.rec_info).layoutParams =
            if (narrow) LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, wrap) else LinearLayout.LayoutParams(0, wrap, 1f)
        row.findViewById<View>(R.id.rec_buttons).layoutParams =
            if (narrow) LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, wrap).apply { topMargin = (8 * dp).toInt() }
            else LinearLayout.LayoutParams((264 * dp).toInt(), wrap)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        arrange(holder.itemView as LinearLayout)
        val item = items[position]
        holder.title.text = item.title
        val scoreText = if (item.score >= 0) "🎯 ${item.score}점" else "채점 없음"
        holder.sub.text = "$scoreText · ${dateFmt.format(Date(item.at))}"
        // 재활용 시 리스너가 남아 잘못 토글되지 않도록 먼저 해제하고 상태만 반영
        holder.check.setOnCheckedChangeListener(null)
        holder.check.isChecked = item.path in selected
        holder.check.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) selected.add(item.path) else selected.remove(item.path)
            onSelectionChanged(selected.size)
        }
        holder.play.setOnClickListener { onPlay(item) }
        holder.share.setOnClickListener { onShare(item) }
        holder.delete.setOnClickListener { onDelete(item) }
        holder.itemView.setOnClickListener { onPlay(item) }
    }
}
