import com.android.build.api.variant.DeviceTestBuilder
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Emulator tests (.github/workflows/emulator.yml) empty the library, and Gradle uninstalls the app they ran
// in. So they only exist with -Pearshot.emulatorTests=true, and then only for the "emulatortest" build
// type, a separate app (com.jpollack.earshot.emulatortest). They can't touch the real Earshot on a phone.
val emulatorTests = providers.gradleProperty("earshot.emulatorTests").orNull == "true"

// Screenshot tests (ScreenshotTest.kt) compare the app's screens with the pictures in app/src/test/screenshots.
// Text is drawn a little differently on Windows, so they only run on GitHub's Linux machines:
//   -Pearshot.screenshots=verify  compare (every pull request, .github/workflows/checks.yml)
//   -Pearshot.screenshots=record  make new pictures (Actions > Checks > Run workflow)
// Without it they are skipped, and all other unit tests run as usual.
val screenshots: String? = providers.gradleProperty("earshot.screenshots").orNull

android {
    namespace = "com.earshot.app"
    // Compose 1.13 / Coil 3.6 / core 1.19 / lifecycle 2.11 need compileSdk 37.1+.
    // compileSdk only controls which APIs we can call; targetSdk stays 36 (no new runtime behavior).
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        // Phase 14: the app's ID is com.jpollack.earshot (registered with Google's developer verification;
        // the old com.earshot.app had been seen on Android, so a free account couldn't register it).
        // The code's namespace stays com.earshot.app, so no source files move.
        applicationId = "com.jpollack.earshot"
        minSdk = 26
        targetSdk = 36
        // Release builds from GitHub Actions pass the version from the git tag (v0.8.0 -> "0.8.0", code 800).
        // Builds on the VM stay at 1 / "0.1.0-dev".
        versionCode = System.getenv("EARSHOT_VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = System.getenv("EARSHOT_VERSION_NAME")?.takeIf { it.isNotBlank() } ?: "0.1.0-dev"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Supabase project for Podcast Index search, from android/local.properties (never committed):
        //   earshot.supabaseUrl=https://<project-ref>.supabase.co
        //   earshot.supabaseKey=sb_publishable_...   (the publishable key, which is meant to ship in apps)
        // Without them the app searches Apple's directory instead.
        val local = Properties().apply {
            rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
        }
        fun quoted(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        // GitHub Actions has no local.properties, so it passes the same two values as environment variables.
        fun config(prop: String, env: String) =
            local.getProperty(prop)?.takeIf { it.isNotBlank() } ?: System.getenv(env).orEmpty()
        buildConfigField("String", "SUPABASE_URL", quoted(config("earshot.supabaseUrl", "EARSHOT_SUPABASE_URL")))
        buildConfigField("String", "SUPABASE_KEY", quoted(config("earshot.supabaseKey", "EARSHOT_SUPABASE_KEY")))

        // Firebase Cloud Messaging (phase 10): new-episode notifications. Download google-services.json
        // from the Firebase console into android/app/ (gitignored). The Google Services Gradle plugin
        // isn't used (it fails the build when the file is missing); the four values are read here and
        // the app starts Firebase itself. Without the file these are blank and notifications stay off.
        val firebase = firebaseConfig(file("google-services.json"), "com.jpollack.earshot")
        buildConfigField("String", "FIREBASE_PROJECT_ID", quoted(firebase["projectId"].orEmpty()))
        buildConfigField("String", "FIREBASE_APP_ID", quoted(firebase["appId"].orEmpty()))
        buildConfigField("String", "FIREBASE_API_KEY", quoted(firebase["apiKey"].orEmpty()))
        buildConfigField("String", "FIREBASE_SENDER_ID", quoted(firebase["senderId"].orEmpty()))
        // Phase 16: where the update check reads releases; empty = GitHub (all real builds).
        buildConfigField("String", "UPDATE_SOURCE", "\"\"")
    }

    // Release signing (phase 8). The key never goes in git (*.jks and keystore.properties are gitignored).
    // GitHub Actions: environment variables from the repo's secrets (see RELEASES.md).
    // On the VM (optional): android/keystore.properties with storeFile, storePassword, keyAlias, keyPassword.
    // Without either, release builds come out unsigned and debug builds are unaffected.
    val keystore = Properties().apply {
        rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
    }
    // Trimmed: a secret pasted from a file often ends with a line break, which would break the password.
    fun signing(env: String, prop: String): String? =
        (System.getenv(env)?.trim()?.takeIf { it.isNotEmpty() } ?: keystore.getProperty(prop)?.trim()?.takeIf { it.isNotEmpty() })
    val releaseStore = signing("EARSHOT_KEYSTORE_FILE", "storeFile")
    signingConfigs {
        if (releaseStore != null) {
            create("release") {
                storeFile = rootProject.file(releaseStore)
                storePassword = signing("EARSHOT_KEYSTORE_PASSWORD", "storePassword")
                keyAlias = signing("EARSHOT_KEY_ALIAS", "keyAlias")
                keyPassword = signing("EARSHOT_KEY_PASSWORD", "keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            // Phase 15: R8 shrinking and resource shrinking on (smaller, faster APK). Media3, Room,
            // WorkManager, Coil and Firebase bring their own keep rules; ours are in proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // Phase 15: the release build (R8 and all) installed BESIDE the normal app, to test shrinking
        // without touching the installed app, its library or its signature. Signed with the debug key,
        // app id com.jpollack.earshot.r8test, shows as "Earshot R8 test". Build: gradlew assembleR8test.
        // Phase 16: a debug build installed BESIDE the normal app, to test one-tap update on Serena's phone
        // without public test releases. It reads its updates from http://127.0.0.1:8000/ (the VM's test
        // server, reached through "adb reverse"), not GitHub. App id com.jpollack.earshot.updatetest,
        // shows as "Earshot update test". Build: see docs/UPDATE_TEST.md.
        create("updatetest") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".updatetest"
            matchingFallbacks += "debug"
            buildConfigField("String", "UPDATE_SOURCE", "\"http://127.0.0.1:8000/\"")
        }
        create("emulatortest") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".emulatortest"
            matchingFallbacks += "debug"
        }
        create("r8test") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".r8test"
            versionNameSuffix = "-r8test"
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    if (emulatorTests) testBuildType = "emulatortest"

    testOptions {
        // Plain JVM unit tests (audio processing): Android framework calls return defaults instead of throwing.
        unitTests.isReturnDefaultValues = true
        // Robolectric tests (player rules, screenshots) need the app's real resources.
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.maxHeapSize = "2g"
            test.testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            if (screenshots != null) {
                require(screenshots == "verify" || screenshots == "record") { "earshot.screenshots must be verify or record" }
                test.systemProperty("roborazzi.test.$screenshots", "true")
                test.systemProperty("roborazzi.compare.output.dir", "build/outputs/screenshot-changes")
                test.systemProperty("robolectric.pixelCopyRenderMode", "hardware") // shadows and rounded corners
                // The pictures are read outside Gradle's sight, so never answer from its cache.
                test.outputs.upToDateWhen { false }
                test.outputs.cacheIf { false }
            }
        }
    }
}

androidComponents {
    beforeVariants { variant ->
        variant.deviceTests[DeviceTestBuilder.ANDROID_TEST_TYPE]?.enable = emulatorTests
    }
}

// Row 25 (A3): Room writes the database layout of each version to app/schemas/<class>/<version>.json
// on every build. Commit those files: they are the record future upgrade tests check against.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigationevent.compose) // back-gesture crash fix (b/515890298)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource) // phase 14b: stream cache
    implementation(libs.media3.database)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.work.runtime.ktx)

    implementation(libs.androidx.window) // Fold layouts

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    implementation(libs.reorderable)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.media3.test.utils)
    testImplementation(libs.media3.test.utils.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.work.testing)

    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}

/** The four values the app needs from google-services.json, for [packageName]; empty if the file is missing. */
@Suppress("UNCHECKED_CAST")
fun firebaseConfig(file: File, packageName: String): Map<String, String> {
    if (!file.exists()) return emptyMap()
    val root = groovy.json.JsonSlurper().parse(file) as Map<String, Any?>
    val project = root["project_info"] as? Map<String, Any?> ?: return emptyMap()
    val clients = root["client"] as? List<Map<String, Any?>> ?: return emptyMap()
    val client = clients.firstOrNull {
        val info = it["client_info"] as? Map<String, Any?>
        (info?.get("android_client_info") as? Map<String, Any?>)?.get("package_name") == packageName
    } ?: return emptyMap()
    val info = client["client_info"] as Map<String, Any?>
    val keys = client["api_key"] as? List<Map<String, Any?>>
    return mapOf(
        "projectId" to project["project_id"].toString(),
        "senderId" to project["project_number"].toString(),
        "appId" to info["mobilesdk_app_id"].toString(),
        "apiKey" to (keys?.firstOrNull()?.get("current_key")?.toString() ?: ""),
    )
}
