#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
LOCAL_RELEASE_DIR="${PROJECT_DIR}/local-release"
RELEASE_PROPERTIES="${LOCAL_RELEASE_DIR}/release.properties"
RELEASE_KEYSTORE="${LOCAL_RELEASE_DIR}/release.jks"
APK_PATH="${PROJECT_DIR}/app/build/outputs/apk/release/app-release.apk"
DIST_DIR="${PROJECT_DIR}/dist"
DIST_APK="${DIST_DIR}/aibrowser-v0.1.0-release.apk"

fail() {
    echo "Release build failed: $1" >&2
    exit 1
}

[[ -f "${RELEASE_PROPERTIES}" ]] || fail "missing local-release/release.properties"
[[ -f "${RELEASE_KEYSTORE}" ]] || fail "missing local-release/release.jks"

for property_name in RELEASE_STORE_PASSWORD RELEASE_KEY_ALIAS RELEASE_KEY_PASSWORD; do
    if ! grep -Eq "^[[:space:]]*${property_name}=.+" "${RELEASE_PROPERTIES}"; then
        fail "missing ${property_name} in local release properties"
    fi
done

SDK_DIR="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "${SDK_DIR}" && -f "${PROJECT_DIR}/local.properties" ]]; then
    SDK_DIR="$(sed -n 's/^[[:space:]]*sdk\.dir[[:space:]]*=[[:space:]]*//p' "${PROJECT_DIR}/local.properties" | tail -n 1)"
fi
[[ -n "${SDK_DIR}" && -d "${SDK_DIR}/build-tools" ]] || fail "Android SDK build-tools not found"

APKSIGNER="$(find "${SDK_DIR}/build-tools" -mindepth 2 -maxdepth 2 -type f -name apksigner -print | sort -V | tail -n 1)"
[[ -n "${APKSIGNER}" && -x "${APKSIGNER}" ]] || fail "apksigner not found"

cd "${PROJECT_DIR}"
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease --rerun-tasks

[[ -f "${APK_PATH}" ]] || fail "signed release APK was not produced"
"${APKSIGNER}" verify --verbose --print-certs "${APK_PATH}"

mkdir -p "${DIST_DIR}"
cp "${APK_PATH}" "${DIST_APK}"
shasum -a 256 "${DIST_APK}" > "${DIST_APK}.sha256"

echo "Release APK: ${DIST_APK}"
echo "SHA-256: ${DIST_APK}.sha256"
