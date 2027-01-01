# TinyASRAndroid

An independent Kotlin/JNI wrapper for Telegram's [TinyASR](https://github.com/dkaraush/tinyasr), for offline Android speech recognition. Companion to [TinyASRSwift](https://github.com/cayde-6/TinyASRSwift).

- Android API 23+, arm64-v8a and x86_64 (emulator).
- Quantized multilingual models (~30–38 MiB per compressed language pack, upstream figures; weights downloaded separately).
- Live streaming and recorded PCM recognition with typed events and word/character timestamps.
- The API v10 recognizer requires an explicit language; an optional spoken language identifier (`LanguageIdentifier`, upstream `tinylid`) is included. No network or microphone permission is built in.
- Java/Kotlin resource ownership via `Closeable`; independent recognizers retain their model until they are closed.
- No external inference dependencies; JNI links the upstream Rust runtime statically. A Kotlin 2.2+ compatible toolchain and Kotlin standard library are required.

## Quick Start

**TinyASRAndroid runs natively inside your Android application.** The Maven/AAR artifact contains compiled JNI libraries for Android, and Kotlin calls them directly. You do not need Python, Bash, a command-line tool or a Rust compiler on the phone, and consuming the published dependency does not compile Rust during your app build. The desktop helper scripts below are optional tools for preparing model files and reproducing tests.

To integrate it in an existing app, follow these three steps.

### 1. Install the dependency

The public Maven-format repository is hosted on this repository's `maven` branch.
No account, token or JitPack build is needed. It is a project-hosted Maven repository, not Maven Central.

In your app project's `settings.gradle.kts` (merge into its existing repositories):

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

In `app/build.gradle.kts`:

```kotlin
dependencies {
    implementation("io.github.cayde-6:tinyasr:0.3.0")
}
```

Kotlin/Java imports use `io.github.cayde6.tinyasr` (Java identifiers cannot contain a hyphen). If upgrading from 0.1.1, update the dependency and imports; do not include both library versions in the same application.

### 2. Provide the model files

