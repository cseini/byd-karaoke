package com.cseini.byd.karaoke

import com.cseini.byd.karaoke.player.YouTubeDownloader
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.schabi.newpipe.extractor.ServiceList

/** 아동용 영상 추출 확인 — 유튜브가 일반 영상과 다른 접속 방식을 요구한다. 네트워크가 필요해 RUN_YT_SMOKE=1 일 때만. */
class YoutubeKidsTest {

    @Test
    fun canExtractKidsVideo() {
        assumeTrue(System.getenv("RUN_YT_SMOKE") == "1")
        YouTubeDownloader.ensureInit()
        val ex = ServiceList.YouTube.getStreamExtractor("https://www.youtube.com/watch?v=noOXLAGsAqo")
        ex.fetchPage()
        val audio = ex.audioStreams.size
        val video = ex.videoStreams.size + ex.videoOnlyStreams.size
        println("SMOKE 아동용: audio=$audio video=$video title=${ex.name}")
        assertTrue("아동용 영상 추출 실패", audio > 0 && video > 0)
    }
}
