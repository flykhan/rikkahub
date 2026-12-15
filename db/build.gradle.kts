import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    // AGP 9 起 com.android.library 不能再和 KMP 插件共存，安卓侧要换这个专用插件
    id("com.android.kotlin.multiplatform.library")
    alias(libs.plugins.ksp)
    alias(libs.plugins.kotlin.serialization)
}

/*
 * 数据层：Room 实体、DAO 和 AppDatabase。
 *
 * KMP 而不是纯 JVM，是因为 Room 的生成代码跟 target 绑定：安卓要走 SupportSQLiteDatabase/
 * requery 那条路（libsimple.so 提供 FTS5 的 simple 分词器），桌面走 sqlite-bundled 驱动，
 * 两边必须由各自的 KSP 生成实现。commonMain 里只有 schema 本身。
 */
kotlin {
    androidLibrary {
        namespace = "me.rerere.rikkahub.db"
        compileSdk = 37
        minSdk = 26
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":data-model"))
            api(libs.androidx.room.runtime)
            api(libs.kotlinx.coroutines.core)
            implementation(libs.androidx.paging.common)
            implementation(libs.androidx.room.paging)
        }

        androidMain.dependencies {
            implementation(libs.androidx.room.ktx)
        }

        jvmMain.dependencies {
            implementation(libs.androidx.sqlite.bundled)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
        }

        jvmTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    add("kspAndroid", libs.androidx.room.compiler)
    add("kspJvm", libs.androidx.room.compiler)
}
