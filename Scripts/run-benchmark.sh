#!/usr/bin/env bash
# Run on exactly one Android device/emulator, using the release AAR.
set -euo pipefail
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
ADB="$SDK/platform-tools/adb"
[[ -x "$ADB" ]] || { echo "Set ANDROID_HOME to an SDK with platform-tools." >&2; exit 1; }
if [[ -z "${ANDROID_SERIAL:-}" ]]; then
  count=$("$ADB" devices | awk 'NR>1 && $2=="device"{n++} END{print n+0}')
  [[ "$count" = 1 ]] || { echo "Connect one device or set ANDROID_SERIAL." >&2; exit 1; }
  ANDROID_SERIAL=$("$ADB" devices | awk 'NR>1 && $2=="device"{print $1}')
  export ANDROID_SERIAL
fi
out="${1:-.benchmark-results}"
mkdir -p "$out"
for f in Models/en-ru-uk.tzf Models/silero_vad.onnx Benchmarks/fixtures/english.wav; do
  [[ -f "$f" ]] || { echo "Missing fixture/model: $f; see Benchmarks/README.md" >&2; exit 1; }
done
./gradlew -PbenchmarkEnabled :benchmark:assembleRelease :benchmark:assembleReleaseAndroidTest --console=plain
"$ADB" install -r benchmark/build/outputs/apk/release/benchmark-release.apk
"$ADB" install -r benchmark/build/outputs/apk/androidTest/release/benchmark-release-androidTest.apk
for threads in ${THREADS:-1 4}; do
  "$ADB" shell am force-stop io.github.cayde6.tinyasr.benchmark
  "$ADB" shell am force-stop io.github.cayde6.tinyasr.benchmark.test
  # Start a fresh instrumented process for each thread configuration.
  "$ADB" shell am instrument -w -r \
    -e class io.github.cayde6.tinyasr.benchmark.TinyASRBenchmark \
    -e threads "$threads" -e repeats "${REPEATS:-5}" \
    -e chunkMs "${CHUNK_MS:-200}" -e language "${LANGUAGE:-en}" \
    io.github.cayde6.tinyasr.benchmark.test/androidx.test.runner.AndroidJUnitRunner \
    > "$out/$threads-threads.instrumentation.txt"
  python3 - "$out/$threads-threads.instrumentation.txt" "$out/$threads-threads.json" "$threads" "${REPEATS:-5}" <<'PY'
import json, platform, subprocess, sys
from pathlib import Path

source, output, thread_count, repeats = sys.argv[1:]
raw = Path(source).read_text()
prefix = "INSTRUMENTATION_STATUS: tinyasr_report="
reports = [json.loads(line[len(prefix):]) for line in raw.splitlines() if line.startswith(prefix)]
if len(reports) != 1 or "OK (1 test)" not in raw:
    raise SystemExit(f"Benchmark instrumentation failed: inspect {source}")
result = reports[0]
assert result["threads"] == int(thread_count)
assert len(result["modelLoadSeconds"]) == len(result["fileRuns"]) == len(result["streamingRuns"]) == int(repeats)
host = {"system": platform.system(), "release": platform.release(), "machine": platform.machine()}
if platform.system() == "Darwin":
    def sysctl(name):
        return subprocess.check_output(["sysctl", "-n", name], text=True).strip()
    host["cpu"] = sysctl("machdep.cpu.brand_string")
    host["memoryBytes"] = int(sysctl("hw.memsize"))
    host["logicalCpuCount"] = int(sysctl("hw.logicalcpu"))
    host["macosVersion"] = platform.mac_ver()[0]
# For a physical Android device these fields describe the orchestration computer,
# not the inference CPU. For an emulator, they describe the host.
result["orchestrationHost"] = host
Path(output).write_text(json.dumps(result, indent=2, sort_keys=True) + "\n")
print(f"Wrote {output}: {result['durationSeconds']:.3f}s input, "
      f"file median {result['fileSummarySeconds']['median']:.3f}s, "
      f"stream median {result['streamingSummarySeconds']['median']:.3f}s")
PY
done
