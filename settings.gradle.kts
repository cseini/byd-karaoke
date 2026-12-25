pluginManagement {
    // AGP 8.13.2 에 든 D8/R8 은 코틀린 2.3 까지만 지원 → 코틀린 2.5 용으로 새 R8 을 지정(AGP 를 올리면 제거).
    buildscript {
        repositories {
            google()
            mavenCentral()
        }
        dependencies {
            classpath("com.android.tools:r8:9.6.3")
        }
    }
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // TarsosDSP (피치 검출) — Phase 2에서 사용. Maven Central 아님.
        maven { url = uri("https://mvn.0110.be/releases") }
        // 아동용 영상 수정을 넣어 직접 빌드한 추출 라이브러리(third_party/README.md).
        maven {
            url = uri("third_party/maven")
            content { includeGroup("net.newpipe") }
        }
        // NewPipeExtractor (유튜브 스트림 추출) — JitPack 배포.
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "BYD Karaoke"
include(":app")
