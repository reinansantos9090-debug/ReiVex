#!/usr/bin/env bash
# Check that the standalone ReiVex app identity and entry points are present.
set -euo pipefail
cd "$(dirname "$0")/.."

gradle="android/app/build.gradle.kts"
manifest="android/app/src/main/AndroidManifest.xml"
grep -Fq 'namespace = "com.reivex.browser"' "$gradle"
grep -Fq 'applicationId = "com.reivex.browser"' "$gradle"
grep -Fq 'com.reivex.browser.ReiVexApplication' "$manifest"
grep -Fq 'com.reivex.browser.downloads.DownloadBrowserActivity' "$manifest"
grep -Fq 'android:label="@string/app_name"' "$manifest"
python3 - "$manifest" <<'PYXML'
import sys
from xml.etree import ElementTree as ET
a = "{http://schemas.android.com/apk/res/android}"
app = ET.parse(sys.argv[1]).getroot().find("application")
home_name = "com.reivex.browser.dashboard.ReiVexHomeActivity"
home, = [activity for activity in app.findall("activity") if activity.get(a + "name") == home_name]
assert home.get(a + "exported") == "true"
assert home.get(a + "enabled", "true") == "true"

launchers = {}
for component in list(app.findall("activity")) + list(app.findall("activity-alias")):
    for intent in component.findall("intent-filter"):
        actions = {node.get(a + "name") for node in intent.findall("action")}
        categories = {node.get(a + "name") for node in intent.findall("category")}
        if "android.intent.action.MAIN" in actions and "android.intent.category.LAUNCHER" in categories:
            assert component.tag == "activity-alias"
            name = component.get(a + "name")
            assert name not in launchers, name
            launchers[name] = (
                component.get(a + "targetActivity"),
                component.get(a + "exported"),
                component.get(a + "enabled"),
                component.get(a + "icon"),
            )
assert launchers == {
    "com.reivex.browser.LauncherOfficial": (home_name, "true", "true", "@mipmap/ic_launcher"),
    "com.reivex.browser.LauncherBlack": (home_name, "true", "false", "@mipmap/ic_launcher_black"),
}, launchers
PYXML

if find android/app/src/main/kotlin -type f -print0 |
  xargs -0 grep -EIl 'com\.reianix\.reianix_local|com\.reiflix\.reiflix_local|ReiAnixAppDependencies|NativePlayerActivity|AniListAccountActivity' >/dev/null; then
  echo "ReiAnix-only app code remains in the ReiVex source tree." >&2
  exit 1
fi

echo "ReiVex app identity, platform launcher and browser entry point verified."
