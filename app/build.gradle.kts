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
        versionCode = 226
        versionName = "2.2.2"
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
    // The ADB libraries do not use Picnic. These parameter tables survive R8 as Java resources.
    packaging.resources.excludes += listOf(1, 3, 5).map { "org/bouncycastle/pqc/crypto/picnic/lowmcL$it.bin.properties" }

    signingConfigs {
        create("mopulse") {
            val ks = providers.gradleProperty("mopulseKeystore").orNull
            if (ks != null) {
                storeFile = file(ks)
                storePassword = providers.gradleProperty("mopulseStorePassword").orNull
                keyAlias = "mopulse"
                keyPassword = providers.gradleProperty("mopulseStorePassword").orNull
            }
        }
    }

    buildTypes {
        val release by getting {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("acceptance") {
            initWith(release)
            signingConfig = if (providers.gradleProperty("mopulseKeystore").isPresent) signingConfigs.getByName("mopulse") else signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
}

dependencyLocking { lockAllConfigurations() }

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.foundation:foundation:1.12.1")
    implementation("io.github.neoruaa.glasmio:glasmio-scaffold:0.1.7")
    implementation("io.github.neoruaa.glasmio:glasmio-preference:0.1.7")
    implementation("io.github.kyant0:shapes:1.2.1")
    implementation("com.github.topjohnwu.libsu:core:6.0.0")
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
