plugins {
    // AGP is supplied by the root project's Android library plugin.
    id("com.android.application")
}

android {
    namespace = "io.github.cayde6.tinyasr.benchmark"
    compileSdk { version = release(37) }
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "io.github.cayde6.tinyasr.benchmark"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // A throwaway benchmark APK, signed with the standard debug key so the
    // release instrumentation runner can be installed on a local device.
    buildTypes.getByName("release") {
        signingConfig = signingConfigs.getByName("debug")
        isMinifyEnabled = false
    }
    testBuildType = "release"
    sourceSets["androidTest"].assets.directories.add(rootProject.file("Models").path)
    sourceSets["androidTest"].assets.directories.add(rootProject.file("Benchmarks/fixtures").path)
}

dependencies {
    // Resolve the exact Release AAR rather than selecting a debug project variant.
    implementation(files(rootProject.file("tinyasr/build/outputs/aar/tinyasr-release.aar")).builtBy(":tinyasr:assembleRelease"))
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("junit:junit:4.13.2")
}
