#!/bin/sh
# Puts the landing page together, for .github/workflows/pages.yml and for a
# local look alike: the page, the pictures from docs/images, and WebP copies of
# the hero at three widths, so a phone doesn't download the 2520 px PNG. They
# are made here rather than committed because ReadmeScreenshots redraws the
# PNGs, and a committed copy would fall behind.
# Needs cwebp (the webp package), or ImageMagick built with WebP, and python3.
#
# The download links are pointed at the files of the latest release, whose
# names carry the version, so a static link would go stale. A link this cannot
# point opens the release page instead, which still works; the reason is
# printed. GITHUB_TOKEN, if set, is sent with the one API request.
# Run from the repository root; the page goes to build/site, or to $1.
set -eu
out=${1:-build/site}
case $out in "" | . | / | site | docs) echo "refusing to replace $out" >&2; exit 1 ;; esac

if command -v cwebp >/dev/null; then
  webp() { cwebp -quiet -q 82 -m 6 -resize "$2" 0 "$1" -o "$3"; }
elif im=$(command -v magick || command -v convert); then
  webp() { "$im" "$1" -resize "$2x" -quality 82 -define webp:method=6 "$3"; }
else
  echo "needs cwebp or ImageMagick" >&2; exit 1
fi

rm -rf "$out"
mkdir -p "$out"
cp -R site/. "$out"
rm "$out/assemble.sh"
cp -R docs/images "$out/images"

for theme in light dark; do
  for width in 840 1260 2520; do
    webp "docs/images/screenshots/hero-$theme.png" "$width" "$out/images/screenshots/hero-$theme-$width.webp"
  done
done

python3 - "$out/index.html" <<'PY'
import json, os, re, sys, urllib.request

PAGE = "https://github.com/AYastrebov/KVN/releases/latest"
API = "https://api.github.com/repos/AYastrebov/KVN/releases/latest"
# data-asset → the one file of the release that ends so.
SUFFIX = {"android-apk": ".apk", "macos-dmg": ".dmg", "windows-msi": ".msi", "linux-deb": ".deb", "linux-rpm": ".rpm"}

def warn(message):
    prefix = "::warning::" if os.environ.get("GITHUB_ACTIONS") else "warning: "
    print(prefix + message + "; the link opens the release page", file=sys.stderr)

path = sys.argv[1]
page = open(path, encoding="utf-8").read()
try:
    request = urllib.request.Request(API, headers={"Accept": "application/vnd.github+json"})
    if os.environ.get("GITHUB_TOKEN"):
        request.add_header("Authorization", "Bearer " + os.environ["GITHUB_TOKEN"])
    with urllib.request.urlopen(request, timeout=30) as response:
        release = json.load(response)
except Exception as error:
    warn(f"no latest release from {API} ({error})")
    sys.exit(0)

def point(match):
    asset = match.group(1)
    files = [a for a in release["assets"] if a["name"].endswith(SUFFIX.get(asset, "\0"))]
    if len(files) != 1:
        warn(f"{release['tag_name']} has {len(files)} files for {asset}")
        return match.group(0)
    return f'href="{files[0]["browser_download_url"]}" data-asset="{asset}"'

page = re.sub(r'href="' + re.escape(PAGE) + r'" data-asset="([a-z-]+)"', point, page)
open(path, "w", encoding="utf-8").write(page)
print(f"download links: {release['tag_name']}")
PY
