// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke

/**
 * 카페 인증 기기 슬롯 집계용 — 이 기기가 BYD 헤드유닛인지 판별하는 ro.vehicle.type 읽기.
 * bydautotrip DiLink5Support.sysProp()/vehicleType()과 완전히 동일한 패턴을 그대로 가져왔다.
 * 일반 안드로이드 API(SystemProperties 리플렉션)만 쓰므로 추가 권한이 필요 없다.
 */
object VehicleProbe {

    /** null=리플렉션 실패, ""=프로퍼티 없음(일반 폰). */
    private fun sysProp(key: String): String? = try {
        Class.forName("android.os.SystemProperties")
            .getMethod("get", String::class.java)
            .invoke(null, key) as? String
    } catch (t: Throwable) { null }

    /** 서버 전송용 — 못 읽으면 빈 문자열. */
    fun vehicleType(): String = sysProp("ro.vehicle.type") ?: ""

    /** 차량 속성이 아예 없는 일반 폰·태블릿이면 true. 읽기 자체가 실패하면(null) 차로 취급한다. */
    fun isNonCar(): Boolean = sysProp("ro.vehicle.type") == ""
}