Choose an upstream [language pack](https://huggingface.co/TelegramMessenger/TinyASR/tree/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models) and the compatible VAD model. For English, Russian and Ukrainian, v0.3.0 uses these two files:

- [en-ru-uk.tzf.gz](https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/en-ru-uk.tzf.gz) — decompress to `en-ru-uk.tzf`.
- [silero_vad.onnx.gz](https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/silero_vad.onnx.gz) — decompress to `silero_vad.onnx`.

The decompressed files together are about 38.6 MiB. The model is **not embedded** in the Maven/AAR artifact and TinyASRAndroid does not download it automatically. Your app can:

- bundle the decompressed model files in `app/src/main/assets/tinyasr/` and copy them once to a versioned directory in `context.filesDir`; or
- download, verify, decompress (e.g. with Java’s `GZIPInputStream`) and cache the files itself on first use.

The native model loader takes regular local file paths, not an Android asset name or a URL. For a verified first-use asset-copy implementation, see the optional [developer verification tutorial](#developer-verification-tutorial). Users should not have to run any scripts on their devices.

### 3. Run recognition in Kotlin

Once the app has provided the two local model files and converted the audio to PCM, use the native API on a background thread or worker dispatcher.

```kotlin
import android.content.Context
import io.github.cayde6.tinyasr.Model
import io.github.cayde6.tinyasr.Word
import java.io.File

fun transcribePcm(context: Context, pcmChunks: Iterable<FloatArray>): String {
    // Your app has already copied/downloaded the two decompressed files here.
    val directory = File(context.filesDir, "tinyasr/0.3.0")
    val asr = File(directory, "en-ru-uk.tzf")
    val vad = File(directory, "silero_vad.onnx")

    return Model(asr, vad).use { model ->
        model.makeFileRecognizer(language = "en").use { recognizer ->
            val words = mutableListOf<Word>()
            for (pcm in pcmChunks) words += recognizer.push(pcm)
            words += recognizer.finish()
            Word.render(words)
        }
    }
}
```

**Audio input:** each `FloatArray` must contain mono 16 kHz PCM samples, finite and normalized to `[-1, 1]`. Feed bounded chunks (e.g. 3,200 samples = 200 ms) rather than a whole long recording. Android apps can use AudioRecord for microphone capture and their own MediaExtractor/MediaCodec + conversion/resampling pipeline for recorded media. PCM16 samples can be converted with `sample / 32768f`.

The library does not decode arbitrary MP3/AAC/video or resample input itself. For a complete tested WAV example, including preparing the model files and copying them from Android assets, see [Copy assets and transcribe a WAV](#copy-assets-and-transcribe-a-wav).

## Live recognition

The streaming API also runs natively and accepts the same 16 kHz mono Float32 PCM. Your app captures audio with Android's AudioRecord (with its own `RECORD_AUDIO` permission), converts PCM16 if needed, and feeds the chunks to a recognizer on a worker thread:

```kotlin
import io.github.cayde6.tinyasr.Model
import io.github.cayde6.tinyasr.RecognitionEvent

fun recognizeLive(
    model: Model,
    microphoneChunks: Iterable<FloatArray>,
    onEvents: (List<RecognitionEvent>) -> Unit
) {
    model.makeStreamingRecognizer(language = "en").use { stream ->
        for (pcm in microphoneChunks) onEvents(stream.push(pcm))
        onEvents(stream.finish())
    }
}
```

The event callback receives `Commit` (append final words), `Replace` (replace previously committed words), `Partial` (show provisional open/tail words) and `EndOfUtterance` (pause/end-of-turn estimate), plus `Unknown` for forward-compatible events. Handle UI updates on the main thread.

Your app owns microphone permission, capture, audio conversion, cancellation and model download/storage lifecycle. All inference calls are synchronous; the app decides how to schedule them. Reuse a loaded Model where appropriate. `close()` is idempotent; `finish()` can be called only once. Closing a model prevents creating new recognizers but does not invalidate existing recognizers. Close all recognizers to release native model memory. Calls on one recognizer are serialized; do not mutate the PCM array while a call is running. Different recognizers may share a model. Optional model constructor parameters: paragraph file and native worker count (default 1). See `model.languages` and `model.chunkMs`.

## Spoken language identification (tinylid)

The library also exposes upstream `tinylid` (78 languages, ~3.9 MB model) to detect the language of mono 16 kHz float PCM in `[-1, 1]`. The identifier uses the supplied Silero VAD to ignore silence/noise and considers the first 30 seconds of audio. The `tinylid.bin` model (upstream `models/tinylid.bin.gz`, separate from the v10 ASR pack) must be provided by the app just like the ASR and VAD files.

```kotlin
import io.github.cayde6.tinyasr.LanguageIdentifier

val candidates = listOf("en", "it", "es")
LanguageIdentifier(lidModelFile, vadFile).use { identifier ->
    val detected = identifier.detect(pcm16k, candidates)
    if (detected != null) {
        model.makeStreamingRecognizer(detected.language).use { stream ->
            // push PCM and handle RecognitionEvents as usual
        }
    }
}
```

`detect` returns the likeliest candidate with its probability, or `null` when no speech or no known candidate is found. Candidate codes are the same language codes used by TinyASR model packs, so `detected.language` can be passed directly to `makeFileRecognizer`/`makeStreamingRecognizer` (which still require one explicit language). The identifier is `Closeable`, calls are serialized, and inference runs synchronously on the calling thread. A few seconds of speech are recommended before calling `detect`; short or noisy utterances may be ambiguous, so callers can use the returned probability or retry with more audio.

## Context biasing (hotword hints)

**Explicit phrase lists are new in v0.3.0; text-based context remains compatible with v0.2.0.** Optional context is evaluated locally by the native decoder, not a separate language model or text replacement pass.

### Explicit word or phrase lists

Call before feeding audio on either recognizer:

```kotlin
model.makeStreamingRecognizer("ru").use { stream ->
    stream.setContextPhrases(listOf("Xcode", "Jetpack Compose", "TestFlight"))
    // Push PCM and finish normally.
}
model.makeFileRecognizer("ru").use { file ->
    file.setContextPhrases(listOf("Xcode", "TestFlight"), score = 1.3f)
    // Push PCM and finish normally.
}
```

Java: `recognizer.setContextPhrases(Arrays.asList("Xcode", "TestFlight"))`.
An empty list clears context; the last text or phrase-list setter replaces the previous mode.
Supply at most 64 non-blank, NUL-free entries. The native decoder may filter or skip entries;
the limit is not a promise that 64 phrases will be used. The default score is 1.3, and any
explicit score must be finite and positive. This biases the selected language, not a
translation or guaranteed transcription.

### Existing text-based hints

```kotlin
import io.github.cayde6.tinyasr.RecognitionContext

val hints = RecognitionContext.hotwords(listOf("Xcode", "Jetpack Compose", "TestFlight"))
model.makeFileRecognizer(language = "ru", context = hints).use { recognizer ->
    val words = mutableListOf<Word>()
    for (pcm in pcmChunks) words += recognizer.push(pcm)
    words += recognizer.finish()
    val transcript = Word.render(words)
}

// The same context API is available for streaming.
model.makeStreamingRecognizer(language = "ru", context = hints).use { stream ->
    // Use relevant metadata instead of (or in addition to) hotword hints.
    stream.setContext(RecognitionContext(
        title = "Engineering sync",
        description = "We are discussing SwiftUI and Kotlin.",
        caption = "TestFlight and release builds"
    ))
    // Passing null clears the session's context. Apply before the first push.
    stream.setContext(null)
    // Feed chunks as described above.
}
```

Context text can be supplied via `title` (highest priority), `caption` and `description`.
The `hotwords` helper sends terms as prioritized title text; native extraction filters out
common vocabulary and retains a bounded set of rare words/phrases that can be encoded.
A null `score` selects the pinned native default (1.3 per BPE token). An explicit
score must be positive and finite; stronger bias can introduce wrong guesses.
Embedded NUL is rejected. Context is per recognizer, may be replaced or cleared while active,
and applies to later decoding (streaming full-context re-decodes), not an immediate
rewrite of previously emitted words. Apply before the first audio chunk for consistent results.
An all-blank context also clears the hints. Finished or closed recognizers reject updates.

The recognizer still requires one explicit language (use `LanguageIdentifier` to detect it when needed); context biasing is **not** forced spelling, exact vocabulary injection or a guarantee that all supplied terms will be recognized.
The language pack and acoustic evidence still constrain transcription. For reliable app integration,
evaluate hints against your own representative audio.

A model-backed regression using the Russian synthetic sentence with English technical terms
verified that context restored canonical spellings (Xcode, Benchmark, TestFlight) in both file and
streaming modes on an API 35 arm64 emulator, and clearing context restored the original transcript.
This is a small, selected functional test, not a standalone multilingual accuracy or performance benchmark.

Java callers can use `RecognitionContext.hotwords(Arrays.asList("Xcode", "TestFlight"))`,
`model.makeFileRecognizer("ru", hints)`, `model.makeStreamingRecognizer("ru", hints)`
and `recognizer.setContext(null)` with the same ownership and validation rules.

## Use the AAR directly (alternative)

Instead of the Maven dependency, download `tinyasr-0.3.0.aar` from the [GitHub release](https://github.com/cayde-6/TinyASRAndroid/releases/tag/v0.3.0), put it in `app/libs/`, and add:

```kotlin
dependencies {
    implementation(files("libs/tinyasr-0.3.0.aar"))
}
```

A direct file dependency has no transitive dependency metadata. A Kotlin Android project normally already includes Kotlin stdlib; if it does not, add `implementation("org.jetbrains.kotlin:kotlin-stdlib:2.2.10")`. The AAR still does **not** contain model files. Follow the same model preparation and recognition steps in [Quick Start](#quick-start).

## Developer verification tutorial

**Optional: preparation runs on your development computer, not on the Android device.** This section provides a complete reproducible integration/smoke test using a small synthetic WAV and the v0.3.0 dependency. Skip it if your app already has a model distribution and audio-input pipeline.

First create an Android app using the Gradle dependency in [Quick Start](#quick-start). The following examples assume its module is named `app`, Android API 23+ and a Kotlin 2.2+ compatible toolchain.

### Prepare models and a sample WAV on the developer machine

From **your Android application project's root**, run these commands in Bash (Git, curl, gzip and Python 3 are needed):

```sh
HELPER="$(mktemp -d)"
git clone --branch v0.3.0 --depth 1 https://github.com/cayde-6/TinyASRAndroid.git "$HELPER"
bash "$HELPER/Scripts/download-models.sh" en-ru-uk

ASSETS=app/src/main/assets/tinyasr
mkdir -p "$ASSETS"
cp "$HELPER/Models/en-ru-uk.tzf" "$HELPER/Models/silero_vad.onnx" "$ASSETS/"

# The release includes synthetic speech in raw little-endian PCM16.
# Wrap it in a standard WAV container without changing the samples.
python3 - "$HELPER/tinyasr/src/androidTest/assets/english.pcm" "$ASSETS/sample.wav" <<'PY'
from pathlib import Path
import sys, wave
pcm = Path(sys.argv[1]).read_bytes()
assert pcm and len(pcm) % 2 == 0
with wave.open(sys.argv[2], "wb") as audio:
    audio.setnchannels(1)
    audio.setsampwidth(2)
    audio.setframerate(16000)
    audio.writeframes(pcm)
PY
```

The pinned helper downloads and **decompresses both** `en-ru-uk.tzf.gz` and `silero_vad.onnx.gz` from the pinned upstream model revision. Your three resulting assets should be:

```text
app/src/main/assets/tinyasr/
  en-ru-uk.tzf
  silero_vad.onnx
  sample.wav
```

The sample says “The quick brown fox jumps over the lazy dog.” Model and VAD together are about 38.6 MiB decompressed; the sample assets are bundled into your app only for this tutorial. Production apps can choose their own download/extraction/cache strategy instead.

### Copy assets and transcribe a WAV

Create `app/src/main/java/com/example/tinyasrquickstart/TinyASRQuickStart.kt`. The example copies the assets into app-private storage on first use because the native model loader expects normal file paths. It then reads a standard uncompressed WAV with signed little-endian PCM16, mono, 16 kHz and feeds bounded Float32 chunks to the file recognizer.

```kotlin
package com.example.tinyasrquickstart

import android.content.Context
import io.github.cayde6.tinyasr.Model
import io.github.cayde6.tinyasr.Word
import java.io.File
import java.io.RandomAccessFile

object TinyASRQuickStart {
    // One versioned directory for this model revision; app owns caching policy.
    @Synchronized
    private fun assetFile(context: Context, name: String): File {
        val directory = File(context.filesDir, "tinyasr/0.3.0")
        check(directory.isDirectory || directory.mkdirs())
        val destination = File(directory, name)
        if (destination.isFile && destination.length() > 0) return destination

        // Finish copying before installing the file, so an interrupted copy
        // does not leave a partial file at the final path.
        val temporary = File.createTempFile(name, ".tmp", directory)
        try {
            context.assets.open("tinyasr/$name").use { input ->
                temporary.outputStream().use { output -> input.copyTo(output) }
            }
            check(temporary.length() > 0)
            check(temporary.renameTo(destination)) { "Could not install $name" }
        } finally {
            temporary.delete()
        }
        return destination
    }

    // A small, strict reader for 16 kHz mono RIFF/WAVE PCM16 only.
    // Skips other RIFF chunks and validates encoding before reading samples.
    private fun forEachPcmChunk(file: File, consume: (FloatArray) -> Unit) {
        RandomAccessFile(file, "r").use { input ->
            fun tag() = ByteArray(4).also(input::readFully).toString(Charsets.US_ASCII)
            fun u16() = input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
            fun u32() = u16().toLong() or (u16().toLong() shl 16)

            require(tag() == "RIFF") { "Not a RIFF WAV" }
            val riffEnd = 8L + u32()
            require(riffEnd in 12L..input.length() && tag() == "WAVE")
            var formatFound = false
            while (input.filePointer + 8 <= riffEnd) {
                val id = tag()
                val size = u32()
                val start = input.filePointer
                require(size <= riffEnd - start) { "Truncated WAV chunk" }
                if (id == "fmt ") {
                    require(size >= 16)
                    val format = u16()
                    val channels = u16()
                    val rate = u32()
                    u32() // byte rate
                    val blockAlign = u16()
                    val bits = u16()
                    require(format == 1 && channels == 1 && rate == 16000L &&
                            blockAlign == 2 && bits == 16) {
                        "Expected PCM16 little-endian, 16 kHz, mono"
                    }
                    formatFound = true
                } else if (id == "data") {
                    require(formatFound && size > 0 && size % 2L == 0L)
                    var remaining = size / 2L
                    val bytes = ByteArray(3200 * 2)
                    while (remaining > 0) {
                        val frames = minOf(remaining, 3200L).toInt()
                        input.readFully(bytes, 0, frames * 2)
                        consume(FloatArray(frames) { i ->
                            val lo = bytes[i * 2].toInt() and 0xff
                            val hi = bytes[i * 2 + 1].toInt() shl 8
                            (lo or hi).toShort() / 32768f
                        })
                        remaining -= frames
                    }
                    return
                }
                input.seek(start + size + size % 2L)
            }
            error("Missing WAV data chunk")
        }
    }

    // Synchronous I/O and inference: call on a worker thread.
    fun transcribeSample(context: Context): String {
        val asr = assetFile(context, "en-ru-uk.tzf")
        val vad = assetFile(context, "silero_vad.onnx")
        val wav = assetFile(context, "sample.wav")

        return Model(asr, vad).use { model ->
            model.makeFileRecognizer(language = "en").use { recognizer ->
                val words = mutableListOf<Word>()
                forEachPcmChunk(wav) { pcm -> words += recognizer.push(pcm) }
                words += recognizer.finish()
                Word.render(words)
            }
        }
    }
}
```

For example, from your Activity or other app code launch a background task:

```kotlin
Thread {
    val text = com.example.tinyasrquickstart.TinyASRQuickStart.transcribeSample(applicationContext)
    android.util.Log.i("TinyASR", text)
}.start()
```

This sample reader intentionally accepts **RIFF/WAVE PCM format 1, 16 kHz mono signed 16-bit little-endian** only. TinyASRAndroid does not decode arbitrary MP3, AAC, stereo WAV or resample audio. Use your app's media-decoding and resampling pipeline first (for example Android MediaCodec plus conversion), then pass mono 16 kHz finite Float32 samples in `[-1, 1]`. For a local file, an external converter such as ffmpeg can create compatible WAV:

```sh
ffmpeg -i recording.mp3 -ar 16000 -ac 1 -c:a pcm_s16le recording.wav
```

### Verify with a model-backed instrumentation test

In `app/build.gradle.kts`, add the test runner and dependencies if your app does not have them:

```kotlin
android {
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
}
dependencies {
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("junit:junit:4.13.2")
}
```

Create `app/src/androidTest/java/com/example/tinyasrquickstart/TinyASRQuickStartTest.kt`:

```kotlin
package com.example.tinyasrquickstart

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

class TinyASRQuickStartTest {
    @Test fun recognizesSample() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val text = TinyASRQuickStart.transcribeSample(context).lowercase()
        assertTrue("Unexpected transcript: $text",
            text.contains("quick") && text.contains("fox") && text.contains("dog"))
    }
}
```

Start a supported Android emulator/device and run:

```sh
./gradlew :app:connectedDebugAndroidTest
```

**Verified:** the complete tutorial code and instrumentation test above were built in a fresh consumer app against the previous v0.1.2 release and passed on an ARM64 Android 15 emulator, including first-use asset copying and a second run reusing the copied model files with Wi-Fi and mobile data disabled.

The test itself uses no microphone permission or internet access: it uses the downloaded model and packaged synthetic speech offline. Initial model/dependency downloads require network access. Your app owns first-run downloads (if you choose that distribution model), storage location, checksum/version validation, cache cleanup, background work, microphone permission and capture. For production, validate model downloads and install them atomically; the example only copies trusted bundled assets. Reuse a loaded Model for repeated recognition if appropriate, and close it when no longer needed.

## Build from source

Not required for an Android app using the published Maven dependency or AAR. These are maintainer/development-machine instructions for rebuilding the native package.

Requirements: JDK 21, Android SDK 37, NDK 28.2.13676358, Rust 1.101.0, Git, Bash and network access for initial configuration. The Gradle wrapper pins Gradle 9.8.1. Use the latest SDK manager naming if your installation requires `platforms;android-37.0` instead of `platforms;android-37`.

```sh
sdkmanager "platforms;android-37.0" "build-tools;37.0.0" "ndk;28.2.13676358"
export ANDROID_HOME=/path/to/Android/Sdk
./gradlew :tinyasr:assembleRelease
```

Gradle invokes `Scripts/build-native.sh`, which fetches the pinned upstream source, compiles both Rust Android targets, links JNI with NDK Clang and writes native libraries to `.native/jniLibs`. This directory is ignored by Git. The AAR is at `tinyasr/build/outputs/aar/tinyasr-release.aar`. Run `./gradlew :tinyasr:publishReleasePublicationToStagingRepository` to generate the Maven-format repository in `tinyasr/build/maven-repository`, or `./gradlew :tinyasr:publishReleasePublicationToMavenLocal` for the optional local Maven artifact `io.github.cayde-6:tinyasr:0.3.0`.

## Instrumentation tests

```sh
Scripts/download-models.sh en-ru-uk
# Optional on macOS (Milena TTS voice and ffmpeg required):
Scripts/make-context-fixture.sh
# Start an Android API 23+ emulator or connect a supported device first.
./gradlew :tinyasr:connectedDebugAndroidTest
```

Tests exercise native model load, supported languages, invalid language/PCM, streaming and file transcription using synthetic English and Russian speech, Unicode model paths, timed words, post-finish and resource lifetime. The context API tests validate scores and NUL rejection, Unicode JNI context, file/streaming context and clearing, per-recognizer lifecycle, and model-backed synthetic recognition. The two context speech regression tests optionally use a locally generated, git-ignored synthetic fixture; they skip if it is absent. The validation and lifecycle tests still run. Do not redistribute the generated voice audio. Models are test APK assets only, and never included in the release AAR. These are functional regression tests, not WER/accuracy measurements.

Initial release verification (2026-12-29): 8/8 instrumentation tests passed on the Android 15 (API 35) arm64 emulator on Apple silicon. The release AAR was built for both ABIs, and ELF LOAD segments were checked for 16 KiB alignment. A physical Android device and execution on x86_64 have not been tested.

Context API verification (2026-12-30, source build): 11/11 instrumentation tests passed with the optional fixture generated locally on an Android 15 (API 35) arm64 emulator on Apple silicon. Context improved canonical spellings in the selected mix06 synthetic fixture (2/5 → 5/5 terms in both file and streaming recognition), updating via the setter matched the constructor, clearing restored the baseline, and new recognizers were unaffected. The release AAR was rebuilt for both ABIs and JNI exports/16 KiB ELF LOAD alignment were verified. No physical device or x86_64 inference was tested.

## Performance benchmark

See [Android benchmark methodology, reproducible harness and measured reports](Benchmarks/README.md).
These measurements use the Release AAR and an Android emulator; they are not physical handset benchmarks.

## License

Apache-2.0; see [LICENSE](LICENSE) and [NOTICE](NOTICE). Upstream code is pinned to `c2e03f26442ab2e4b9e14c3919a85eede2f86d84` and the [models](https://huggingface.co/TelegramMessenger/TinyASR) to `0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239`. Model weights are licensed separately under Apache-2.0; Silero VAD is MIT. Rust standard library notices are in `ThirdParty/Rust`. This project is not affiliated with Telegram.
