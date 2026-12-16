import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // 版本由根工程 / AGP 内置的 Kotlin 插件提供，这里只声明 id
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.kotlin.serialization)
}

/*
 * 纯 JVM 的公共层：okhttp 封装、SSE、磁盘缓存、日志环形缓冲。
 *
 * 之前是 Android 库模块，只是因为它顺手用 api 漏出了 FloatingX 和 quickjs——
 * 那两样真正的使用者都在 :app 里。搬走之后这里一行 Android 都不剩，桌面端可以直接吃。
 * 唯一真需要 Context 的 appTempFolder/getCacheDirectory 去了 :common-android。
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
    // okhttp
    api(libs.okhttp)
    api(libs.okhttp.sse)
    api(libs.okhttp.logging)

    // kotlinx
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.datetime)

    // apache commons
    api(libs.commons.text)

    testImplementation(libs.junit)
}
