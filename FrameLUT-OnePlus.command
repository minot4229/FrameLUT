#!/bin/bash
# Reopen the local FrameLUT test device. Never select a connected physical phone.
set -eu
cd "$(dirname "$0")"
export ANDROID_HOME="${ANDROID_HOME:-$PWD/tools-local/sdk}"
if [[ -x "$PWD/tools-local/sdk/emulator/emulator" ]]; then
    export ANDROID_HOME="$PWD/tools-local/sdk"
fi
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
name=OnePlus_9_Pro_API_35
port=5584
export ANDROID_SERIAL=emulator-$port
if ! emulator -list-avds | grep -Fxq "$name"; then
    echo "Missing Android virtual device $name. See README.md."
    exit 1
fi
own_instance=false
if ! adb devices | grep -q "^$ANDROID_SERIAL[[:space:]]"; then
    options=(-avd "$name" -port "$port" -no-audio -no-boot-anim -no-snapshot)
    if [[ "${1:-}" == "--headless" ]]; then options+=(-no-window); fi
    mkdir -p build
    emulator "${options[@]}" >build/oneplus-emulator.log 2>&1 &
    emulator_pid=$!
    own_instance=true
fi
for ((t=0;t<120;t++)); do
    if [[ "$own_instance" == true ]] && ! kill -0 "$emulator_pid" 2>/dev/null; then
        tail -20 build/oneplus-emulator.log
        exit 1
    fi
    if [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then break; fi
    sleep 1
done
if [[ "$t" == 120 ]] || ! adb emu avd name | tr -d '\r' | grep -Fxq "$name"; then
    echo "Could not verify $name on port $port."
    exit 1
fi
if ! adb shell pm path studio.framelut | grep -q '^package:'; then
    adb install app/build/outputs/apk/debug/app-debug.apk
fi
adb shell am start -W -n studio.framelut/.MainActivity
if [[ "$own_instance" == true ]]; then wait "$emulator_pid"; fi
