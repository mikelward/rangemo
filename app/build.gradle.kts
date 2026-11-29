plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kover)
}

// versionCode is the commit count, so every build of main is newer than the
// last. A shallow clone undercounts: run scripts/unshallow.sh before a release.
fun git(vararg args: String): String? = try {
    val result = providers.exec {
        commandLine("git", *args)
        isIgnoreExitValue = true
    }
    result.standardOutput.asText.get().trim().takeIf { result.result.get().exitValue == 0 && it.isNotEmpty() }
} catch (e: Exception) {
    logger.warn("Version derivation: git ${args.joinToString(" ")} failed: ${e.message}")
    null
}

// Release signing comes from the environment, so no key is ever in the repo:
// RELEASE_KEYSTORE_FILE, RELEASE_KEYSTORE_PASSWORD, RELEASE_KEY_ALIAS and
// RELEASE_KEY_PASSWORD, all or none (docs/RELEASES.md). With none, release
// builds are unsigned and can't be installed.
fun releaseEnv(name: String): String? = providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }

val releaseKeystorePath = releaseEnv("RELEASE_KEYSTORE_FILE")
val releaseKeystorePassword = releaseEnv("RELEASE_KEYSTORE_PASSWORD")
val releaseKeyAlias = releaseEnv("RELEASE_KEY_ALIAS")
val releaseKeyPassword = releaseEnv("RELEASE_KEY_PASSWORD")
val releaseVars = listOf(releaseKeystorePath, releaseKeystorePassword, releaseKeyAlias, releaseKeyPassword)
val releaseSigningConfigured = releaseVars.all { it != null }
check(releaseSigningConfigured || releaseVars.all { it == null }) {
    "Set all of RELEASE_KEYSTORE_FILE, RELEASE_KEYSTORE_PASSWORD, RELEASE_KEY_ALIAS and " +
        "RELEASE_KEY_PASSWORD, or none to build unsigned (docs/RELEASES.md)."
}

/** The newest debug APK; the release workflow attaches it under this fixed name. */
val latestDebugApkUrl = "https://github.com/mikelward/steadmo/releases/latest/download/steadmo-debug.apk"

val commitCount: Int = git("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 1
val shortSha: String = git("rev-parse", "--short", "HEAD") ?: "unknown"

android {
    namespace = "app.steadmo"
    // The SDK the session-start hook installs (.claude/hooks/session-start.sh).
    compileSdk = 37

    defaultConfig {
        applicationId = "app.steadmo"
        // Android 15: the CamAPS FX phones in use are current, and it keeps
        // notification-listener and POST_NOTIFICATIONS handling to one path.
        minSdk = 35
        targetSdk = 36
        versionCode = commitCount
        versionName = "$commitCount+$shortSha"
    }

    signingConfigs {
        // One debug key for every machine and CI, committed on purpose: debug APKs are
        // what the family installs until Play, and each must install over the last.
        // It's Android's standard debug key (password "android"), not a secret.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            if (releaseSigningConfigured) {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        // Debug builds install beside the release (app.steadmo.debug) and carry
        // the sibling apps' DEBUG badge and label, so the two are easy to tell apart.
        debug {
            applicationIdSuffix = ".debug"
            // Until Play, "Get latest version" downloads the newest debug APK directly.
            buildConfigField("String", "LATEST_DOWNLOAD_URL", "\"$latestDebugApkUrl\"")
            manifestPlaceholders["launcherIcon"] = "@mipmap/ic_launcher_debug"
            manifestPlaceholders["appLabel"] = "Steadmo Debug"
        }
        release {
            buildConfigField("String", "LATEST_DOWNLOAD_URL", "\"https://github.com/mikelward/steadmo/releases\"")
            manifestPlaceholders["launcherIcon"] = "@mipmap/ic_launcher"
            manifestPlaceholders["appLabel"] = "@string/app_name"
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            if (releaseSigningConfigured) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
    }
}

// Screenshot tests write PNGs only when asked: -Proborazzi.test.record=true.
tasks.withType<Test>().configureEach {
    // Robolectric's native graphics read FileDescriptor internals on JDK 17+.
    jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED")
    if (project.hasProperty("roborazzi.test.record")) {
        jvmArgs("-Droborazzi.test.record=true")
        outputs.upToDateWhen { false }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidlog.logging.android)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.work.runtime)
    implementation(libs.play.services.location)
    constraints {
        implementation(libs.androidx.fragment) {
            because("play-services-base pulls fragment 1.0.0; activity-compose requires >= 1.3.0")
        }
    }
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.androidx.glance.appwidget.testing)
    testImplementation(libs.androidx.work.testing)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
