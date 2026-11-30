import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val appVersionCode = 7
val appVersionName = "0.6.0"

android {
    namespace = "com.androidmcp.companion"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.androidmcp.companion"
        minSdk = 29
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/io.netty.versions.properties"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

val archiveDebugApk = tasks.register("archiveDebugApk") {
    val apkFile = layout.buildDirectory.file("outputs/apk/debug/app-debug.apk")
    val outDir = rootProject.projectDir.parentFile.resolve("build")
    inputs.file(apkFile)
    doLast {
        val src = apkFile.get().asFile
        if (!src.exists()) {
            throw GradleException("Debug APK not found at ${src.absolutePath}")
        }
        outDir.mkdirs()
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val versioned = outDir.resolve("android-mcp-companion-v$appVersionName-c$appVersionCode-$stamp.apk")
        val latest = outDir.resolve("android-mcp-companion-latest.apk")
        src.copyTo(versioned, overwrite = true)
        src.copyTo(latest, overwrite = true)
        println("Saved versioned APK: ${versioned.absolutePath}")
        println("Updated latest APK:  ${latest.absolutePath}")
    }
}

tasks.matching { it.name == "assembleDebug" }.configureEach {
    finalizedBy(archiveDebugApk)
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    val ktorVersion = "2.3.12"
    // Ktor server (existing MCP bridge)
    implementation("io.ktor:ktor-server-core-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-cio-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-content-negotiation-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-websockets-jvm:$ktorVersion")
    implementation("io.ktor:ktor-serialization-kotlinx-json-jvm:$ktorVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // Ktor client (Anvaya LLM API calls)
    implementation("io.ktor:ktor-client-core-jvm:$ktorVersion")
    implementation("io.ktor:ktor-client-cio-jvm:$ktorVersion")
    implementation("io.ktor:ktor-client-content-negotiation-jvm:$ktorVersion")
}
