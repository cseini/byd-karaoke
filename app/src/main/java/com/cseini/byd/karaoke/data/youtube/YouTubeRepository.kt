// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.data.youtube

import com.cseini.byd.karaoke.data.QueueItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * YouTube 검색 저장소. 동일 검색어 5분 캐시로 quota(검색 100회/일) 절약.
 * "노래방" 접두어로 반주 위주 검색 — 스트림 재생이라 브랜드(금영/태진 등) 제한 없이 다 노출.
 */
class YouTubeRepository(private val api: YouTubeApi = YouTubeApi.create()) {

    sealed class Result {
        data class Ok(val items: List<QueueItem>) : Result()
        data class Error(val message: String) : Result()
    }

    /** 공백·기호 제거 후 소문자화 — 오타·띄어쓰기 차이를 흡수하고 비교하기 위함. */
    private fun normalize(s: String): String = s.lowercase().replace(Regex("[^a-z0-9가-힣]"), "")

    private fun levenshtein(a: String, b: String): Int {
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) dp[i][0] = i
        for (j in 0..b.length) dp[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[i][j] = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
            }
        }
        return dp[a.length][b.length]
    }

    private data class Cached(val at: Long, val items: List<QueueItem>)
    private val cache = ConcurrentHashMap<String, Cached>()
    private val ttlMs = 5 * 60 * 1000L

    /** 원 쿼리(오타 포함 가능)와 결과 제목의 유사도로 오타 허용 정렬. */
    private fun sortBySimilarity(items: List<QueueItem>, query: String): List<QueueItem> {
        val nq = normalize(query)
        // sortedBy 는 비교할 때마다 선택자를 다시 부르므로 거리를 미리 한 번씩만 구해 짝지어 정렬한다.
        return items.map { it to levenshtein(normalize(it.title), nq) }
            .sortedBy { it.second }
            .map { it.first }
    }

    private suspend fun rawSearch(query: String, apiKey: String, keyless: Boolean): List<QueueItem> =
        if (keyless) {
            YouTubeScraper.search(query)
        } else {
            api.search(query = query, apiKey = apiKey).items.mapNotNull {
                val vid = it.id?.videoId ?: return@mapNotNull null
                QueueItem(
                    videoId = vid,
                    title = it.snippet?.title ?: "(제목 없음)",
                    channel = it.snippet?.channelTitle ?: "",
                )
            }
        }

    /** keyless=true 면 API 키 없이 검색 결과 페이지를 파싱한다. */
    // 노래방 결과 필터용 — 공식/가사 채널명 키워드 + 제목 키워드. 아마추어 커버를 걸러낸다.
    private val karaokeChannels = listOf("TJ", "태진", "금영", "KY", "KUMYOUNG", "슬랴", "Charreve", "웅키")
    private val karaokeTitleWords = listOf("가사", "lyrics")

    private fun keepKaraoke(item: QueueItem): Boolean {
        val t = item.title.lowercase()
        if (karaokeTitleWords.any { t.contains(it) }) return true
        return karaokeChannels.any { item.channel.contains(it, ignoreCase = true) }
    }

    suspend fun search(rawQuery: String, apiKey: String, nowMs: Long, keyless: Boolean, general: Boolean = false): Result {
        val q = rawQuery.trim()
        if (q.isEmpty()) return Result.Error("검색어를 입력하세요")
        if (!keyless && apiKey.isBlank())
            return Result.Error("API 키가 없습니다 — [설정]에서 키를 넣거나 '키 없이 검색'을 켜세요")

        val cacheKey = "${if (keyless) "k" else "a"}:${if (general) "g" else "n"}:${normalize(q)}"
        cache[cacheKey]?.let { if (nowMs - it.at < ttlMs) return Result.Ok(it.items) }

        // 일반 유튜브 검색 모드면 '노래방' 접미어를 붙이지 않고 그대로 검색한다.
        val effective = if (general || q.contains("노래방") || q.contains("karaoke", ignoreCase = true)) q else "$q 노래방"

        return withContext(Dispatchers.IO) {
            try {
                val primary = rawSearch(effective, apiKey, keyless)

                // 결과가 적으면(오타 등) 원 검색어로 한 번 더 찾아 유사도순으로 보충한다.(일반 모드는 보충 없이 그대로)
                val merged = if (general || primary.size >= 5) {
                    primary
                } else {
                    val fallback = runCatching { rawSearch(q, apiKey, keyless) }.getOrDefault(emptyList())
                        .filterNot { fb -> primary.any { it.videoId == fb.videoId } }
                    primary + sortBySimilarity(fallback, q)
                }

                // 노래방 모드(일반영상 아님)면 무조건 필터: 공식(TJ/금영)·가사 채널·제목에 가사/lyrics 인 것만.
                // 다 걸러지면 원본(빈 결과 방지).
                val filtered = if (!general) {
                    val f = merged.filter { keepKaraoke(it) }
                    f.ifEmpty { merged }
                } else merged

                if (filtered.isEmpty()) {
                    Result.Error(if (general) "검색 결과가 없어요 — 다른 검색어로 시도해보세요" else "반주를 찾지 못했습니다 — 곡명이나 가수명을 바꿔보세요")
                } else {
                    cache[cacheKey] = Cached(nowMs, filtered)
                    Result.Ok(filtered)
                }
            } catch (e: retrofit2.HttpException) {
                val code = e.code()
                val hint = when (code) {
                    403 -> "403 — API 키 권한 또는 할당량 초과일 수 있습니다"
                    400 -> "400 — API 키가 올바른지 확인하세요"
                    else -> "$code"
                }
                Result.Error("검색 실패: $hint")
            } catch (e: Exception) {
                Result.Error("검색 실패: ${e.message ?: "네트워크 오류"}")
            }
        }
    }
}
