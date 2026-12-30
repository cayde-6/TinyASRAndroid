english.pcm is a synthetic speech fixture generated locally using macOS say's
Samantha voice and the English sentence "The quick brown fox jumps over the lazy dog."
It is 16 kHz, mono, little-endian signed 16-bit PCM, with 0.75 s of trailing silence.
It is a functional regression fixture, not an accuracy benchmark.

russian.pcm uses the Milena voice and the phrase
"Привет, мир! Сегодня хороший день." with the same audio settings.

The optional, git-ignored context.pcm uses the Milena voice at 155 words/minute and invented sentence
"Разработчик запустил unit tests через Xcode, записал benchmark и отправил build в TestFlight."
Generate it locally on macOS with Scripts/make-context-fixture.sh (requires
Milena and ffmpeg). It uses the same text, voice, rate and signed 16-bit, 16 kHz,
mono little-endian PCM format as the mix06.wav fixture in TinyASRSwift.
The optional speech tests skip when it is absent. Do not redistribute the audio. It exercises
context biasing in selected-language file and streaming recognition. This
synthetic functional fixture is not evidence of human code-switch accuracy.
