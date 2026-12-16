plugins {
    id("rikkahub.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "me.rerere.common.android"
}

// 本机 JVM 单测要桌面原生库，不是 Android AAR
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("io.github.dokar3:quickjs-kt-android"))
            .using(module("io.github.dokar3:quickjs-kt-jvm:${libs.versions.quickjs.get()}"))
    }
}

dependencies {
    api(project(":common"))
    // 用 api：:app 和 :search 都要直接用 quickjs 的 DSL
    api(libs.quickjs)
}
