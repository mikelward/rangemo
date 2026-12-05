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
val latestDebugApkUrl = "https://github.com/mikelward/rangemo/releases/latest/download/rangemo-debug.apk"

val commitCount: Int = git("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 1
val shortSha: String = git("rev-parse", "--short", "HEAD") ?: "unknown"

android {
    namespace = "app.rangemo"
    // The SDK the session-start hook installs (.claude/hooks/session-start.sh).
    compileSdk = 37

    defaultConfig {
        applicationId = "app.rangemo"
        // Android 15: the CamAPS FX phones in use are current, and it keeps
        // notification-listener and POST_NOTIFICATIONS handling to one path.
        minSdk = 35
        targetSdk = 36
        versionCode = commitCount
        versionName = "$commitCount+$shortSha"
        // Restaurant arrival (SPEC.md §4.22); the play build type turns it off.
        buildConfigField("boolean", "RESTAURANT_ARRIVAL", "true")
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
        // Debug builds install beside the release (app.rangemo.debug) and carry
        // the sibling apps' DEBUG badge and label, so the two are easy to tell apart.
        debug {
            applicationIdSuffix = ".debug"
            // Until Play, "Get latest version" downloads the newest debug APK directly.
            buildConfigField("String", "LATEST_DOWNLOAD_URL", "\"$latestDebugApkUrl\"")
            manifestPlaceholders["launcherIcon"] = "@mipmap/ic_launcher_debug"
            manifestPlaceholders["appLabel"] = "Rangemo Debug"
        }
        release {
            manifestPlaceholders["launcherIcon"] = "@mipmap/ic_launcher"
            manifestPlaceholders["appLabel"] = "@string/app_name"
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            if (releaseSigningConfigured) signingConfig = signingConfigs.getByName("release")
        }
        // The Google Play build: the release without restaurant arrival or the location
        // permissions it needs, as Play allows background location only for an app's core
        // feature (docs/play-store/README.md). src/play/AndroidManifest.xml removes them;
        // :app:verifyPlayManifest checks the merged manifest. ./gradlew :app:bundlePlay builds it.
        // src/play/kotlin provides Play In-App Updates instead of the offline release stub.
        create("play") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            buildConfigField("boolean", "RESTAURANT_ARRIVAL", "false")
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
    // The shared text-size setting (mikelward/androidzoom): the range, the pinch and the
    // scaled density; storage and the Settings controls are this app's own.
    implementation(libs.androidzoom.compose)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.work.runtime)
    "playImplementation"(libs.play.app.update)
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

// The play build type runs no unit tests of its own: it shares debug's code, and doubling the
// suite would double CI. What makes it different is its manifest, which verifyPlayManifest checks.
androidComponents {
    beforeVariants(selector().withBuildType("play")) { variant ->
        variant.hostTests.values.forEach { it.enable = false }
    }
    onVariants(selector().withBuildType("play")) { variant ->
        val manifest = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)
        tasks.register("verifyPlayManifest") {
            description = "Fails if the Play build's merged manifest asks for any location permission."
            inputs.file(manifest)
            doLast {
                val text = manifest.get().asFile.readText()
                val found = Regex("""android\.permission\.ACCESS_\w*LOCATION""").findAll(text).map { it.value }.toSet()
                check(found.isEmpty()) { "The Play build must not ask for location (docs/play-store/README.md); found $found" }
                logger.lifecycle("verifyPlayManifest: no location permissions in the Play build")
            }
        }
    }
}
