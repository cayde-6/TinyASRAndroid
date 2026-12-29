# TinyASRAndroid performance benchmark

Measures the public Android Kotlin and JNI APIs, using an opt-in instrumentation APK that consumes the **Release AAR** built by `:tinyasr:assembleRelease`. The native Rust runtime is compiled with its upstream release profile. This is a performance microbenchmark, not a WER or accuracy evaluation.

## Reproduce

Requirements: Android SDK and NDK, JDK 21, Rust and a connected arm64-v8a or x86_64 Android device/emulator. The fixture generator additionally requires macOS with the Samantha voice installed (alternatively reuse an existing compatible WAV).

From the project root:

```sh
./Scripts/download-models.sh en-ru-uk
./Scripts/make-benchmark-fixture.sh
# Set ANDROID_SERIAL if multiple devices are connected, and ANDROID_HOME/JAVA_HOME as needed.
./Scripts/run-benchmark.sh
```

The fixture generation script uses exactly the same [synthetic text](English.txt), voice and audio conversion settings as the [TinyASRSwift benchmark](https://github.com/cayde-6/TinyASRSwift/tree/main/Benchmarks). To test the exact same audio bytes, copy Swift's generated `.build/benchmark/english.wav` into this repository at `Benchmarks/fixtures/english.wav`. Voice revisions and different machines can affect generated audio or duration. No model files or generated benchmark audio are committed.

The benchmark runner builds and installs a throwaway Release benchmark app and a separate Release test APK (locally signed with the normal debug key). It does not change the regular TinyASR library artifact. It runs the two thread configurations sequentially in separate fresh processes and writes one JSON report plus raw instrumentation log per configuration to `.benchmark-results/`. To customize: use `THREADS="1 4" REPEATS=5 CHUNK_MS=200` environment variables. The default model pack is `en-ru-uk`, the language is `en` and the fixed beam width is 4. The script requires exactly one connected Android device unless `ANDROID_SERIAL` explicitly selects one.

```sh
THREADS="1 4" REPEATS=5 CHUNK_MS=200 ./Scripts/run-benchmark.sh .benchmark-results
```

## Methodology

- **Load:** time to open the decompressed model and VAD files, parse them and initialize the native model including thread configuration. Measured 5 times; earlier models are closed, and the last loaded model is used for all recognition runs. File system caches are not flushed. Before measurement, fixture and model assets are extracted to the benchmark target app's private cache and hashed.
- **File recognition:** wall-clock time to construct a file recognizer, open and parse a mono 16 kHz PCM16 WAV, read/convert chunks to Float32 (4,096 frames), push them through the public Kotlin/JNI API, assemble words, finish and close the recognizer. The reader is intentionally restricted to this benchmark's PCM format; no general media decoding or resampling is included.
- **Streaming recognition:** wall-clock time to construct a session, feed the pre-decoded 16 kHz Float32 chunks as quickly as possible, process commit/replace events, finish and close. Low-CPU mode is disabled. Audio capture, real-time waits and audio decoding are not included. Each synchronous `push` is timed including Kotlin sample validation, JNI and JSON/event decoding; each run includes raw push timings plus min/median/p95/max. `finish` has its own measured latency.
- **First commit input time:** seconds of audio already fed by the first nonempty committed/replaced word event; this is **not** wall-clock microphone latency.
- **RTF (real-time factor):** wall-clock recognition seconds / audio duration, lower is faster. Speed multiplier is its reciprocal.
- **Memory:** Android guest process's `/proc/self/status` VmHWM (peak resident set in KiB, converted to bytes) and VmRSS just before model load. These include ART, test runner, fixture preparation, model loads and all warm-ups/runs, not the model itself or inference-only memory. If unavailable the corresponding JSON value is null. Android guest and host memory figures are separately labelled.

One file warm-up and one streaming warm-up are discarded. Five measured file/streaming runs alternate, creating fresh recognizers each time. Every file and streaming run must return nonempty words; no recognized transcript is printed, and word counts are provided only as a sanity check. Percentiles use nearest rank; the p95 of five total-runtime measurements is the maximum. The streaming push p95 uses all chunks within an individual run. Fixture and decompressed model SHA-256 hashes are recorded alongside all results.

For comparability of fixture/sampling settings, the native revision is the same as the Swift benchmark (`c2e03f26442ab2e4b9e14c3919a85eede2f86d84`) and the model pack revision is `0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239`. The Android and Swift wrappers have different audio front ends, and Android timings on an emulator must not be interpreted as physical handset performance or a controlled direct comparison of Android and Apple platforms.

## Example local results

Measured December 29, 2026 in Android Emulator 37.3.10 (arm64-v8a, Android 15/API 35, 4 virtual CPUs, 2.41 GiB guest memory) running on an Apple M1 Pro (10 CPU cores, 32 GiB RAM), arm64 macOS 27.3.1. Release TinyASRAndroid 0.1.2 AAR, native API v10; language `en`, beam width 4, 200 ms streaming chunks, same 35.1040625-second synthetic WAV and pinned English/Russian/Ukrainian model pack as the Swift benchmark. Each thread configuration has 5 measured samples per recognition mode, after one warm-up per mode.

| Metric | 1 native thread | 4 native threads |
|---|---:|---:|
| Model load median | 141.1 ms | 125.6 ms |
| File recognition median (min–max) | 0.994 s (0.980–1.031) | 0.471 s (0.467–0.475) |
| File RTF / speed | 0.02830 / 35.3× | 0.01343 / 74.5× |
| Streaming recognition median (min–max) | 12.446 s (12.326–12.518) | 7.956 s (7.926–7.978) |
| Streaming RTF / speed | 0.35454 / 2.82× | 0.22665 / 4.41× |
| Median of per-run median push latencies | 70.5 ms | 50.9 ms |
| Median of per-run p95 push latencies | 185.0 ms | 111.3 ms |
| Median finalization | 173.5 ms | 114.7 ms |
| First commit input time (all runs) | 5.4 s | 5.4 s |
| Guest process RSS before model load | 111.0 MiB | 110.8 MiB |
| Guest process peak RSS | 228.0 MiB | 243.9 MiB |

Raw reports (including every individual streaming chunk timing): [1 thread](results/m1-pro-android15-arm64-1.json), [4 threads](results/m1-pro-android15-arm64-4.json).

In the four-thread configuration, the file recognizer processed approximately 35 seconds of speech in 0.47 seconds, and the streaming recognizer consumed the same prerecorded speech in 7.96 seconds. There were 176 pushes per run. Even though the median per-run p95 was below 200 ms, 1 of 880 measured four-thread pushes exceeded the chunk interval (maximum 208.8 ms), and 32 of 880 one-thread pushes exceeded it (maximum 276.1 ms). These findings are not a hard real-time guarantee. All runs returned 99 file words and 98 committed streaming words; this is nonempty-output verification, **not** an accuracy/word-error-rate assessment.

**Emulator-only observation:** these are not physical Android handset results. The host was in ordinary shared use, with the configurations measured sequentially (1 thread before 4). No deliberate simultaneous compilation or other CPU-heavy benchmark was run, and there was no CPU affinity, thermal or background-load isolation. The Android guest process RSS is a different environment/statistic from macOS process memory and cannot be used to compare model memory across platforms. Battery use, real microphone latency, long recordings and transcription accuracy were not measured. Matching fixtures do not make this a controlled cross-platform performance comparison, because frontend implementations and hardware/runtime environments differ.

Fixture and model SHA-256 hashes match the Swift example exactly:

```text
10993fa78a9da1485491b13cd57b09e20f0076c9b6beba8771c13d354dccb4a2  english.wav
78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69  en-ru-uk.tzf
f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31  silero_vad.onnx
```
