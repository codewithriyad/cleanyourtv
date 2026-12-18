#!/usr/bin/env bash
# Build ONE All-in-One APK: the CleanYourTV launcher with every add-on APK,
# every theme, and tools/examples/docs/tests/.github/root files (repo-files.zip)
# embedded in its assets. Nothing is omitted: if any add-on fails to build,
# this script names it and exits 1 instead of producing a partial APK.
#
# Usage:
#   BUILD_MODE=native bash build-all.sh   # JDK 17 + Android SDK 34 on this machine (CI)
#   bash build-all.sh                     # Docker mode via tools/docker-build.sh (Codespaces)
set -u
cd "$(dirname "$0")"
ROOT="$(pwd)"
MODE="${BUILD_MODE:-docker}"
ASSETS="launcher/app/src/main/assets/allinone"
rm -rf "$ASSETS" dist
mkdir -p "$ASSETS/addons" "$ASSETS/themes" dist
failed=""
count=0
addon_total=0

build_project() {
  project="$1"
  echo "===== BUILD: $project ====="
  if [ "$MODE" = "native" ]; then
    chmod +x launcher/gradlew "$project/gradlew" 2>/dev/null || true
    (cd "$project" && ./gradlew --no-daemon assembleRelease)
  else
    tools/docker-build.sh "$project" assembleRelease
  fi
}

for d in addons/*/; do
  name="$(basename "$d")"
  if [ ! -f "${d}settings.gradle" ] && [ ! -f "${d}settings.gradle.kts" ]; then
    echo "NO GRADLE PROJECT: addons/$name"
    failed="$failed addons/$name(no-gradle-project)"
    continue
  fi
  addon_total=$((addon_total+1))
  if build_project "addons/$name"; then
    apk="$(find "addons/$name/app/build/outputs/apk/release" -name '*.apk' 2>/dev/null | sort | head -n 1)"
    if [ -n "$apk" ] && [ -f "$apk" ]; then
      cp "$apk" "$ASSETS/addons/$name.apk"
      count=$((count+1))
      echo "OK: $name -> $ASSETS/addons/$name.apk"
    else
      echo "NO APK OUTPUT: addons/$name"
      failed="$failed addons/$name(no-apk-output)"
    fi
  else
    echo "BUILD FAILED: addons/$name"
    failed="$failed addons/$name"
  fi
done

# Every theme folder (with its config.json, wallpaper.jpg, wallpapers/, ...).
theme_total=0
for d in themes/*/; do
  [ -f "${d}config.json" ] || continue
  theme_total=$((theme_total+1))
  cp -r "$d" "$ASSETS/themes/$(basename "$d")"
done
# Theme docs at themes/ root are not themes; they ride in repo-files.zip below.

# Everything else in the repository, in full: tools, examples, docs, tests,
# .github, launcher source, add-on source, themes root docs and every root
# file. Only build outputs, venv, local.properties and the embedded assets
# themselves are excluded (they are generated, not repository content).
python3 - <<'PY'
import os, zipfile
skip_dirs = {".git", "build", "venv", "__pycache__", "dist", ".gradle"}
skip_paths = {"launcher/app/src/main/assets/allinone"}
out = "launcher/app/src/main/assets/allinone/repo-files.zip"
names = []
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for top in ["tools", "examples", "docs", "tests", ".github", "themes",
                "launcher", "addons"]:
        for base, dirs, files in os.walk(top):
            dirs[:] = [d for d in dirs
                       if d not in skip_dirs
                       and os.path.join(base, d) not in skip_paths]
            for f in sorted(files):
                if f == "local.properties":
                    continue
                p = os.path.join(base, f)
                if top == "themes" and os.path.dirname(p) != "themes":
                    continue  # theme folders are embedded separately, in full
                z.write(p); names.append(p)
    for f in sorted(os.listdir(".")):
        if os.path.isfile(f):
            z.write(f); names.append(f)
with open("dist/repo-files-list.txt", "w") as fh:
    fh.write("\n".join(names) + "\n")
print("repo-files.zip entries:", len(names))
PY

{
  echo "CleanYourTV All-in-One APK manifest"
  echo "add-on APKs embedded: $count of $addon_total"
  ls -1 "$ASSETS/addons" 2>/dev/null
  echo "themes embedded: $theme_total"
  ls -1 "$ASSETS/themes" 2>/dev/null
  echo "repo-files.zip: tools, examples, docs, tests, .github, launcher source, add-on source, themes docs, root files"
  cat dist/repo-files-list.txt
  echo "failed: ${failed:-none}"
} > "$ASSETS/MANIFEST.txt"
cp "$ASSETS/MANIFEST.txt" dist/BUILD-REPORT.txt

if [ -n "$failed" ] || [ "$count" -ne "$addon_total" ]; then
  echo "ERROR: not everything built. Failed:$failed (built $count of $addon_total add-ons)" >&2
  echo "No partial All-in-One APK was produced." >&2
  exit 1
fi

# Final single APK: launcher code + all embedded assets above.
if ! build_project launcher; then
  echo "ERROR: launcher build failed" >&2
  exit 1
fi
launcher_apk="$(find launcher/app/build/outputs/apk/release -name '*.apk' | sort | head -n 1)"
cp "$launcher_apk" dist/cleanyourtv-allinone.apk

# Verify the inside of the final APK against the repository counts.
python3 - "$addon_total" "$theme_total" <<'PY'
import sys, zipfile, hashlib
want_addons, want_themes = int(sys.argv[1]), int(sys.argv[2])
path = "dist/cleanyourtv-allinone.apk"
z = zipfile.ZipFile(path)
names = z.namelist()
addons = [n for n in names if n.startswith("assets/allinone/addons/") and n.endswith(".apk")]
themes = [n for n in names if n.startswith("assets/allinone/themes/") and n.endswith("/config.json")]
checks = {
    "addon_apks_inside": (len(addons), want_addons),
    "themes_inside": (len(themes), want_themes),
    "repo_files_zip": (1 if "assets/allinone/repo-files.zip" in names else 0, 1),
    "manifest": (1 if "assets/allinone/MANIFEST.txt" in names else 0, 1),
}
bad = []
lines = []
for k, (got, want) in checks.items():
    lines.append(f"{k}: {got} (expected {want})")
    if got != want:
        bad.append(k)
data = open(path, "rb").read()
lines.append(f"apk_size_bytes: {len(data)}")
lines.append(f"apk_sha256: {hashlib.sha256(data).hexdigest()}")
lines.append("addon list inside APK:")
lines += sorted(addons)
lines.append("theme list inside APK:")
lines += sorted(themes)
report = "\n".join(lines) + "\n"
print(report)
with open("dist/BUILD-REPORT.txt", "a") as fh:
    fh.write("\n--- APK internal verification ---\n" + report)
if bad:
    print("ERROR: APK internal count mismatch:", bad, file=sys.stderr)
    sys.exit(1)
PY
echo "DONE: dist/cleanyourtv-allinone.apk (add-ons $count/$addon_total, themes $theme_total)"
