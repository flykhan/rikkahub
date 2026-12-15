import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // 版本由根工程 / AGP 内置的 Kotlin 插件提供，这里只声明 id（带版本会报
    // "already on the classpath with an unknown version"）
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.kotlin.serialization)
}

/*
 * 纯 JVM 模块：安卓和桌面共用同一份字节码。
 *
 * 之所以不做成 KMP 工程：目标只有安卓和桌面，两者都是 JVM，commonMain 反而不能用
 * java.* —— 而这批代码重度依赖 java.io / java.nio / java.util.concurrent。用一个
 * JVM 模块，安卓当普通 jar 依赖消费，零 source set 分叉，也能在本机直接跑单测。
 *
 * jvmTarget 跟 app 对齐到 17（AGP 的 jvm.version 属性也是 17），否则安卓侧的变体解析
 * 会因为字节码版本更高而拿不到这个 jar。
 */
kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.xz)
    implementation(libs.jsch)
    // Android 不认 multi-release jar, JSch 的 Ed25519 / Curve25519 等算法只能走 BouncyCastle 实现
    implementation(libs.bouncycastle.bcprov)
    testImplementation(libs.junit)
    // 单测里起一个嵌入式 SSH/SFTP 服务器验证 SshWorkspaceBackend
    testImplementation(libs.apache.sshd.core)
    testImplementation(libs.apache.sshd.sftp)
}

tasks.test {
    // SshWorkspaceBackendTest / SshJumpHostTest 会真起 TCP 端口，给点堆和时间
    maxHeapSize = "1g"
    testLogging {
        events("passed", "skipped", "failed")
    }
}
