#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${PROJECT_DIR}"

PACKAGE_NAME="$(date +%Y%m%d).zip"

# 使用 git 跟踪文件集合打包交接所需代码，排除本地构建产物和敏感文件。
zip -r "${PACKAGE_NAME}" \
    app/src \
    app/build.gradle.kts \
    app/proguard-rules.pro \
    app/lint.xml \
    build.gradle.kts \
    settings.gradle.kts \
    gradle.properties \
    gradlew \
    gradlew.bat \
    gradle/wrapper \
    scripts \
    docs \
    README.md \
    KNOWN_ISSUES.md \
    TESTING.md \
    .github \
    -x "*.iml" \
    "app/build/*" \
    ".gradle/*" \
    "**/.gradle/*" \
    "build/*" \
    "dist/*" \
    "local-release/*"

echo "handoff package: ${PACKAGE_NAME}"
