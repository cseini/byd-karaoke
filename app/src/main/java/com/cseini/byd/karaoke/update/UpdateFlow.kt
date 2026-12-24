// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.update

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.cseini.byd.karaoke.CrashLog
import com.cseini.byd.karaoke.data.SettingsStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 업데이트 진행 UI — 다운로드(진행바) → 설치 → 자동 재시작까지 한 다이얼로그로 보여준다.
 *
 * 기존에는 토스트 두 번이 전부라, 다운로드가 느리거나 무음 설치의 pm install 이 실패하면
 * 사용자에겐 "눌렀는데 아무 일도 안 일어남"으로 보였다. 여기서는 단계마다 화면에 남고,
 * 설치 결과 파일을 폴링해 실패 원인을 보여준 뒤 시스템 설치창으로 폴백한다.
 * (설치가 성공하면 이 앱 프로세스가 죽고 새 버전이 자동 재시작되므로 완료 UI 는 필요 없다.)
 */
object UpdateFlow {

    // 무음 설치 결과 대기 상한. 스크립트 sleep 4초 + 헤드유닛의 pm install(APK 10MB대) 시간.
    private const val INSTALL_WAIT_SEC = 45
    private const val POLL_INTERVAL_SEC = 5

    /** '와이파이에서만 업데이트'가 켜져 있고 지금 와이파이(핫스팟)·이더넷이 아닌가. */
    fun wifiBlocked(ctx: Context): Boolean {
        if (!SettingsStore(ctx).updateWifiOnly) return false
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
        return !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /** [allowOnce] = 설정에 들어갈 수 없는 화면(필수 업데이트·인증 안내)에서 '이번만 받기'를 함께 보여준다. */
    fun start(activity: AppCompatActivity, release: UpdateManager.Release, allowOnce: Boolean = false) {
        if (!wifiBlocked(activity)) { startDownload(activity, release); return }
        AlertDialog.Builder(activity)
            .setMessage("와이파이(핫스팟)에 연결돼 있지 않아요.\n와이파이 연결을 확인하고 다시 시도해 주세요.")
            .setPositiveButton("확인", null)
            .apply { if (allowOnce) setNeutralButton("이번만 받기") { _, _ -> startDownload(activity, release) } }
            .show()
    }

    private fun startDownload(activity: AppCompatActivity, release: UpdateManager.Release) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val status = TextView(activity).apply { textSize = 16f; text = "다운로드 준비 중…" }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), 0)
            addView(status)
            addView(
                bar,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) },
            )
        }
        val dlg = AlertDialog.Builder(activity)
            .setTitle("업데이트 v${release.version}")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("취소", null)
            .create()
        dlg.show()

        val job = activity.lifecycleScope.launch {
            // 1) 다운로드 — 진행률 표시
            val apk = UpdateManager.download(activity, release) { pct ->
                activity.runOnUiThread {
                    bar.progress = pct
                    status.text = "다운로드 중… $pct%"
                }
            }
            if (apk == null) {
                bar.visibility = View.GONE
                status.text = "다운로드에 실패했어요. 네트워크 확인 후 다시 시도해주세요."
                dlg.getButton(AlertDialog.BUTTON_NEGATIVE)?.text = "닫기"
                return@launch
            }

            // 2) 무음 설치 — 성공하면 프로세스가 죽고 새 버전이 자동 재시작되므로 아래로 안 내려온다.
            bar.isIndeterminate = true
            status.text = "설치 중입니다… 끝나면 앱이 자동으로 다시 시작돼요."
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = false
            val dispatched = UpdateManager.startSilentInstall(activity, apk)
            if (!dispatched) {
                // ADB(5555)에 아예 못 붙은 경우 — 씨라이언 등 USB 디버깅이 꺼진 유닛.
                // 예전엔 설명 없이 시스템 설치창으로 넘겨서, 사용자는 왜 갑자기 '허용' 을 요구하는지
                // 모른 채 권한 토스트만 봤다. 아래 안내를 거쳐 스스로 고를 수 있게 한다.
                dlg.dismiss()
                CrashLog.event(activity, "무음설치 미시도 v${release.version}: ADB(5555) 연결 실패")
                manualInstallGuide(activity, apk, "USB 디버깅이 꺼져 있어 자동 설치를 시도하지 못했습니다")
                return@launch
            }

            // 3) 결과 폴링 — 앱이 아직 살아 있는데 결과 파일에 실패가 찍혔거나 시간이 다 가면 실패.
            //    pm install 이 성공하면 결과 파일에 "Success" 가 찍힌 뒤 곧 이 프로세스가 죽는다.
            var reason: String? = null
            var succeeded = false
            var waited = 0
            while (waited < INSTALL_WAIT_SEC) {
                delay(POLL_INTERVAL_SEC * 1000L)
                waited += POLL_INTERVAL_SEC
                val r = UpdateManager.readSilentInstallResult(activity)
                if (r != null && !r.contains("Success")) { reason = r; break }
                if (r != null) {
                    // 설치는 끝났고 프로세스가 죽기를 기다리는 중 — 실패로 오판하지 않는다.
                    succeeded = true
                    status.text = "설치 완료 — 곧 앱이 다시 시작돼요."
                } else if (waited >= 20) {
                    status.text = "설치 중입니다… 평소보다 오래 걸리고 있어요."
                }
            }

            dlg.dismiss()
            if (succeeded && reason == null) {
                // 설치는 됐는데 자동 재시작이 안 온 드문 경우 — 재설치를 시키면 안 된다.
                AlertDialog.Builder(activity)
                    .setTitle("설치는 완료됐어요")
                    .setMessage("앱을 껐다 켜면 새 버전(v${release.version})으로 실행됩니다.")
                    .setPositiveButton("확인", null)
                    .show()
                return@launch
            }

            // 여기 도달 = 무음 설치 실패(성공했다면 이미 프로세스가 죽었다).
            val why = reason ?: "설치 응답 없음 (${INSTALL_WAIT_SEC}초 초과)"
            CrashLog.event(activity, "무음설치 실패 v${release.version}: ${why.take(300)}")
            manualInstallGuide(activity, apk, why)
        }
        // 다운로드 단계에서만 취소 가능(설치 단계에선 버튼을 비활성화한다).
        // show() 뒤라 버튼은 반드시 존재한다 — 널이면 기본 리스너(즉시 dismiss)만 남아
        // 다운로드가 백그라운드에서 계속 돌게 되므로 확실히 잡는다.
        checkNotNull(dlg.getButton(AlertDialog.BUTTON_NEGATIVE)).setOnClickListener {
            job.cancel()
            dlg.dismiss()
        }
    }

    /**
     * 무음 설치가 안 될 때의 안내 — ADB 에 못 붙은 경우와 붙었지만 pm install 이 실패한 경우 공통.
     * '설치창 열기' 는 출처 허용 권한이 없으면 시스템 권한 화면으로 넘어간다(앱 이름은 UpdateManager 가 표시).
     */
    private fun manualInstallGuide(activity: AppCompatActivity, apk: java.io.File, why: String) {
        val label = runCatching {
            activity.applicationInfo.loadLabel(activity.packageManager).toString()
        }.getOrDefault("링크 노래방")
        AlertDialog.Builder(activity)
            .setTitle("자동 설치가 안 됐어요")
            .setMessage(
                "USB 디버깅이 꺼져 있으면 자동 설치가 안 됩니다(씨라이언 등).\n\n" +
                    "① 설정 → 개발자 옵션 → 'USB 디버깅' 켜기 → 다시 업데이트하면 자동 설치됩니다.\n" +
                    "   (개발자 옵션이 없으면: 설정 → 기기정보 → '빌드번호'를 7번 연속 탭)\n" +
                    "② 또는 아래 '설치창 열기'로 수동 설치하세요.\n" +
                    "   권한 화면이 뜨면 목록에서 반드시 '$label' 을 켜세요(비슷한 이름의 다른 앱 주의).\n\n" +
                    "원인: ${why.take(150)}",
            )
            .setPositiveButton("설치창 열기") { _, _ -> UpdateManager.installViaSystem(activity, apk) }
            .setNeutralButton("개발자 설정 열기") { _, _ ->
                runCatching {
                    activity.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }.onFailure {
                    runCatching {
                        activity.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }
            }
            .setNegativeButton("나중에", null)
            .show()
    }
}
