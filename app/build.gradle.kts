plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

// Version comes from git so every build is unique and traceable to its commit:
// versionName = 0.1.<commit count>, GIT_SHA = short hash.
// versionCode = minutes since 2020 at commit time, not the commit count: a squash-merge lowers the count,
// so an APK from a PR branch would otherwise outrank the merged build and block its install.
// Falls back to 1 / "unknown" when git or the history isn't available.
fun git(vararg args: String): String? = runCatching {
    providers.exec { commandLine("git", *args) }.standardOutput.asText.get().trim().ifEmpty { null }
}.getOrNull()
val gitCommitCount = git("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 1
val gitCommitMinutes = git("log", "-1", "--format=%ct")?.toLongOrNull()?.let { ((it - 1_577_836_800) / 60).toInt() } ?: 1
val gitSha = git("rev-parse", "--short=7", "HEAD") ?: "unknown"

android {
    namespace = "su.iho.tbc2wallet"
    compileSdk = 35

    defaultConfig {
        applicationId = "su.iho.tbc2wallet"
        minSdk = 26
        targetSdk = 35
        versionCode = gitCommitMinutes
        versionName = "0.1.$gitCommitCount"
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
    }

    // One shared key so APKs built on any machine or CI run install over each other (Android refuses an
    // update signed with a different key). The repo is public, so the key stays out of git: it lives in
    // app/signing/ locally and in the SIGNING_KEYSTORE_B64 secret on CI. Without it, the build falls back
    // to the machine's own debug key, and that APK won't install over one signed with the shared key.
    val sharedKeystore = file("signing/tbc2wallet.keystore")
    signingConfigs {
        getByName("debug") {
            if (sharedKeystore.exists()) {
                storeFile = sharedKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            } else {
                logger.warn("app/signing/tbc2wallet.keystore not found: signing with this machine's debug key")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Personal sideloaded app: sign release with the debug key so `assembleRelease` just works.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true // VERSION_NAME / GIT_SHA shown in Settings
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.systemProperty("roborazzi.test.record", "true") }
    }
}

// The screenshots/ tests render many screens with Robolectric and are slow, so they only run on request:
//   ./gradlew :app:testDebugUnitTest -Pscreenshots --tests '*screenshots*'
// Images land in app/build/outputs/roborazzi/.
tasks.withType<Test>().configureEach {
    if (!project.hasProperty("screenshots")) exclude("**/screenshots/**")
}

// Robolectric downloads its Android jar at test time straight from repo1.maven.org, with no retry, and
// Maven Central rate-limits CI runners (HTTP 429), which failed whole test classes. Resolve the jar
// through Gradle instead (cached by CI, retried) and run Robolectric offline from that copy.
// When bumping Robolectric or the tests' SDK, update this version: an offline Robolectric that misses
// a jar fails with an error naming the one it wants.
val robolectricAndroidAll: Configuration by configurations.creating
val robolectricJarsDir = layout.buildDirectory.dir("robolectric-jars")
val syncRobolectricJars by tasks.registering(Sync::class) {
    from(robolectricAndroidAll)
    into(robolectricJarsDir)
}
tasks.withType<Test>().configureEach {
    dependsOn(syncRobolectricJars)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricJarsDir.get().asFile.absolutePath)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    // Glyphs for the Wallet-style category badges (the Wallet API sends no icons).
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")

    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    // Android 15 (SDK 35) for Robolectric 4.17; see syncRobolectricJars above.
    robolectricAndroidAll("org.robolectric:android-all-instrumented:15-robolectric-13954326-i7")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.76.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.76.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.work:work-testing:2.10.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
