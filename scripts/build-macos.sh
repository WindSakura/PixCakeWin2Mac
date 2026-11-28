#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export PATH="$HOME/.cargo/bin:$PATH"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$HOME/.cache/pixcake-sync-target}"
if [[ -z "${JAVA_HOME:-}" ]]; then
  CANDIDATE="$(find "$HOME/.local/jdks" -maxdepth 3 -name "Home" -type d 2>/dev/null | head -n 1 || true)"
  if [[ -n "$CANDIDATE" ]]; then
    export JAVA_HOME="$CANDIDATE"
    export PATH="$JAVA_HOME/bin:$PATH"
  fi
fi

echo "==> 1/3 Building suqi8/coui wasmJs frontend on APFS cache..."
UI_STAGE="$HOME/.cache/pixcake-sync-ui-build"
mkdir -p "$UI_STAGE"
rsync -a --delete --exclude build --exclude dist --exclude .gradle "$ROOT/ui-coui/" "$UI_STAGE/"
(cd "$UI_STAGE" && ./gradlew wasmJsBrowserDistribution --no-daemon)
rm -rf "$ROOT/ui-coui/dist"
mkdir -p "$ROOT/ui-coui/dist"
cp -R "$UI_STAGE/build/dist/wasmJs/productionExecutable/." "$ROOT/ui-coui/dist/"

echo "==> 2/3 Running pure Rust pixcake-core tests..."
(cd "$ROOT" && cargo test -p pixcake-core)

echo "==> 3/3 Building Tauri v2 macOS .app bundle..."
(cd "$ROOT/src-tauri" && cargo tauri build --bundles app)

echo ""
echo "Build complete!"
echo "Standard .app: $CARGO_TARGET_DIR/release/bundle/macos/PixCake Sync.app"
echo "Portable tip: place a 'portable' folder next to 'PixCake Sync.app' to store all config/backups beside the app."
