#!/usr/bin/env bash
# Chaos step 1: Android's own monkey taps, swipes, rotates, presses back and home in the app at random, in rounds
# of fixed seeds (found failures stay found) and one new seed per run. Counts crashes, ANRs and a screen that no
# longer answers. Usage: chaos-monkey.sh <apk> [seed...]
# A failure prints its replay command, the same monkey line with its seed.
set -u
apk="$1"; shift
package=io.github.ilevs.peerlude
seeds="${*:-1 2 3}"
seeds="$seeds $(( $(date +%s) % 100000 ))"
events="${CHAOS_EVENTS:-1000}"
# 0 to 300 ms between events: short pauses catch races the happy path never hits.
flags="--throttle 300 --randomize-throttle --pct-syskeys 2 --pct-appswitch 5 --pct-rotation 5 --pct-nav 10 --pct-majornav 10"
flags="$flags --ignore-crashes --ignore-timeouts --ignore-security-exceptions --monitor-native-crashes -v"

adb install -r "$apk" > /dev/null || { echo "::error::The APK does not install"; exit 1; }
adb logcat -G 16M 2> /dev/null || true
crashes=0; anrs=0; stuck=0; done_events=0
for seed in $seeds; do
  echo "::group::Monkey seed $seed"
  adb shell monkey -p "$package" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1; sleep 5
  log="monkey-$seed.txt"
  adb shell monkey -p "$package" -s "$seed" $flags "$events" > "$log" 2>&1
  c=$(grep -c "// CRASH: $package" "$log"); a=$(grep -c "// NOT RESPONDING: $package" "$log")
  done_events=$((done_events + $(grep -o "Events injected: [0-9]*" "$log" | grep -o "[0-9]*$" || echo 0)))
  grep -A25 -E "// (CRASH|NOT RESPONDING): $package" "$log" | head -120
  # The monkey pulls the notification shade down, which then holds the focus: close it, as a user would.
  adb shell cmd statusbar collapse > /dev/null 2>&1 || adb shell service call statusbar 2 > /dev/null
  # The app must still answer: relaunched, its screen dumps within 15 s and shows its own package.
  adb shell monkey -p "$package" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1; sleep 5
  if ! timeout 15 adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 \
    || ! adb shell cat /sdcard/ui.xml | grep -q "package=\"$package\""; then
    echo "::error::Seed $seed: the app's screen does not answer after the monkey"
    adb shell dumpsys window | grep -E "mCurrentFocus|mFocusedApp"
    adb exec-out screencap -p > "screen-stuck-$seed.png"
    stuck=$((stuck + 1))
  fi
  [ $((c + a)) -gt 0 ] && echo "::error::Seed $seed: $c crashes, $a ANRs. Replay: adb shell monkey -p $package -s $seed $flags $events"
  crashes=$((crashes + c)); anrs=$((anrs + a))
  echo "::endgroup::"
done

for m in "chaos_events=$done_events" "chaos_crashes=$crashes" "chaos_anrs=$anrs" "chaos_stuck_ui=$stuck"; do
  echo "METRIC $m" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
done
monkey_ok=$((crashes + anrs + stuck))

# Step 2: chaos.py, an impatient user on two local albums, checks sound, the last pick and cuts. It reads the Russian
# texts, as install-check.sh does; the monkey may have changed any setting, so the app starts clean.
here="$(dirname "$0")"
adb root > /dev/null; adb wait-for-device
adb shell pm clear "$package" > /dev/null
adb shell setprop persist.sys.locale ru-RU
adb shell setprop ctl.restart zygote
sleep 10
adb wait-for-device
for _ in $(seq 60); do
  adb shell pm path android 2> /dev/null | grep -q package && adb shell dumpsys window | grep -q mCurrentFocus && break
  sleep 2
done
sleep 10
adb shell settings put system accelerometer_rotation 0
work="$(mktemp -d)"
# Distinct lengths, so the player bar's "played / length" names the track that plays.
hash_a="$(python3 "$here/make-test-torrent.py" "$work/a")"
hash_b="$(python3 "$here/make-test-torrent.py" "$work/b" "Второй альбом" "01 Гром.wav=70" "02 Град.wav=80")"
python3 "$here/seed.py" "$work/a/$hash_a.torrent" "$work/a/data" "$work/b/$hash_b.torrent" "$work/b/data" > seeder.log 2>&1 &
trap 'kill %1 2>/dev/null' EXIT
adb reverse tcp:6882 tcp:6882
python3 "$here/chaos.py" "${CHAOS_USER_SEEDS:-1,$(( $(date +%s) % 100000 ))}" "${CHAOS_USER_STEPS:-30}" "$hash_a" "$hash_b" \
  | tee chaos-user.txt | grep -v "^METRIC"
user_ok=${PIPESTATUS[0]}
grep "^METRIC" chaos-user.txt | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
[ "$monkey_ok" -eq 0 ] && [ "$user_ok" -eq 0 ]
