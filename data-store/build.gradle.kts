plugins {
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.kotlin.serialization)
}

/*
 * 用户配置的形状与规整逻辑（Settings 及其子配置、内置提供商默认值、JSON 迁移）。
 *
 * 不搬这层，桌面端就只能读到一个"残缺的 Settings"—— 序列化回去会丢掉 search/speech 等
 * 字段，这正是路线 B（TS 桌面版）一直治不好的数据断层。PreferencesStore 那个安卓实现
 * 仍留在 :app，因为它要 Context 与 preferencesDataStoreFile。
 */
kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        optIn.add("kotlin.uuid.ExperimentalUuidApi")
        optIn.add("kotlin.time.ExperimentalTime")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api(project(":data-model"))
    api(project(":ai-core"))
    api(project(":provider-settings"))
    api(libs.kotlinx.serialization.json)
    // Preferences 是 DataStore 的数据形状，core 有 JVM 变体；只有"存到哪"才绑 Context
    api(libs.androidx.datastore.preferences.core)
    testImplementation(libs.junit)
    testImplementation(kotlin("test"))
}
