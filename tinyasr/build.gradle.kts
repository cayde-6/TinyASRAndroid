plugins {
    id("com.android.library")
    id("maven-publish")
}
group = "dev.uagency"
version = "0.1.1"

android {
    namespace = "dev.uagency.tinyasr"
    compileSdk { version = release(37) }
    ndkVersion = "28.2.13676358"
    defaultConfig {
        minSdk = 23
        aarMetadata { minCompileSdk = 23 }
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets["main"].jniLibs.directories.add(rootProject.file(".native/jniLibs").path)
    sourceSets["androidTest"].assets.directories.add(rootProject.file("Models").path)
    publishing { singleVariant("release") { withSourcesJar() } }
}

val nativeBuild = tasks.register<Exec>("buildTinyASRNative") {
    workingDir(rootProject.projectDir)
    commandLine("bash", "Scripts/build-native.sh")
    inputs.files(rootProject.file("Scripts/build-native.sh"), file("src/main/c/tinyasr_jni.c"))
    outputs.dir(rootProject.file(".native/jniLibs"))
}
tasks.named("preBuild") { dependsOn(nativeBuild) }

dependencies {
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("junit:junit:4.13.2")
}

afterEvaluate {
    publishing {
        repositories {
            maven {
                name = "staging"
                url = uri(layout.buildDirectory.dir("maven-repository"))
            }
        }
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                artifactId = "tinyasr"
                pom {
                    name.set("TinyASRAndroid")
                    description.set("Offline TinyASR speech recognition for Android.")
                    url.set("https://github.com/cayde-6/TinyASRAndroid")
                    licenses {
                        license {
                            name.set("Apache License 2.0")
                            url.set("https://www.apache.org/licenses/LICENSE-2.0")
                        }
                    }
                }
            }
        }
    }
}
