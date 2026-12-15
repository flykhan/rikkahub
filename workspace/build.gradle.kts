plugins {
    id("rikkahub.android.library")
}

/*
 * 这个模块现在只负责安卓侧的打包：PRoot 的两个预编译库
 * （jniLibs/{arm64-v8a,x86_64}/libproot_{exec,loader}.so）要跟着 APK 走，
 * 只有 Android 库模块的 jniLibs 才会被 AGP 收进 APK。
 *
 * 业务代码全在 workspace-core（纯 JVM 模块），桌面端直接依赖那一个。
 * 原先的 src/main/cpp 是 Android Studio 的模板桩（16 行、无人 loadLibrary），
 * 一并删掉了。
 */
android {
    namespace = "me.rerere.workspace"
}

dependencies {
    api(project(":workspace-core"))
}
