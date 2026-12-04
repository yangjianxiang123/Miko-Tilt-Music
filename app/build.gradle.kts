import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    // AGP 9 自带 Kotlin 支持（内置 KGP），不再单独应用 org.jetbrains.kotlin.android。
    alias(libs.plugins.kotlin.compose)
}

// 从 local.properties 读取签名信息（该文件不入库），没有就跳过签名配置
val keystoreProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "com.miracles.miko"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.miracles.miko"
        minSdk = 24
        targetSdk = 37
        versionCode = 8
        versionName = "1.2.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        val storePath = keystoreProps.getProperty("MIKO_STORE_FILE")
        if (!storePath.isNullOrBlank()) {
            create("release") {
                storeFile = rootProject.file(storePath)
                storePassword = keystoreProps.getProperty("MIKO_STORE_PASSWORD")
                keyAlias = keystoreProps.getProperty("MIKO_KEY_ALIAS")
                keyPassword = keystoreProps.getProperty("MIKO_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            optimization {
                enable = true
                // 只对 androidx / kotlinx 做重打包。
                // 不要放进 kotlin.**：R8 会把 kotlin 标准库的类搬到别的包，
                // 而 Kotlin 内部有大量模块级访问的子类，搬包后触发
                // IllegalAccessError（Class kotlin.collections.b extended by class wc is inaccessible），
                // 表现就是应用一启动就闪退。
                packageScope = setOf("androidx.**", "kotlinx.**")
            }
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
