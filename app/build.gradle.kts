plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.moqiu.monex.pulse"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.moqiu.monex.pulse"
        minSdk = 33
        targetSdk = 37
        versionCode = 205
        versionName = "2.0.5"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Keep the published build ARM64 if any dependency ships native code.
    defaultConfig.ndk.abiFilters += providers.gradleProperty("emulatorAbi").orElse("arm64-v8a").get()

    packaging.resources.merges += setOf("META-INF/LICENSE*", "META-INF/NOTICE*")

    buildTypes {
        val release by getting {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("acceptance") {
            initWith(release)
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
}

dependencyLocking { lockAllConfigurations() }

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.foundation:foundation:1.12.1")
    implementation("io.github.neoruaa.glasmio:glasmio-scaffold:0.1.6")
    implementation("io.github.neoruaa.glasmio:glasmio-preference:0.1.6")
    implementation("io.github.kyant0:shapes:1.2.1")
    implementation("com.github.topjohnwu.libsu:core:6.0.0")
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
