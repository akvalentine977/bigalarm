import java.util.Properties

// The phone app. Plan milestone 4, part A: it lists, adds, edits, duplicates and deletes alarms in
// its own copy of the shared database, through the same write path as the watch. It schedules and
// rings nothing yet and declares no permissions, receivers or services. It shares the watch app's
// application id and signing, so the two can later be one app on two devices.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Same optional release signing as the watch app (see app/build.gradle.kts): one keystore.properties
// at the repository root signs both, so both carry the same certificate. Without it, release builds
// are signed with the debug key.
val keystoreProperties: Properties? = rootProject.file("keystore.properties")
    .takeIf { it.exists() }
    ?.let { file -> Properties().also { props -> file.inputStream().use(props::load) } }

android {
    namespace = "com.akvalentine.bigalarm.phone"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.akvalentine.bigalarm"
        // Android 14. Chosen as a simple first target; to be checked against the owner's phone.
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    signingConfigs {
        keystoreProperties?.let { props ->
            create("release") {
                storeFile = rootProject.file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (keystoreProperties != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }
}

dependencies {
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)

    // The model and its rules, the Room database and the write path (AlarmActions), shared with
    // the watch. Room and coroutines come with it (api dependencies).
    implementation(project(":shared"))

    // The watch-phone link: the listener service that receives the watch's messages.
    implementation(libs.play.services.wearable)
    implementation(libs.androidx.fragment)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(composeBom)
    androidTestImplementation(libs.compose.ui.test.junit4)
    // Compose UI testing drives the screen through Espresso; only 3.7.0 and later run on Android 17
    // (the phone emulator and the owner's phone): older ones fail before any test starts.
    androidTestImplementation(libs.androidx.espresso.core.api37)
    // createComposeRule() hosts the screens under test in an empty activity this declares (debug only).
    debugImplementation(libs.compose.ui.test.manifest)
}
