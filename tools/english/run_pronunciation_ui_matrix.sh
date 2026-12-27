#!/usr/bin/env bash
# Candidate runner; never use a phone or personal emulator. No SDK downloads or GitHub data.
# Preinstall matching debug and androidTest APKs on a clean, offline orientation-locked emulator.
set -Eeuo pipefail
if [[ $# != 4 || ${REPLAY_DISPOSABLE_EMULATOR:-} != 1 ]]; then
  echo 'Usage: REPLAY_DISPOSABLE_EMULATOR=1 bash tools/english/run_pronunciation_ui_matrix.sh SERIAL APP_PACKAGE TEST_RUNNER OUT_DIR' >&2
  exit 2
fi
serial=$1 app=$2 runner=$3 out=$4
[[ $app =~ ^[a-zA-Z0-9_.]+$ && $runner =~ ^[a-zA-Z0-9_.]+/[a-zA-Z0-9_.]+$ ]] || exit 2
device=(adb -s "$serial")
shell() { "${device[@]}" shell "$@" | tr -d '\r'; }
[[ $(shell getprop ro.kernel.qemu) == 1 || $(shell getprop ro.boot.qemu) == 1 ]] || { echo 'Not an emulator; stopped.' >&2; exit 2; }
[[ $(shell pm list instrumentation) == *"instrumentation:$runner (target=$app)"* ]] || { echo 'APK/instrumentation mismatch.' >&2; exit 2; }
private=$(shell run-as "$app" pwd)
[[ $private == /data/user/*/"$app" || $private == /data/data/"$app" ]] || { echo 'Debug APK required.' >&2; exit 2; }
mkdir -p "$out"
old_size=$(shell wm size | sed -n 's/^Override size: //p')
old_density=$(shell wm density | sed -n 's/^Override density: //p')
restore() { shell wm density "${old_density:-reset}" >/dev/null; shell wm size "${old_size:-reset}" >/dev/null; }
trap restore EXIT
prefix=com.kienhoang.dualsubreplay.listening
classes="$prefix.PronunciationOverviewJourneyUiTest,$prefix.PronunciationNavigationQaUiTest,$prefix.PronunciationExpressionHoldUiTest"
for dp in 320 412; do
  height=1440; [[ $dp == 412 ]] && height=1680
  shell wm size "$((dp*2))x$height" >/dev/null
  shell wm density 320 >/dev/null
  stamp="replay-qa-$dp-$(date +%s)"
  shell run-as "$app" mkdir -p "cache/$stamp" >/dev/null
  # The instrumentation checks actual dp, writes full-window screenshots, and never selects a real recording.
  shell am instrument -w -e class "$classes" -e qaWidthDp "$dp" \
    -e additionalTestOutputDir "$private/cache/$stamp" "$runner" | tee "$out/$dp.log"
  "${device[@]}" exec-out run-as "$app" tar -cf - -C cache "$stamp" > "$out/$dp-screens.tar"
  tar -tf "$out/$dp-screens.tar" | grep -E "replay-overview-first-frame-${dp}dp\.png$" >/dev/null || {
    echo "Missing screenshot at the measured ${dp}dp viewport" >&2; exit 1; }
  grep -Eq 'OK \([1-9][0-9]* tests?\)' "$out/$dp.log" || { echo "Assertions did not all pass at ${dp}dp" >&2; exit 1; }
done
