# TinyASRAndroid

An independent Kotlin/JNI wrapper for Telegram's [TinyASR](https://github.com/dkaraush/tinyasr), for offline Android speech recognition. Companion to [TinyASRSwift](https://github.com/cayde-6/TinyASRSwift).

- Android API 23+, arm64-v8a and x86_64 (emulator).
- Quantized multilingual models (~30–38 MiB per compressed language pack, upstream figures; weights downloaded separately).
- Live streaming and recorded PCM recognition with typed events and word/character timestamps.
- The API v10 requires an explicit language; no network, automatic language detection, or microphone permission is built in.
- Java/Kotlin resource ownership via `Closeable`; independent recognizers retain their model until they are closed.
- No external inference dependencies; JNI links the upstream Rust runtime statically. A Kotlin 2.2+ compatible toolchain and Kotlin standard library are required.

## Gradle dependency

The public Maven-format repository is hosted on this repository's `maven` branch.
No account, token or JitPack build is needed. This is a project-hosted Maven repository, not Maven Central.

In `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://raw.githubusercontent.com/cayde-6/TinyASRAndroid/maven")
            content { includeGroup("io.github.cayde-6") }
        }
    }
}
```

In the app module:

```kotlin
dependencies {
    implementation("io.github.cayde-6:tinyasr:0.1.2")
}
```

Version 0.1.2 uses Maxim Egorov's personal GitHub Maven coordinates and a matching
Kotlin/Java namespace, `io.github.cayde6.tinyasr` (Java identifiers cannot contain a hyphen).
If upgrading from 0.1.1, update the dependency and imports; the existing 0.1.1 release
remains available. Do not include both library versions in a single application.

## Use the AAR directly

Download `tinyasr-0.1.2.aar` from the [GitHub release](https://github.com/cayde-6/TinyASRAndroid/releases), put it in the app module's `libs/`, and add:

```kotlin
dependencies {
    implementation(files("libs/tinyasr-0.1.2.aar"))
}
```

Model files are deliberately not bundled. To prepare the English/Russian/Ukrainian pack, run `Scripts/download-models.sh en-ru-uk`. Copy the decompressed `.tzf` and `.onnx` files to your application's private files directory. The script pins the model revision. The Android library only reads files supplied by the app; no automatic download or telemetry.

```kotlin
import io.github.cayde6.tinyasr.Model
import io.github.cayde6.tinyasr.Word
import java.io.File

val asr = File(context.filesDir, "en-ru-uk.tzf")
val vad = File(context.filesDir, "silero_vad.onnx")
val text = Model(asr, vad).use { model ->
    model.makeFileRecognizer(language = "en").use { recognizer ->
        val words = mutableListOf<Word>()
        // pcmChunks: Iterable<FloatArray>, 16 kHz mono, finite values in [-1, 1].
        for (pcm in pcmChunks) words += recognizer.push(pcm)
        words += recognizer.finish()
        Word.render(words)
    }
}
```

Use on a background dispatcher/thread, not the UI thread. Convert recorded audio to 16 kHz mono PCM float before passing it to the wrapper (e.g. Android MediaCodec and resampling, or your existing audio pipeline). To convert PCM16, use `sample / 32768f`. Push bounded chunks (e.g. 3,200 samples = 200 ms), not an entire long recording.

### Live recognition

```kotlin
import io.github.cayde6.tinyasr.RecognitionEvent

model.makeStreamingRecognizer(language = "en").use { stream ->
    fun handle(events: List<RecognitionEvent>) {
        events.forEach { event ->
            when (event) {
                is RecognitionEvent.Commit -> appendCommitted(event.words)
                is RecognitionEvent.Replace -> replaceCommitted(event.words)
                is RecognitionEvent.Partial -> showPartial(event.open + event.tail)
                is RecognitionEvent.EndOfUtterance -> onPause(event.at, event.probability)
                is RecognitionEvent.Unknown -> Unit
            }
        }
    }
    // Feed AudioRecord's 16 kHz mono samples, converted to FloatArray.
    for (pcm in microphoneChunks) handle(stream.push(pcm))
    handle(stream.finish())
}
```

The app owns microphone permission, capture, conversion, cancellation and UI updates. `close()` is idempotent; `finish()` can be called only once. Closing a model prevents creating new recognizers but does not invalidate existing recognizers. Close all recognizers to release native model memory. Calls on one recognizer are serialized; do not mutate the PCM array while a call is running. Different recognizers may share a model. All inference is synchronous. Optional model constructor parameters: paragraph file and native worker count (default 1). See `model.languages` and `model.chunkMs`.

## Build from source

Requirements: JDK 21, Android SDK 37, NDK 28.2.13676358, Rust 1.101.0, Git, Bash and network access for initial configuration. The Gradle wrapper pins Gradle 9.8.1. Use the latest SDK manager naming if your installation requires `platforms;android-37.0` instead of `platforms;android-37`.

```sh
sdkmanager "platforms;android-37.0" "build-tools;37.0.0" "ndk;28.2.13676358"
export ANDROID_HOME=/path/to/Android/Sdk
./gradlew :tinyasr:assembleRelease
```

Gradle invokes `Scripts/build-native.sh`, which fetches the pinned upstream source, compiles both Rust Android targets, links JNI with NDK Clang and writes native libraries to `.native/jniLibs`. This directory is ignored by Git. The AAR is at `tinyasr/build/outputs/aar/tinyasr-release.aar`. Run `./gradlew :tinyasr:publishReleasePublicationToStagingRepository` to generate the Maven-format repository in `tinyasr/build/maven-repository`, or `./gradlew :tinyasr:publishReleasePublicationToMavenLocal` for the optional local Maven artifact `io.github.cayde-6:tinyasr:0.1.2`.

## Instrumentation tests

```sh
Scripts/download-models.sh en-ru-uk
# Start an Android API 23+ emulator or connect a supported device first.
./gradlew :tinyasr:connectedDebugAndroidTest
```

Tests exercise native model load, supported languages, invalid language/PCM, streaming and file transcription using synthetic English and Russian speech, Unicode model paths, timed words, post-finish and resource lifetime. Models are test APK assets only, and never included in the release AAR. These are functional regression tests, not WER/accuracy measurements.

Initial release verification (2026-12-29): 8/8 instrumentation tests passed on the Android 15 (API 35) arm64 emulator on Apple silicon. The release AAR was built for both ABIs, and ELF LOAD segments were checked for 16 KiB alignment. A physical Android device and execution on x86_64 have not been tested.

## Performance benchmark

See [Android benchmark methodology, reproducible harness and measured reports](Benchmarks/README.md).
These measurements use the Release AAR and an Android emulator; they are not physical handset benchmarks.

## License

Apache-2.0; see [LICENSE](LICENSE) and [NOTICE](NOTICE). Upstream code is pinned to `c2e03f26442ab2e4b9e14c3919a85eede2f86d84` and the [models](https://huggingface.co/TelegramMessenger/TinyASR) to `0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239`. Model weights are licensed separately under Apache-2.0; Silero VAD is MIT. Rust standard library notices are in `ThirdParty/Rust`. This project is not affiliated with Telegram.
