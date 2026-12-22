// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.share

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.ByteArrayOutputStream

/**
 * 홈 화면에 추가했을 때 이름·아이콘이 앱답게 나오게 하는 PWA 매니페스트와 앱 아이콘.
 * 서버가 /manifest.webmanifest 와 /appicon.png 로 내주고, 페이지 head 가 apple-touch-icon·manifest 로 가리킨다.
 */
object WebApp {
    private var iconCache: ByteArray? = null

    /** 앱 런처 아이콘을 512px 정사각으로 렌더링. 적응형 아이콘은 바깥 여백(108dp 중 36dp)을 잘라 그림이 꽉 차게 한다. */
    fun iconPng(ctx: Context): ByteArray? {
        iconCache?.let { return it }
        return runCatching {
            val d = ctx.packageManager.getApplicationIcon(ctx.packageName)
            val s = 512
            val pad = s / 8
            val bm = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val c = Canvas(bm)
            c.drawColor(0xFF7C3AED.toInt())   // 아이폰은 투명을 검정으로 채우므로 앱 배경색을 미리 깐다
            d.setBounds(-pad, -pad, s + pad, s + pad)
            d.draw(c)
            val bo = ByteArrayOutputStream()
            bm.compress(Bitmap.CompressFormat.PNG, 100, bo)
            bm.recycle()
            bo.toByteArray().also { iconCache = it }
        }.getOrNull()
    }

    fun manifestJson(name: String, shortName: String, startUrl: String): String =
        "{\"name\":\"$name\",\"short_name\":\"$shortName\",\"start_url\":\"$startUrl\",\"scope\":\"/\",\"display\":\"standalone\"," +
            "\"orientation\":\"any\",\"background_color\":\"#7c3aed\",\"theme_color\":\"#7c3aed\"," +
            "\"icons\":[{\"src\":\"/appicon.png\",\"sizes\":\"512x512\",\"type\":\"image/png\"}]}"
}
