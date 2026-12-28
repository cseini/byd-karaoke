// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom

class InquiryReply(val id: String, val body: String, val ts: Long, val read: Boolean, val noticed: Boolean)
class InquirySent(val body: String, val ts: Long)

/** 보낸 문의 하나 — 처음 보낸 글과 이어 보낸 글, 받은 답장. */
class Inquiry(val secret: String, val num: Long, val category: String, val sent: List<InquirySent>, val replies: List<InquiryReply>) {
    val updated: Long get() = maxOf(sent.maxOfOrNull { it.ts } ?: 0L, replies.maxOfOrNull { it.ts } ?: 0L)
    val unread: Int get() = replies.count { !it.read }
}

/**
 * 보낸 문의와 답장 보관(링크락·차지로그와 같은 규격). 문의마다 무작위 비밀값을 만들어 이 기기에만 두고,
 * 서버에는 thread_h = sha256("LLTHREAD1|" + 비밀값)만 보낸다. 답장은 비밀값을 가진 기기만 받는다.
 * 서버처럼 최근 20건·90일만 보관하고, 앱을 지우면 함께 사라진다.
 */
object Inquiries {
    private const val BASE = "https://byd.cseini.co.kr"
    internal const val CAP = 20
    internal const val TTL_MS = 90L * 24 * 60 * 60 * 1000

    fun newSecret(): String {
        val b = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
    }

    fun threadHash(secret: String): String =
        MessageDigest.getInstance("SHA-256").digest("LLTHREAD1|$secret".toByteArray()).joinToString("") { "%02x".format(it) }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("inquiries", Context.MODE_PRIVATE)
    private fun save(ctx: Context, list: List<Inquiry>) = prefs(ctx).edit().putString("list", write(prune(list, System.currentTimeMillis()))).apply()

    /** 최근 것부터. */
    @Synchronized
    fun all(ctx: Context): List<Inquiry> = prune(read(prefs(ctx).getString("list", null) ?: "[]"), System.currentTimeMillis())

    fun unread(ctx: Context): Int = all(ctx).sumOf { it.unread }
    fun hasUnnoticed(ctx: Context): Boolean = all(ctx).any { q -> q.replies.any { !it.read && !it.noticed } }

    /** 보낸 글을 적어 둔다. 같은 비밀값이면 이어 보낸 글로 붙인다. [response] 는 /feedback 응답. */
    @Synchronized
    fun recordSent(ctx: Context, secret: String, category: String, body: String, response: String) {
        val num = JSONObject(response).optLong("id", -1L)
        save(ctx, addSent(all(ctx), secret, num, category, body, System.currentTimeMillis()))
    }

    @Synchronized
    fun markNoticed(ctx: Context) = save(ctx, all(ctx).map { q -> q.with(q.replies.map { InquiryReply(it.id, it.body, it.ts, it.read, true) }) })

    /** 답장을 새로 받아 온다. 네트워크를 쓰므로 화면 스레드에서 부르지 말 것. */
    @Throws(Exception::class)
    fun refresh(ctx: Context) {
        val secrets = all(ctx).map { it.secret }
        if (secrets.isEmpty()) return
        val res = JSONObject(post("/notices/inbox", JSONObject().put("threads", JSONArray(secrets))))
        synchronized(this) { save(ctx, merge(all(ctx), secrets, res.getJSONArray("messages"))) }
    }

    /** 답장을 읽음으로 바꾸고 서버에도 알린다. 서버에 못 알려도 이 기기에서는 읽은 것으로 둔다. */
    @Throws(Exception::class)
    fun markRead(ctx: Context, secret: String) {
        val ids = synchronized(this) {
            val list = all(ctx)
            val ids = list.firstOrNull { it.secret == secret }?.replies?.filter { !it.read }?.map { it.id }.orEmpty()
            if (ids.isNotEmpty()) save(ctx, list.map { q ->
                if (q.secret != secret) q else q.with(q.replies.map { InquiryReply(it.id, it.body, it.ts, true, true) })
            })
            ids
        }
        if (ids.isNotEmpty()) post("/notices/ack", JSONObject().put("secret", secret).put("ids", JSONArray(ids)))
    }

    /** 답장 아래에서 이어 보내기 — 같은 문의에 붙는다. */
    @Throws(Exception::class)
    fun sendMore(ctx: Context, q: Inquiry, text: String) {
        val body = JSONObject()
            .put("app", "karaoke")
            .put("device", "headunit")
            .put("model", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            .put("appVer", BuildConfig.VERSION_NAME)
            .put("category", q.category)
            .put("message", text)
            .put("thread_h", threadHash(q.secret))
        recordSent(ctx, q.secret, q.category, text, post("/feedback", body))
    }

    private fun post(path: String, body: JSONObject): String {
        val c = URL(BASE + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.doOutput = true
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }

    private fun Inquiry.with(replies: List<InquiryReply>) = Inquiry(secret, num, category, sent, replies)

    internal fun prune(list: List<Inquiry>, now: Long): List<Inquiry> =
        list.filter { now - it.updated < TTL_MS }.sortedByDescending { it.updated }.take(CAP)

    internal fun addSent(list: List<Inquiry>, secret: String, num: Long, category: String, body: String, ts: Long): List<Inquiry> {
        val add = InquirySent(body, ts)
        return if (list.none { it.secret == secret }) list + Inquiry(secret, num, category, listOf(add), emptyList())
        else list.map { if (it.secret == secret) Inquiry(secret, it.num, it.category, it.sent + add, it.replies) else it }
    }

    /** 응답의 i 는 보낸 비밀값 목록의 순번이다. 이미 받은 답장은 그대로 둔다. */
    internal fun merge(list: List<Inquiry>, asked: List<String>, messages: JSONArray): List<Inquiry> {
        val got = (0 until messages.length()).map { messages.getJSONObject(it) }.groupBy { asked.getOrNull(it.getInt("i")) }
        return list.map { q ->
            val have = q.replies.map { it.id }.toSet()
            val fresh = got[q.secret].orEmpty().filter { it.getString("id") !in have }.map {
                val read = it.optBoolean("read")
                InquiryReply(it.getString("id"), it.getString("body"), it.getLong("ts"), read, read)
            }
            if (fresh.isEmpty()) q else q.with((q.replies + fresh).sortedBy { it.ts })
        }
    }

    internal fun read(json: String): List<Inquiry> {
        val a = JSONArray(json)
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val s = o.getJSONArray("sent")
            val r = o.getJSONArray("replies")
            Inquiry(
                o.getString("secret"), o.getLong("num"), o.getString("category"),
                (0 until s.length()).map { s.getJSONObject(it) }.map { InquirySent(it.getString("body"), it.getLong("ts")) },
                (0 until r.length()).map { r.getJSONObject(it) }.map { InquiryReply(it.getString("id"), it.getString("body"), it.getLong("ts"), it.getBoolean("read"), it.getBoolean("noticed")) },
            )
        }
    }

    internal fun write(list: List<Inquiry>): String = JSONArray(list.map { q ->
        JSONObject().put("secret", q.secret).put("num", q.num).put("category", q.category)
            .put("sent", JSONArray(q.sent.map { JSONObject().put("body", it.body).put("ts", it.ts) }))
            .put("replies", JSONArray(q.replies.map { JSONObject().put("id", it.id).put("body", it.body).put("ts", it.ts).put("read", it.read).put("noticed", it.noticed) }))
    }).toString()
}
