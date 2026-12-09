#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEST="$ROOT/app/src/main/assets/runtime"
REPO="zhongluo3543/honk-android"
API="https://api.github.com/repos/$REPO/releases/latest"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

command -v curl >/dev/null
command -v python3 >/dev/null
command -v sha256sum >/dev/null
command -v readelf >/dev/null

curl -fsSL --retry 5 --retry-all-errors \
  -H "Accept: application/vnd.github+json" \
  -H "X-GitHub-Api-Version: 2022-11-28" \
  "$API" -o "$TMP/release.json"

python3 - "$TMP/release.json" "$TMP/assets.tsv" <<'PY'
import json, sys
data=json.load(open(sys.argv[1], encoding="utf-8"))
if data.get("draft") or data.get("prerelease"):
    raise SystemExit("Latest Core Release is not a stable published release")
assets={a["name"]:a["browser_download_url"] for a in data.get("assets",[])}
required=["honk-android-arm64","boxctl","boxbpf","config.example.dae","SHA256SUMS.txt"]
missing=[name for name in required if name not in assets]
if missing:
    raise SystemExit("Core Release is missing required assets: "+", ".join(missing))
with open(sys.argv[2],"w",encoding="utf-8") as f:
    for name in required:
        f.write(name+"\t"+assets[name]+"\n")
with open(sys.argv[2]+".tag","w",encoding="utf-8") as f:
    f.write(data.get("tag_name","unknown"))
PY

while IFS=$'\t' read -r name url; do
  curl -fsSL --retry 5 --retry-all-errors "$url" -o "$TMP/$name"
  test -s "$TMP/$name"
done < "$TMP/assets.tsv"

(cd "$TMP" && sha256sum --check SHA256SUMS.txt)

check_arm64_elf() {
  local binary="$1" header
  header="$(readelf -h "$binary")"
  grep -Eq 'Class:[[:space:]]+ELF64' <<<"$header"
  grep -Eq 'Machine:[[:space:]]+AArch64' <<<"$header"
}
check_arm64_elf "$TMP/honk-android-arm64"
check_arm64_elf "$TMP/boxctl"
check_arm64_elf "$TMP/boxbpf"

mkdir -p "$(dirname "$DEST")"
NEXT="$DEST.new"
rm -rf "$NEXT"
mkdir -p "$NEXT"
install -m 0755 "$TMP/honk-android-arm64" "$NEXT/honk-core"
install -m 0755 "$TMP/boxctl" "$NEXT/boxctl"
install -m 0755 "$TMP/boxbpf" "$NEXT/boxbpf"
install -m 0644 "$TMP/config.example.dae" "$NEXT/config.example.dae"
(
  cd "$NEXT"
  sha256sum honk-core boxctl boxbpf config.example.dae > SHA256SUMS
)
printf 'core_release_tag=%s\ncore_repository=%s\n' "$(cat "$TMP/assets.tsv.tag")" "$REPO" > "$NEXT/runtime-manifest.txt"

rm -rf "$DEST.old"
if [ -d "$DEST" ]; then mv "$DEST" "$DEST.old"; fi
mv "$NEXT" "$DEST"
rm -rf "$DEST.old"
echo "Verified and staged Core runtime from $REPO release $(cat "$TMP/assets.tsv.tag")"
