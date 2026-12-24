// What the watch app and the phone app both need: the pure-Kotlin model and rules (core), the Room
// database (data) and scheduling (alarm). No manifest entries and no permissions of its own: each
// app declares the permissions it uses, so nothing watch-only reaches the phone through here.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.akvalentine.bigalarm.shared"
    compileSdk = 37

    defaultConfig {
        minSdk = 34
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Part of this module's API: AlarmDatabase is a RoomDatabase and the repository returns Flows.
    api(libs.room.runtime)
    api(libs.coroutines.android)
    ksp(libs.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
