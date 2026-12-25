# 직접 빌드한 라이브러리

## NewPipeExtractor v0.27.2-kids1
- 원본: https://github.com/TeamNewPipe/NewPipeExtractor 태그 v0.27.2 (e76654f3), GPL-3.0-or-later
- 더한 것: 원본 저장소의 PR #1600(e63488ac, 작성자 barisahmet) 중 소스 부분 — `newpipe-extractor-kids.patch`
- 이유: 유튜브가 아동용 영상을 VISIONOS 방식에 내주지 않아 "UNPLAYABLE" 로 실패한다. 그때만 IOS_PRODUCER 방식으로 한 번 더 요청한다.
- 다시 만들기: 원본 태그에 패치를 적용하고 `./gradlew :extractor:publishReleasePublicationToLocalRepository` → `extractor/build/maven` 의 결과를 `maven/` 에 복사
- 적용 방식: `newpipe-kids.gradle` 이 공식 v0.27.2 를 이 빌드로 바꿔 끼운다. `app/build.gradle.kts` 의 버전 줄은 자동 배포 스크립트가 쓰므로 바꾸지 않는다.
- 되돌리기: 새 공식판에 이 수정이 들어오면 버전만 올리면 교체가 빠진다. 그 뒤 이 폴더, `settings.gradle.kts` 의 저장소 항목, `app/build.gradle.kts` 의 `apply` 줄을 지운다.
