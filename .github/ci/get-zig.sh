#!/usr/bin/env bash
# Puts the pinned Zig into a folder: get-zig.sh <folder>. Zig asks automated builds to use its mirrors; ziglang.org comes last. The hash decides, not the server.
set -euo pipefail
version=0.17.1; file="zig-x86_64-linux-$version.tar.xz"
hash=3581863e3cbcfd0fce0efc682ce7e9e93da96668a977791d356a26d2a7e9b17a
mirrors="${ZIG_MIRRORS:-https://pkg.hexops.org/zig https://zigmirror.hryx.net/zig https://zig.linus.dev/zig https://ziglang.org/download/$version}"
mkdir -p "$1"; cd "$1"
for mirror in $mirrors; do
  if curl -fsSL --retry 2 --connect-timeout 15 --max-time 180 -o "$file" "$mirror/$file" && echo "$hash  $file" | sha256sum --check --quiet; then
    tar -xJf "$file" --strip-components=1; rm "$file"
    echo "Zig $(./zig version) from $mirror"
    exit 0
  fi
  echo "not from $mirror"
done
echo "FAIL no server had the right file"; exit 1
