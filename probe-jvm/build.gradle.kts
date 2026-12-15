plugins {
    // 版本与仓库根 gradle/libs.versions.toml 保持一致，避免探针结论被版本差异污染
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
}

kotlin {
    jvmToolchain(21)
}

sourceSets {
    main {
        // 直接引用真实源码，不复制：workspace 模块里只有 ProotTermination.kt 用到了
        // android.system.Os，其余 25 个文件零 Android 依赖（含自研的 WorkspaceArchive.kt）
        kotlin.srcDir("../workspace/src/main/java")
        kotlin.exclude("**/ProotTermination.kt")
    }
    test {
        // workspace 自带的单测（布局/路径解析/rootfs 安装/本地后端/SSH 后端 + 跳板机）
        kotlin.srcDir("../workspace/src/test/java")
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")
    implementation("org.tukaani:xz:1.12")
    implementation("com.github.mwiede:jsch:2.28.8")
    implementation("org.bouncycastle:bcprov-jdk18on:1.86")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.apache.sshd:sshd-core:2.20.1")
    testImplementation("org.apache.sshd:sshd-sftp:2.20.1")
}

tasks.withType<Test>().configureEach {
    useJUnit()
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = false
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}