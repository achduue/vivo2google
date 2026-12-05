#!/usr/bin/env bash
# Rebuilds the APK for every tagged release into dist/<tag>/.
set -euo pipefail
cd "$(dirname "$0")"
rm -rf dist && mkdir -p dist
for tag in v1.00.0 v1.01.0 v1.04.0 v1.05.0 v1.06.0 v1.07.0; do
  echo "=== $tag"
  git checkout -q "$tag"
  bash build.sh > /tmp/dist_$tag.log 2>&1 || { echo "BUILD FAILED $tag"; git checkout -q main; exit 1; }
  mkdir -p "dist/$tag"
  cp build/vivo2google.apk "dist/$tag/vivo2google-$tag.apk"
  sha256sum "dist/$tag/vivo2google-$tag.apk" > "dist/$tag/SHA256SUMS"
  echo "  ok $(stat -c%s "dist/$tag/vivo2google-$tag.apk") bytes"
done
git checkout -q main
echo DONE
