// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/** 최근 검색어 — SharedPreferences(최대 20, 최신 앞). */
object SearchHistoryStore {
    private const val PREF = "karaoke_search_history"
    private const val KEY = "recent"
    private const val MAX = 20
    private val gson = Gson()
    private val type = object : TypeToken<List<String>>() {}.type

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun recent(ctx: Context): List<String> =
        runCatching { gson.fromJson<List<String>>(prefs(ctx).getString(KEY, null), type) }.getOrNull() ?: emptyList()

    fun add(ctx: Context, q: String) {
        val query = q.trim()
        if (query.isEmpty()) return
        val list = recent(ctx).toMutableList()
        list.removeAll { it.equals(query, ignoreCase = true) }
        list.add(0, query)
        while (list.size > MAX) list.removeAt(list.size - 1)
        prefs(ctx).edit().putString(KEY, gson.toJson(list)).apply()
    }

    fun remove(ctx: Context, q: String) {
        val list = recent(ctx).filterNot { it.equals(q, ignoreCase = true) }
        prefs(ctx).edit().putString(KEY, gson.toJson(list)).apply()
    }

    fun clear(ctx: Context) { prefs(ctx).edit().remove(KEY).apply() }
}
