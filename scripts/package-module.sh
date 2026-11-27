#!/usr/bin/env bash
set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$PROJECT_ROOT"

TS_VERSION="${1:-}"
ARCH="${2:-arm64}"
if [ "$ARCH" = "amd64" ]; then
  MAGISK_ARCH="x64"
else
  MAGISK_ARCH="arm64"
fi

STAGE_DIR="$PROJECT_ROOT/build/module-stage-$ARCH"
DL_DIR="$PROJECT_ROOT/build/dl"
DIST_DIR="$PROJECT_ROOT/dist"

rm -rf "$STAGE_DIR"
mkdir -p "$STAGE_DIR/bin" "$DL_DIR" "$DIST_DIR"

if [ -z "$TS_VERSION" ]; then
  echo "[1/3] Querying latest stable Tailscale $ARCH version..."
  TS_VERSION="$(curl -fsSL https://pkgs.tailscale.com/stable/ | grep -oE "tailscale_[0-9.]+_${ARCH}\.tgz" | head -n1 | sed -E "s/tailscale_([0-9.]+)_${ARCH}\.tgz/\1/")"
fi

TGZ="tailscale_${TS_VERSION}_${ARCH}.tgz"
if [ ! -f "$DL_DIR/$TGZ" ]; then
  echo "[1/3] Downloading https://pkgs.tailscale.com/stable/$TGZ ..."
  curl -fsSL "https://pkgs.tailscale.com/stable/$TGZ" -o "$DL_DIR/$TGZ"
fi
tar -xzf "$DL_DIR/$TGZ" -C "$DL_DIR"

echo "[2/3] Assembling Magisk/KernelSU module ($ARCH)..."
cp -a module/. "$STAGE_DIR/"
cp "$DL_DIR/tailscale_${TS_VERSION}_${ARCH}/tailscaled" "$STAGE_DIR/bin/tailscaled"
cp "$DL_DIR/tailscale_${TS_VERSION}_${ARCH}/tailscale" "$STAGE_DIR/bin/tailscale"
printf '%s\n' "$MAGISK_ARCH" > "$STAGE_DIR/arch.txt"
sed -i.bak "s/^version=.*/version=v${TS_VERSION}/" "$STAGE_DIR/module.prop" && rm -f "$STAGE_DIR/module.prop.bak"
chmod 755 "$STAGE_DIR"/bin/* "$STAGE_DIR"/*.sh "$STAGE_DIR/META-INF/com/google/android/update-binary"

OUT_ZIP="$DIST_DIR/tailscale-daemon-v${TS_VERSION}-${ARCH}.zip"
rm -f "$OUT_ZIP"
echo "[3/3] Creating flashable zip: $OUT_ZIP ..."
(cd "$STAGE_DIR" && zip -qr9 "$OUT_ZIP" .)
echo "Module built: $OUT_ZIP ($(du -h "$OUT_ZIP" | cut -f1))"
