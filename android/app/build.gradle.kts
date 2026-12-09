plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.lamka02sk.deadlock"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.lamka02sk.deadlock"
        minSdk = 26
        targetSdk = 36
        // Written out, not computed: F-Droid reads these two lines with a regex and does not run Gradle.
        // The code is the name's numbers, 0.2.0 → 200, so it grows with every release.
        versionCode = 200
        versionName = "0.2.0"
    }

    // The desktop's version is the release's: a release that bumps one and not the other stops here.
    val desktop = Regex("^version = \"(.*)\"", RegexOption.MULTILINE)
        .find(file("../../crates/deadlock/Cargo.toml").readText())!!.groupValues[1]
    val code = desktop.split(".").map(String::toInt).let { (major, minor, patch) -> major * 10_000 + minor * 100 + patch }
    check(defaultConfig.versionName == desktop && defaultConfig.versionCode == code) {
        "crates/deadlock/Cargo.toml is at $desktop: set versionName = \"$desktop\" and versionCode = $code in android/app/build.gradle.kts"
    }

    // A release key from Gradle properties or the environment, never from the repository: -PdeadlockKeystore=…
    // (or DEADLOCK_KEYSTORE), with deadlockKeystorePassword, deadlockKeyAlias and deadlockKeyPassword.
    // Without them `assembleRelease` builds an unsigned APK.
    fun secret(name: String) = (findProperty(name) as String?) ?: System.getenv(name.replace(Regex("([A-Z])"), "_$1").uppercase())
    val keystore = secret("deadlockKeystore")
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = secret("deadlockKeystorePassword")
            keyAlias = secret("deadlockKeyAlias")
            keyPassword = secret("deadlockKeyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures { compose = true }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // Screenshots are for looking at, not for comparing: always write them.
                it.systemProperty("roborazzi.test.record", "true")
                it.maxHeapSize = "2g"
            }
        }
    }

    sourceSets["test"].resources.srcDir("../../crates/deadlock-core/tests/fixtures/remote")
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)
    implementation(libs.biometric)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    debugImplementation(libs.compose.ui.test.manifest)
}
