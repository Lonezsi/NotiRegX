plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.notiregx.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.notiregx.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 11
        versionName = "1.2.4"
    }

    signingConfigs {
        // The NotiRegX key: the PC's debug keystore, so release APKs install over development builds
        // (and vice versa) without losing data. CI points NOTIREGX_KEYSTORE at a copy of it; named
        // explicitly because the Android plugin quietly makes a fresh debug key wherever it doesn't
        // find one, and phones refuse an update signed with another key.
        create("notiregx") {
            storeFile = file(System.getenv("NOTIREGX_KEYSTORE") ?: "${System.getProperty("user.home")}/.android/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("notiregx")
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
        unitTests.isIncludeAndroidResources = true
    }
    androidResources {
        // Lists the translated languages for Android's per-app language setting.
        generateLocaleConfig = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation(platform("androidx.compose:compose-bom:2024.09.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// ./gradlew testDebugUnitTest --tests '*JournalReplayTest*' -Pjournal=<absolute path to conversations.jsonl>
// replays a journal from the phone and writes app/build/journal-report.txt (see README).
tasks.withType<Test>().configureEach {
    val journal = project.findProperty("journal")?.toString()
    if (journal != null) {
        systemProperty("journal", file(journal).absolutePath)
        systemProperty("journal.report", layout.buildDirectory.file("journal-report.txt").get().asFile.absolutePath)
        outputs.upToDateWhen { false } // the same path can hold a newer journal
    }
}
