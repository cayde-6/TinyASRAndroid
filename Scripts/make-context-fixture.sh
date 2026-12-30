#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
dest="$root/tinyasr/src/androidTest/assets/context.pcm"
temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT
# Run locally on macOS with the Russian Milena voice installed.
say -v Milena -r 155 -o "$temp/context.aiff" 'Разработчик запустил unit tests через Xcode, записал benchmark и отправил build в TestFlight.'
ffmpeg -nostdin -hide_banner -loglevel error -y -i "$temp/context.aiff" -ar 16000 -ac 1 -c:a pcm_s16le -f s16le "$temp/context.pcm"
mv "$temp/context.pcm" "$dest"
shasum -a 256 "$dest"
