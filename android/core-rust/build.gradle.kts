import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.musicapp.core.rust"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    sourceSets {
        getByName("main") {
            // Binding Kotlin do uniffi-bindgen sinh ra (scripts/build-rust.ps1). Không sửa tay.
            kotlin.directories.add("src/main/kotlin-generated")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(variantOf(libs.jna) { artifactType("aar") })
}

// Báo lỗi dễ hiểu nếu chưa build lõi Rust.
val rustLib = layout.projectDirectory.file("src/main/jniLibs/arm64-v8a/libmusiccore.so").asFile
val rustBindings = layout.projectDirectory.dir("src/main/kotlin-generated").asFile
tasks.named("preBuild") {
    doFirst {
        if (!rustLib.exists() || !rustBindings.exists()) {
            throw GradleException(
                "Chưa có thư viện Rust hoặc binding Kotlin. Chạy: powershell -File scripts/build-rust.ps1"
            )
        }
    }
}
