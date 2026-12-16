import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // 版本由根工程 / AGP 内置的 Kotlin 插件提供，这里只声明 id
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.kotlin.serialization)
}

/*
 * AI SDK：provider 实现、agent 循环、请求日志。
 *
 * 以前是 Android 库模块，桌面上根本吃不到；现在安卓专有的三小块（Bitmap 压图、cacheDir、Logcat）
 * 都变成了对外的钩子——ImageCompressor / ProviderManager(cacheDir) / AiLog.sink，
 * 由 RikkaHubApp 在启动时挂回真实实现。桌面端不挂也能跑，只是按原图发送、日志走 stdout。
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
    implementation(project(":common"))
    // 消息模型 / provider 契约住在纯 JVM 的 :ai-core 里，桌面端复用同一份字节码
    api(project(":ai-core"))

    // okhttp
    api(libs.okhttp)
    api(libs.okhttp.sse)
    api(libs.okhttp.logging)

    // kotlinx
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.datetime)

    // tests
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
