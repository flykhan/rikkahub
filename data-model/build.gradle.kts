import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // 版本由根工程 / AGP 内置的 Kotlin 插件提供，这里只声明 id
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.kotlin.serialization)
}

/*
 * 纯 JVM 的 app 数据模型：会话树、工作区持久化模型、JSON 工具。
 *
 * 这些类原来长在 :app 里，但一行 Android 也不需要，而 :db 要跨到桌面就必须能引用它们。
 * 包名保持 me.rerere.rikkahub.* 不变，所以 app 侧的 import 一行都不用改。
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
    api(project(":ai-core"))
    api(project(":workspace-core"))
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.datetime)
    // Assistant/Subagent 的模型选择用到 ProviderSetting，McpConfig 用到 okhttp 的 HttpUrl 校验
    api(libs.okhttp)
    testImplementation(libs.junit)
}
