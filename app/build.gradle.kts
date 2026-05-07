plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.montathir.android"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.montathir.android"
        // T (Android 13). Raised from O after we hit the per-app
        // locale change reliability ceiling on older releases:
        // `AppCompatDelegate.setApplicationLocales(...)` only routes
        // through the system `LocaleManager` on API 33+; older
        // releases got a per-process override that didn't reliably
        // propagate to a `ComponentActivity` hosting Compose, so
        // picking a language in the UI silently failed to apply.
        // Raising the floor lets the system handle locale persistence,
        // recreation, and the per-app language entry under
        // Settings → Apps → Montathir → Language without back-port
        // workarounds. CLAUDE.md "SDK floor" rule documents the
        // policy.
        minSdk = 33
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false   // small app; keep dex readable for F-Droid review
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.security.crypto)
    implementation(libs.zxing.core)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.unifiedpush.connector) {
        // UnifiedPush pulls com.google.crypto.tink (JVM artifact) for
        // its message-encryption support. androidx.security:security-crypto
        // already brings tink-android, which is the Android-flavored
        // variant of the same library — and the two JARs ship duplicate
        // classes that fail dex merging. Exclude the JVM variant here
        // so only tink-android is on the classpath. Both Tink artifacts
        // are Apache-2.0 from the Tink crypto project; neither is
        // Google Play Services, so the no-GMS Gradle gate is unaffected.
        exclude(group = "com.google.crypto.tink", module = "tink")
    }

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockito.kotlin)
    testImplementation(libs.androidx.test.ext.junit)
    // Compose UI testing — picker/dialog rendering tests run on the
    // JVM via Robolectric instead of a device.
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// ----------------------------------------------------------------------
// No-GMS / no-Firebase regression gate.
//
// Montathir-android must work on devices without Google Play Services
// (GrapheneOS, LineageOS without GApps, /e/OS, Volla OS, F-Droid-only
// installs). To prove this contract is preserved, this task fails the
// build if any com.google.android.gms.* or com.google.firebase.*
// artifact lands on the runtime classpath — direct or transitive.
//
// Allowed: com.google.zxing.* (Apache-2.0 QR library, unrelated to GMS),
// google() Maven repository in settings.gradle.kts (delivers AndroidX,
// Kotlin, AGP — not GMS).
//
// Run via `./gradlew app:checkNoGoogleServices`. Hooked into `check`
// so it runs on every CI build.
// ----------------------------------------------------------------------
val forbiddenGroups = listOf(
    "com.google.android.gms",
    "com.google.firebase",
    "com.google.android.play",
    "com.google.mlkit",
)

tasks.register("checkNoGoogleServices") {
    group = "verification"
    description = "Fails if Google Play Services / Firebase artifacts appear on the runtime classpath."
    doLast {
        val cfg = configurations.getByName("releaseRuntimeClasspath")
        val offenders = cfg.resolvedConfiguration.resolvedArtifacts
            .map { it.moduleVersion.id }
            .filter { id -> forbiddenGroups.any { id.group.startsWith(it) } }
        if (offenders.isNotEmpty()) {
            val list = offenders.joinToString("\n  - ") { "${it.group}:${it.name}:${it.version}" }
            throw GradleException(
                "Montathir-android must work without Google Play Services. " +
                "Forbidden artifact(s) found on releaseRuntimeClasspath:\n  - $list\n\n" +
                "Either remove the dependency, or — if it's genuinely the only " +
                "way to ship a feature — open an issue to discuss declaring a " +
                "GMS-required build variant."
            )
        }
        logger.lifecycle("checkNoGoogleServices: clean — 0 GMS/Firebase/Play/MLKit artifacts on classpath")
    }
}

tasks.named("check") {
    dependsOn("checkNoGoogleServices")
}
