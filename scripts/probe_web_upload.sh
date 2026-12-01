#!/usr/bin/env bash
set -euo pipefail

# 只读取 Debug 包的文件选择分流日志，不清空设备日志或修改应用状态。
if command -v adb >/dev/null 2>&1; then
  adb_bin="$(command -v adb)"
elif [[ -n "${ANDROID_HOME:-}" && -x "${ANDROID_HOME}/platform-tools/adb" ]]; then
  adb_bin="${ANDROID_HOME}/platform-tools/adb"
else
  printf '找不到 adb，请设置 ANDROID_HOME 或把 platform-tools 加入 PATH。\n' >&2
  exit 1
fi

printf '请先安装本次构建的 Debug 包，再打开网站依次点击“图片”“相机”“文件”。\n'
printf '观察 mode、imageOnly、capture；按 Ctrl-C 结束并回传这几行结果。\n'
printf '若“相机”的 capture=false，网站没有向 WebView 提供可区分的拍照信号。\n'
exec "$adb_bin" logcat -v time -s 'AIBrowserUpload:D' '*:S'
