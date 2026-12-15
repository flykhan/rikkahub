import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // 版本由根工程 / AGP 内置的 Kotlin 插件提供，这里只声明 id
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.kotlin.serialization)
}

/*
 * 纯 JVM 的 AI 数据层：消息模型、流式增量合并、provider 的请求/响应契约。
 *
 * 这些文件一行 Android 也不需要（消息模型是纯 kotlinx-serialization 数据类），
 * 但之前长在 :ai 这个 Android 库模块里，导致桌面端没法复用。搬出来之后 :ai 只剩
 * 真正联网、读 BuildConfig、打 Log 的 provider 实现，安卓侧 import 一行未改。
 */
kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        optIn.add("kotlin.uuid.ExperimentalUuidApi")
        optIn.add("kotlin.time.ExperimentalTime")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.datetime)
    testImplementation(libs.junit)
}
