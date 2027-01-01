#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Build signed release arm64-v8a APK and install/update on connected Android device via adb.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export ANDROID_HOME="${ANDROID_HOME:-${HOME}/Android/Sdk}"
if [[ -z "${JAVA_HOME:-}" && -d "/usr/lib/jvm/java-17-openjdk" ]]; then
    export JAVA_HOME="/usr/lib/jvm/java-17-openjdk"
fi
export PATH="${ANDROID_HOME}/platform-tools:${PATH}"

KEYSTORE_PROPS="${ROOT_DIR}/keystore.properties"
LOCAL_PROPS="${ROOT_DIR}/local.properties"
APK_PATH="${ROOT_DIR}/app/build/outputs/apk/release/app-release.apk"

has_prop() {
    local key="$1"
    [[ -n "${!key:-}" ]] && return 0
    [[ -f "${KEYSTORE_PROPS}" ]] && grep -Eq "^[[:space:]]*${key}[[:space:]]*=[[:space:]]*[^[:space:]]+" "${KEYSTORE_PROPS}" && return 0
    [[ -f "${LOCAL_PROPS}" ]] && grep -Eq "^[[:space:]]*${key}[[:space:]]*=[[:space:]]*[^[:space:]]+" "${LOCAL_PROPS}"
}

if ! has_prop KEYSTORE_PASSWORD && ! has_prop RELEASE_STORE_PASSWORD; then
    cat >&2 <<'EOF'
ERROR: Release signing credentials are not configured.
Export KEYSTORE_FILE, KEYSTORE_PASSWORD, KEY_ALIAS, and KEY_PASSWORD, or copy
keystore.properties.example to keystore.properties (gitignored).
EOF
    exit 1
fi

echo "==> Building signed release APK (:app:assembleRelease)..."
(cd "${ROOT_DIR}" && ./gradlew :app:assembleRelease --no-daemon)

if [[ ! -f "${APK_PATH}" ]]; then
    echo "ERROR: Expected signed APK not found at ${APK_PATH}" >&2
    exit 1
fi

echo "==> Installing $(basename "${APK_PATH}") ($(du -h "${APK_PATH}" | cut -f1)) via adb..."
adb install -r "${APK_PATH}"

echo "==> Launching org.enpguard.app..."
adb shell am start -n org.enpguard.app/org.enpguard.app.MainActivity
