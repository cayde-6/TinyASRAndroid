#!/usr/bin/env bash
# Identical synthetic fixture generator to TinyASRSwift's benchmark.
set -euo pipefail
cd "$(dirname "$0")/.."
out="${1:-Benchmarks/fixtures/english.wav}"
mkdir -p "$(dirname "$out")"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
/usr/bin/say -v Samantha -r 155 -o "$tmp/english.aiff" -f Benchmarks/English.txt
/usr/bin/afconvert -f WAVE -d LEI16@16000 -c 1 "$tmp/english.aiff" "$tmp/english.wav"
mv "$tmp/english.wav" "$out"
echo "Fixture: $out"
shasum -a 256 "$out"
