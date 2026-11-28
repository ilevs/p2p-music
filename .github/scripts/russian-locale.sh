#!/usr/bin/env bash
# Switches the emulator's system language to Russian: the checks read the Russian texts, and emulators start in
# English, the app's default. Emulator images allow adb root; the framework restarts to apply the locale.
adb root > /dev/null; adb wait-for-device
adb shell setprop persist.sys.locale ru-RU
adb shell setprop ctl.restart zygote
sleep 10
adb wait-for-device
for _ in $(seq 60); do
  adb shell pm path android 2> /dev/null | grep -q package && adb shell dumpsys window | grep -q mCurrentFocus && break
  sleep 2
done
sleep 10
echo "System locale: $(adb shell getprop persist.sys.locale)"
