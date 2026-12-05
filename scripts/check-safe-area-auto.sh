#!/bin/bash
# Checks safe_area_insets auto on an emulator or device: opens each thomas-layouts
# modal/safe-area-auto-*.yml scene in the devapp's PreviewActivity, screenshots it,
# and runs thomas-layouts' scripts/check-safe-area-auto.mjs over the screenshots.
#
#   ./gradlew :devapp:installDebug
#   ANDROID_SERIAL=emulator-5554 bash scripts/check-safe-area-auto.sh [screenshot dir]
#
# The scenes and the checker come from the thomas-layouts commit in layouts.version; the scenes
# are pushed to the devapp, so it needn't bundle them. Needs node and adb. Exits non-zero when a
# scene doesn't land where conformance/safe-area-auto.yml says.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${1:-$REPO_ROOT/build/safe-area-auto}"
ADB="${ADB:-adb}"
APP=com.urbanairship.sample
PUSHED=/sdcard/Android/data/$APP/files/agent_layouts
REF="$(grep -v '^#' "$REPO_ROOT/layouts.version" | grep -v '^[[:space:]]*$' | head -1)"
LAYOUTS_REPO_URL="${LAYOUTS_REPO_URL:-https://github.com/urbanairship/thomas-layouts.git}"

# Resolved, as node resolves the checker's own path: under /var the checker would skip its run and pass.
LAYOUTS="$(cd "$(mktemp -d)" && pwd -P)"
trap 'rm -rf "$LAYOUTS"' EXIT
git -C "$LAYOUTS" init --quiet
git -C "$LAYOUTS" fetch --quiet --depth 1 "$LAYOUTS_REPO_URL" "$REF"
git -C "$LAYOUTS" checkout --quiet FETCH_HEAD
npm --prefix "$LAYOUTS" ci --silent

mkdir -p "$OUT"
"$ADB" shell mkdir -p "$PUSHED"
for scene in "$LAYOUTS"/modal/safe-area-auto-*.yml; do
  name="$(basename "$scene" .yml)"
  "$ADB" push "$scene" "$PUSHED/$name.yml" >/dev/null
  "$ADB" shell am force-stop "$APP"
  "$ADB" shell am start -W -n "$APP/com.urbanairship.devapp.thomas.PreviewActivity" --es layout_path "$name.yml" >/dev/null
  # Retakes the screenshot until the frame and its red bars are drawn, up to 20 seconds.
  for _ in $(seq 20); do
    sleep 1
    "$ADB" exec-out screencap -p > "$OUT/$name.png"
    node --input-type=module -e "
      const { measureScreenshot } = await import('$LAYOUTS/scripts/check-safe-area-auto.mjs')
      measureScreenshot('$OUT/$name.png')" 2>/dev/null && break
  done
  # Lets the enter transition finish once the frame is up.
  sleep 2
  "$ADB" exec-out screencap -p > "$OUT/$name.png"
done
"$ADB" shell am force-stop "$APP"

node "$LAYOUTS/scripts/check-safe-area-auto.mjs" "$OUT"
