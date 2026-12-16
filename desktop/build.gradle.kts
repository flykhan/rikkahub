import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    id("org.jetbrains.compose")
}

/**
 * 桌面壳。
 *
 * 只做"把已经跨平台的模块装起来"这件事：数据库（:db）、设置（:data-store）、
 * 工作区执行（:workspace-core）、模型（:data-model / :ai-core）。
 * UI 只有薄薄一层，真正的功能复用手机端那套领域代码。
 */
kotlin {
    // 桌面端不需要跟安卓的 17 对齐：它是独立产物，直接用工具链的 21
    jvmToolchain(21)
}

dependencies {
    implementation(project(":db"))
    implementation(project(":data-store"))
    implementation(project(":data-model"))
    implementation(project(":ai-core"))
    implementation(project(":ai"))
    implementation(project(":workspace-core"))

    implementation(compose.desktop.currentOs)
    implementation(compose.material3)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.okhttp)
    implementation(libs.androidx.datastore.preferences.core)

    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}

compose.desktop {
    application {
        mainClass = "me.rerere.rikkahub.desktop.MainKt"

        // 打包格式在 P6 里按平台铺开；先把 Linux 这条打通
        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            packageName = "rikkahub-desktop"
            packageVersion = "0.1.0"
            description = "RikkaHub+ 桌面版"
        }
    }
}