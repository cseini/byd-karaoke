// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.media

import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.session.MediaSessionCompat
import androidx.media.MediaBrowserServiceCompat
import com.cseini.byd.karaoke.data.RecordingStore

/**
 * 차량 런처(Kinex 등)의 미디어 위젯에 노래방 앱을 "미디어 앱"으로 노출하기 위한
 * 레거시 MediaBrowserServiceCompat. 구형 런처가 스캔하는 android.media.browse.MediaBrowserService
 * 표준을 그대로 구현한다. 브라우징 트리로 최근 부른 곡을 보여준다.
 */
class KaraokeMediaService : MediaBrowserServiceCompat() {

    private lateinit var session: MediaSessionCompat

    override fun onCreate() {
        super.onCreate()
        android.util.Log.d("NOTICE", com.cseini.byd.karaoke.Notice.TEXT)
        session = MediaSessionCompat(this, "Karaoke").apply {
            setFlags(MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS)
            isActive = true
        }
        sessionToken = session.sessionToken
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot =
        BrowserRoot(ROOT_ID, null)

    override fun onLoadChildren(parentId: String, result: Result<List<MediaBrowserCompat.MediaItem>>) {
        val items = RecordingStore(this).all().map { rec ->
            val desc = MediaDescriptionCompat.Builder()
                .setMediaId(rec.videoId)
                .setTitle(rec.title)
                .setSubtitle(if (rec.score >= 0) "${rec.score}점" else null)
                .build()
            MediaBrowserCompat.MediaItem(desc, MediaBrowserCompat.MediaItem.FLAG_PLAYABLE)
        }
        result.sendResult(items)
    }

    override fun onDestroy() {
        session.release()
        super.onDestroy()
    }

    companion object {
        private const val ROOT_ID = "root"
    }
}
