package com.cseini.byd.karaoke

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 개인정보 없는 답장 창구 — 문의마다 기기가 무작위 비밀값을 만들고 서버에는 해시만 보낸다. 답장은 비밀값을 가진 기기만 받는다.
 * 링크락 앱·서버(zp/reply-thread.js)와 같은 규격: thread_h = sha256("LLTHREAD1|" + 비밀값), 서버 보관 90일, 한 번에 20개까지 조회.
 * 저장 형식: [{"s":비밀값,"ts":최신ms,"msgs":[{"me":true|false,"id":,"b":본문,"ts":ms,"read":}]}]
 */
object Inquiries {
    private const val BASE = "https://byd.cseini.co.kr"
    private const val PREF = "inquiries"
    private const val KEY = "list"
    private const val CAP = 20
    private const val TTL_MS = 90L * 24 * 60 * 60 * 1000

    fun newSecret(): String = hex(ByteArray(32).also { SecureRandom().nextBytes(it) })

    fun threadH(secret: String): String = hex(MessageDigest.getInstance("SHA-256").digest("LLTHREAD1|$secret".toByteArray()))

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun objects(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }

    /** 90일 지난 문의를 뺀 최신순 목록 */
    @Synchronized
    fun all(ctx: Context): List<JSONObject> {
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        val now = System.currentTimeMillis()
        return objects(JSONArray(raw)).filter { now - it.getLong("ts") < TTL_MS }.sortedByDescending { it.getLong("ts") }
    }

    @Synchronized
    private fun save(ctx: Context, list: List<JSONObject>) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY, JSONArray(list.sortedByDescending { it.getLong("ts") }.take(CAP)).toString()).apply()
    }

    @Synchronized
    fun recordSent(ctx: Context, secret: String, body: String) {
        val now = System.currentTimeMillis()
        val list = all(ctx)
        val thread = list.firstOrNull { it.getString("s") == secret } ?: JSONObject().put("s", secret).put("msgs", JSONArray())
        thread.getJSONArray("msgs").put(JSONObject().put("me", true).put("b", body).put("ts", now))
        thread.put("ts", now)
        save(ctx, listOf(thread) + list.filter { it.getString("s") != secret })
    }

    fun unread(ctx: Context): Int =
        all(ctx).sumOf { t -> objects(t.getJSONArray("msgs")).count { !it.getBoolean("me") && !it.optBoolean("read") } }

    /** 답장을 받아 온다. 네트워크 작업이라 메인 스레드에서 부르지 않는다. */
    fun refresh(ctx: Context) {
        val secrets = all(ctx).map { it.getString("s") }
        if (secrets.isEmpty()) return
        val messages = post("/notices/inbox", JSONObject().put("threads", JSONArray(secrets))).optJSONArray("messages") ?: return
        synchronized(this) {
            val list = all(ctx)
            for (m in objects(messages)) {
                val secret = secrets.getOrNull(m.getInt("i")) ?: continue
                val thread = list.firstOrNull { it.getString("s") == secret } ?: continue
                val msgs = thread.getJSONArray("msgs")
                if (objects(msgs).any { it.optString("id") == m.getString("id") }) continue
                msgs.put(JSONObject().put("me", false).put("id", m.getString("id")).put("b", m.getString("body")).put("ts", m.getLong("ts")).put("read", m.optBoolean("read")))
                thread.put("ts", maxOf(thread.getLong("ts"), m.getLong("ts")))
            }
            save(ctx, list)
        }
    }

    /** 화면에 보여 준 답장을 읽음으로 남기고 서버에도 알린다. 네트워크 작업. */
    fun markRead(ctx: Context) {
        val acks = mutableListOf<Pair<String, List<String>>>()
        synchronized(this) {
            val list = all(ctx)
            for (t in list) {
                val fresh = objects(t.getJSONArray("msgs")).filter { !it.getBoolean("me") && !it.optBoolean("read") }
                if (fresh.isEmpty()) continue
                fresh.forEach { it.put("read", true) }
                acks.add(t.getString("s") to fresh.map { it.getString("id") })
            }
            if (acks.isNotEmpty()) save(ctx, list)
        }
        for ((secret, ids) in acks) post("/notices/ack", JSONObject().put("secret", secret).put("ids", JSONArray(ids)))
    }

    private fun post(path: String, body: JSONObject): JSONObject {
        val c = URL(BASE + path).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        check(c.responseCode in 200..299) { "HTTP ${c.responseCode}" }
        return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
    }
}
