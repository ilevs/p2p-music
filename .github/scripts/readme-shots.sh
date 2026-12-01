#!/usr/bin/env bash
# Temporary: README screenshots in English on a phone-sized emulator. Removed before merge.
set -u
here="$(dirname "$0")"
package=io.github.ilevs.peerlude
tap() { python3 "$here/tap.py" "$@"; }
has() { adb shell uiautomator dump /sdcard/ui.xml > /dev/null; adb shell cat /sdcard/ui.xml | grep -q "$1"; }
wait_for() { for _ in $(seq "$2"); do has "$1" && return 0; sleep 1; done; echo "Not seen: $1"; return 1; }
shot() { adb exec-out screencap -p > "raw-screens/$1.png"; echo "shot $1"; }
texts() { adb shell cat /sdcard/ui.xml | grep -oE '(text|content-desc)="[^"]+"' | head -40; }
mkdir -p raw-screens
adb shell settings put system time_12_24 24
adb install -r "$1" || exit 1
adb shell monkey -p "$package" -c android.intent.category.LAUNCHER 1
wait_for 'Who do you listen to' 30 || texts
pick() {
  tap "Find an artist"; sleep 1
  adb shell input keyevent 123 $(printf '67 %.0s' $(seq 40))
  adb shell input text "$1"
  adb shell dumpsys input_method | grep -q "mInputShown=true" && adb shell input keyevent 4
  for _ in $(seq 30); do
    sleep 1
    adb shell uiautomator dump /sdcard/ui.xml > /dev/null
    found=$(adb shell cat /sdcard/ui.xml | grep -o "text=\"$2\"" | wc -l)
    in_field=$(adb shell cat /sdcard/ui.xml | grep -o "text=\"$2\"[^>]*class=\"android.widget.EditText\"" | wc -l)
    [ "$found" -gt "$in_field" ] && tap "=$2" $((found - 1)) > /dev/null && return 0
  done
}
pick "Pink%sFloyd" "Pink Floyd"
pick "Radiohead" "Radiohead"
tap "Done (" || texts
sleep 8; shot vibe-idle
tap "=Listen"; wait_for 'content-desc="Pause"' 120; sleep 10; shot vibe
tap "=Pause"
find_album() {
  tap "=Search"; sleep 1
  tap "Search field"
  adb shell input keyevent 123 $(printf '67 112 %.0s' $(seq 60))
  adb shell input text "$1"
  tap "=Find"
  for i in $(seq 60); do
    sleep 1
    [ $((i % 15)) -eq 0 ] && tap "=Find" > /dev/null
    has "text=\"$2\"" || continue
    sleep 3; tap "$2" && break
  done
}
find_album "Radiohead%sOK%sComputer" "Radiohead · 1997"; sleep 10; adb shell input keyevent 4; sleep 2
find_album "Pink%sFloyd%sThe%sDark%sSide%sof%sthe%sMoon" "Pink Floyd · 1973"
for _ in $(seq 120); do
  sleep 1
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null
  track="$(adb shell cat /sdcard/ui.xml | grep -oE 'content-desc="Track [0-9]+\. [^"]*"' | sed -n 4p | sed 's/^content-desc="//; s/"$//')"
  [ -n "$track" ] && tap "$track" > /dev/null && break
done
wait_for 'content-desc="Pause"' 120
tap "Add to my albums" || texts
sleep 8; shot album
tap "Open the player"; sleep 25; shot player
tap "Expand the lyrics" && { sleep 3; shot lyrics-full; tap "Collapse the lyrics"; sleep 2; }
tap "=Pink Floyd"; sleep 15; shot artist
adb shell input keyevent 4; sleep 2
tap "=Search"; sleep 3
adb shell input keyevent 4; sleep 2
tap "=Search"; sleep 10; shot search
tap "=Library"; sleep 8; shot library
tap "=My vibe"; sleep 5; shot vibe-after
ls -la raw-screens
