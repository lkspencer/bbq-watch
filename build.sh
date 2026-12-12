#!/usr/bin/env bash
# Build / test / install BBQ Watch.
#   ./build.sh test       unit tests (parser, trends, assignments)
#   ./build.sh apk        release APK -> ~/bbq-watch.apk (default)
#   ./build.sh install    build, then adb install to the watch
#                         (set BBQ_WATCH=<ip:port> when adb sees more than one device)
set -euo pipefail
cd -- "$(dirname -- "$0")"

export JAVA_HOME="${BBQ_JDK:-$HOME/jdk/jdk-17.0.19+10}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"

apk_out="$HOME/bbq-watch.apk"

build_apk() {
  ./gradlew --console=plain :app:testDebugUnitTest :app:assembleRelease
  cp app/build/outputs/apk/release/app-release.apk "$apk_out"
  echo "APK: $apk_out"
}

case "${1:-apk}" in
  test)
    ./gradlew --console=plain :app:testDebugUnitTest
    ;;
  apk)
    build_apk
    ;;
  install)
    # Only ever install on a watch: adb may also see a phone with wireless debugging on.
    target="${BBQ_WATCH:-}"
    if [[ -z "$target" ]]; then
      for serial in $(adb devices | awk 'NR > 1 && $2 == "device" { print $1 }'); do
        if [[ "$(adb -s "$serial" shell getprop ro.build.characteristics | tr -d '\r')" == *watch* ]]; then
          target="$serial"
          break
        fi
      done
    fi
    if [[ -z "$target" ]] || [[ "$(adb -s "$target" shell getprop ro.build.characteristics | tr -d '\r')" != *watch* ]]; then
      echo "No watch connected over adb (refusing to install on a phone). Connect the watch, e.g. adb connect <ip>:5555" >&2
      exit 1
    fi
    build_apk
    echo "Installing on $(adb -s "$target" shell getprop ro.product.model | tr -d '\r') ($target)"
    adb -s "$target" install -r "$apk_out"
    ;;
  *)
    echo "usage: $0 [test|apk|install]" >&2
    exit 2
    ;;
esac
