// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.data.youtube

import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query

// ── YouTube Data API v3 search.list 응답 모델(필요 필드만) ──
data class SearchResponse(val items: List<SearchItem> = emptyList())
data class SearchItem(val id: ItemId?, val snippet: Snippet?)
data class ItemId(val videoId: String?)
data class Snippet(val title: String?, val channelTitle: String?)

interface YouTubeApi {
    @GET("youtube/v3/search")
    suspend fun search(
        @Query("q") query: String,
        @Query("key") apiKey: String,
        @Query("part") part: String = "snippet",
        @Query("type") type: String = "video",
        @Query("videoEmbeddable") embeddable: String = "true",
        @Query("maxResults") maxResults: Int = 20,
        @Query("regionCode") regionCode: String = "KR",
    ): SearchResponse

    companion object {
        fun create(): YouTubeApi = Retrofit.Builder()
            .baseUrl("https://www.googleapis.com/")
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(YouTubeApi::class.java)
    }
}
