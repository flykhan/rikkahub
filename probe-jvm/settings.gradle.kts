// 探针工程：独立于 Android 构建，只为回答一个问题——
// 「RikkaHub+ 的领域层能不能编到 JVM 上并跑通单测」（= KMP 桌面路线是否可行）。
// 用法：在本目录执行 ../gradlew compileKotlin test
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

rootProject.name = "rikkahub-jvm-probe"