#!/usr/bin/env bash
# Synthetic WAV and a pinned, unmodified CC BY 4.0 pack from anyspeech, for the
# instrumentation APK only. No learner audio or production assets are involved.
set -euo pipefail
root=app/src/androidTest/assets
mkdir -p "$root"
curl -fsSL --retry 3 --max-time 180 \
  https://github.com/z2846852/mywork/releases/download/voice-models-v1/VoicePhone-zipa-cr-small-500k.zip \
  -o "$root/zipa-test.zip"
echo "9dca759b0463f16260e59ac2d854201a77641aa643c978d35d94e14daaf9f107  $root/zipa-test.zip" | sha256sum -c -
if ! command -v espeak-ng >/dev/null; then
  sudo apt-get -qq update
  sudo apt-get -qq install -y espeak-ng
fi
espeak-ng -v en-us -s 140 -w "$RUNNER_TEMP/example.wav" "I have another question about the price."
python3 - "$RUNNER_TEMP/example.wav" "$root/zipa-test.wav" <<'PY'
import array,sys,wave
with wave.open(sys.argv[1],"rb") as src:
    rate = src.getframerate()
    assert src.getnchannels() == 1 and src.getsampwidth() == 2
    data = array.array("h", src.readframes(src.getnframes()))
samples = array.array("h", (data[i*rate//16000] for i in range(len(data)*16000//rate)))
with wave.open(sys.argv[2], "wb") as out:
    out.setparams((1,2,16000,0,"NONE","not compressed"))
    out.writeframes(samples.tobytes())
PY
