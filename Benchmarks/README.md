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

For comparability of fixture/sampling settings, the native revision is the same as the Swift benchmark (`c2e03f26442ab2e4b9e14c3919a85eede2f86d84`) and the model pack revision is `0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239`. The Android and Swift wrappers have different audio front ends. Swift's file metric measures its public file API, including AVFoundation file open, decoding and conversion/resampling/downmixing; Android's public FileRecognizer accepts already decoded 16 kHz mono Float32 PCM. The Android benchmark includes a small WAV PCM16 reader/converter in the timed file path, but it does not include a general media decoder or resampler. Android timings on an emulator must not be interpreted as physical handset performance or a controlled direct comparison of Android and Apple platforms.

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

## Constrained Android emulator profile

To investigate limited CPU/RAM availability, a separate temporary ARM64 Android 15/API 35 AVD was created with **2 virtual CPUs**, a 720×1280 display and requested RAM of 2048 MiB. Android Emulator 37.3.10 enforces a minimum of 2560 MiB for this image; the actual guest reported 2,532,240 KiB (2.41 GiB). The existing AVD was not modified.

To reproduce on an isolated emulator (with the Android 15 ARM64 system image installed), create a temporary AVD directory and launch it with only two cores. Choose a free emulator port; the example uses 5562. Use the same pinned model files and speech fixture as above.

```sh
export ANDROID_AVD_HOME="$(mktemp -d)"
printf 'no\n' | "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd \
  -n TinyASR_Budget_API35 -k 'system-images;android-35;default;arm64-v8a' \
  -p "$ANDROID_AVD_HOME/TinyASR_Budget_API35.avd" -d pixel_4
# Match the measured temporary AVD's lower-resolution profile:
python3 - "$ANDROID_AVD_HOME/TinyASR_Budget_API35.avd/config.ini" <<'PYTHON'
from pathlib import Path
import sys
p = Path(sys.argv[1])
s = p.read_text()
for old, new in [
    ("hw.lcd.width=1080", "hw.lcd.width=720"),
    ("hw.lcd.height=2280", "hw.lcd.height=1280"),
    ("hw.lcd.density=440", "hw.lcd.density=320"),
    ("hw.cpu.ncore=4", "hw.cpu.ncore=2"),
]:
    s = s.replace(old, new)
p.write_text(s)
PYTHON
"$ANDROID_HOME/emulator/emulator" -avd TinyASR_Budget_API35 \
  -port 5562 -cores 2 -memory 2048 -no-snapshot-load -no-snapshot-save \
  -no-boot-anim -no-window -no-audio -gpu swiftshader_indirect
# In a separate terminal after boot:
ANDROID_SERIAL=emulator-5562 THREADS="1 2" REPEATS=5 CHUNK_MS=200 \
  ./Scripts/run-benchmark.sh .benchmark-results/budget-2vCPU
```

This profile constrains the number of available guest CPU cores and uses the emulator's actual limited guest RAM. **It does not emulate the clock speed, memory bandwidth, microarchitecture, thermal behavior or battery characteristics of a budget Android SoC.** Android's background memory reclamation and app competition were not artificially stressed. A physical budget handset is necessary to establish actual latency, energy use and behavior under memory pressure. The first model-load sample represents first initialization in a fresh benchmark process after assets have been copied and hashed; those operations warm filesystem caches, so it is not a cold-disk load.

### Measured constrained-profile results (2026-12-29)

Same Apple M1 Pro 10-core/32 GiB host, same Release AAR and pinned model/fixture bytes, now with 2 online guest vCPUs and 2.41 GiB guest RAM. Sequential 1-thread then 2-thread configurations, five measured repeats per mode after warm-up. No intentional concurrent host compilation; normal shared desktop workloads remained active.

| Metric | 1 native thread | 2 native threads |
|---|---:|---:|
| First model load in fresh process | 134 ms | 140 ms |
| Model load median | 125 ms | 148 ms |
| File recognition median (min–max) | 1.046 s (1.033–1.617) | 0.686 s (0.651–0.750) |
| File RTF / speed | 0.02981 / 33.5× | 0.01953 / 51.2× |
| Streaming recognition median (min–max) | 13.012 s (12.944–13.204) | 9.909 s (9.703–9.974) |
| Streaming RTF / speed | 0.37066 / 2.70× | 0.28226 / 3.54× |
| Median of per-run median push latencies | 73.2 ms | 58.3 ms |
| Median of per-run p95 push latencies | 196.2 ms | 142.9 ms |
| Maximum single push latency | 429.6 ms | 195.5 ms |
| Chunks exceeding 200 ms | 41 / 880 (4.66%) | 0 / 880 (0%) |
| Median finalization latency | 203.6 ms | 134.2 ms |
| First commit input time (all runs) | 5.4 s | 5.4 s |
| Guest process RSS before model load | 111.2 MiB | 111.2 MiB |
| Guest process peak RSS | 227.9 MiB | 219.1 MiB |

Raw results with every timing: [2 vCPU / 1 native thread](results/m1-pro-android15-arm64-2vcpu-2560mb-1.json), [2 vCPU / 2 native threads](results/m1-pro-android15-arm64-2vcpu-2560mb-2.json).

Each run recognized 99 file words and 98 committed streaming words, with matching SHA-256 hashes to the above benchmark. Separately, **8/8 Android functional instrumentation tests passed on this same constrained AVD**, covering English file and streaming recognition, Russian file recognition, Unicode model paths and recognizer lifecycle/error handling.

The English/Russian/Ukrainian model and VAD total 40,461,808 bytes (38.59 MiB) on disk decompressed, separate from the 1.8 MiB release AAR. The reported RSS includes the full Android benchmark process and test runner, so the approximately 108–117 MiB difference from the initial process RSS is **not** an isolated model allocation measurement. RAM reclamation, background application competition and long recordings were not stress-tested.

The two-thread configuration had no observed 200 ms push deadline misses during this synthetic run. The one-thread configuration averaged faster than real time, but some individual chunks exceeded 200 ms, and a slower physical handset could exceed these deadlines more often. This demonstrates feasibility on a constrained **emulator** profile, not a guaranteed performance floor for low-end Android phones.
