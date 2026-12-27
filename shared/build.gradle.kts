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
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The migration tests build each released schema version from the checked-in JSON.
    sourceSets {
        getByName("androidTest") {
            assets.directories.add(file("schemas").path)
        }
    }
}

// Room writes the schema of each database version as JSON into schemas/, which is checked in, so
// a migration is tested against exactly the schema an installed app has.
ksp {
    arg("room.schemaLocation", file("schemas").path)
}

dependencies {
    // Part of this module's API: AlarmDatabase is a RoomDatabase and the repository returns Flows.
    api(libs.room.runtime)
    api(libs.coroutines.android)
    ksp(libs.room.compiler)
    // The watch-phone link's Play services side (GmsWearApi). Each app declares it too, for its
    // listener service.
    implementation(libs.play.services.wearable)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)

    androidTestImplementation(libs.room.testing)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
