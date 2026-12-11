#!/bin/sh
# Puts the landing page together, for .github/workflows/pages.yml and for a
# local look alike: the page, the pictures from docs/images, and WebP copies of
# the hero at three widths, so a phone doesn't download the 2520 px PNG. They
# are made here rather than committed because ReadmeScreenshots redraws the
# PNGs, and a committed copy would fall behind.
# Needs cwebp (the webp package), or ImageMagick built with WebP.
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
