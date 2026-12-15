plugins {
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.kotlin.serialization)
}

/*
 * 只放"配置数据的形状"，不含实现。
 *
 * search / speech / mediagen 这几个模块的实现都绑着安卓（AudioRecord、OkHttp 里的 Context、
 * Compose 的 @Composable Description()），但它们的 *设置类型* 是纯 @Serializable 数据，
 * 而 Settings 这个总配置需要引用它们。把它们单独摘出来，安卓侧和桌面侧就能共用同一套
 * 配置类型，序列化出来的 JSON 也逐字一致。
 */
kotlin {
    jvmToolchain(21)

    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api(libs.kotlinx.serialization.json)
    // MediaGenerationProviderSetting 里有 endpoint 校验（toHttpUrlOrNull），属于数据自校验
    api(libs.okhttp)
    api(libs.kotlinx.coroutines.core)
}
