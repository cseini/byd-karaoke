// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.update

import android.content.Context
import android.widget.Toast
import com.cseini.byd.karaoke.CrashLog
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 새 버전 안내를 링크락 릴레이 한곳에서 하는 차인지 묻고, 릴레이의 업데이트 창을 연다(릴레이 1513부터).
 * 릴레이가 없거나, 옛 판이거나, 응답하지 않으면 이 앱이 직접 안내한다. 필수 업데이트는 늘 이 앱이 안내한다.
 */
object RelayUpdates {
    private const val RELAY_PKG = "com.cseini.bydsniffer"
    /** 릴레이가 설치해 줄 수 있는 판 — 지인용·시험용은 릴레이 목록에 없어 이 앱이 직접 안내한다. */
    private const val MANAGED_PKG = "com.cseini.byd.karaoke"
    private val PORTS = listOf(8765, 8766, 8767)
    private val RETRY_MS = longArrayOf(0L, 5_000L, 10_000L, 15_000L)

    private class Relay(val port: Int, val central: Boolean)

    /** 시작할 때 — 릴레이가 안내를 맡고 있는가. 릴레이가 깔려 있는데 응답이 없으면 아직 켜지는 중일 수 있어 30초까지 다시 묻는다. */
    suspend fun handlesPrompt(ctx: Context): Boolean {
        if (!managed(ctx)) return false
        for (wait in RETRY_MS) {
            delay(wait)
            val relay = find() ?: continue
            log(ctx, "새 버전 안내: ${if (relay.central) "릴레이가 맡음" else "릴레이가 맡지 않음 — 직접 안내"}")
            return relay.central
        }
        log(ctx, "새 버전 안내: 릴레이가 응답하지 않음 — 직접 안내")
        return false
    }

    /** 업데이트 단추 — 릴레이의 업데이트 창을 연다. false 면 이 앱이 직접 업데이트한다. */
    suspend fun open(ctx: Context): Boolean {
        if (!managed(ctx)) return false
        val relay = find()?.takeIf { it.central } ?: return false
        val reply = withContext(Dispatchers.IO) {
            runCatching { JSONObject(request(relay.port, "/cmd", """{"action":"APPUPDATE OPEN"}""")) }
        }.getOrElse { log(ctx, "릴레이 업데이트 창 열기 실패 — 직접 업데이트: $it"); return false }
        log(ctx, "릴레이 업데이트 창 열기: $reply")
        if (!reply.optBoolean("ok")) Toast.makeText(ctx, reply.optString("result"), Toast.LENGTH_LONG).show()
        return true
    }

    /** 릴레이의 상태 응답인지 보고 안내를 맡고 있는지 읽는다. 릴레이의 응답이 아니면 null. */
    internal fun centralIn(state: String): Boolean? =
        runCatching { JSONObject(state) }.getOrNull()?.takeIf { it.has("relay_ver") }?.let { it.optInt("upd_center") == 1 }

    private fun managed(ctx: Context): Boolean =
        ctx.packageName == MANAGED_PKG && runCatching { ctx.packageManager.getPackageInfo(RELAY_PKG, 0) }.isSuccess

    private suspend fun find(): Relay? = withContext(Dispatchers.IO) {
        PORTS.firstNotNullOfOrNull { port ->
            runCatching { request(port, "/cluster/state", null) }.getOrNull()?.let(::centralIn)?.let { Relay(port, it) }
        }
    }

    private fun request(port: Int, path: String, body: String?): String {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 1_500
            c.readTimeout = 3_000
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally { c.disconnect() }
    }

    private fun log(ctx: Context, msg: String) = CrashLog.event(ctx, msg)
}
