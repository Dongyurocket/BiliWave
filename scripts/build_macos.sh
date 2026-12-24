#!/usr/bin/env bash
# Build and package BiliWave macOS Tauri v2 release (.app + .dmg) and build manifest.
# Implements D-02 Option A (per-arch DMG: macos-aarch64 / macos-x64) and
# D-03 Option A (dual-tier signing: Developer ID + optional notarization, or ad-hoc).
set -euo pipefail

usage() {
  cat <<'EOF'
Usage: ./scripts/build_macos.sh [options]

Options:
  --target <triple>   Rust target triple: aarch64-apple-darwin or x86_64-apple-darwin
                      (defaults to host architecture inferred from `uname -m`)
  --output-dir <dir>  Output directory relative to repo root or absolute (default: dist)
  --skip-build        Skip `npm ci` / `npx tauri build` and package/verify existing build output
  -h, --help          Show this help message
EOF
}

TARGET=""
OUTPUT_DIR="dist"
SKIP_BUILD=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --target)
      [[ $# -ge 2 ]] || { echo "[error] --target requires a value" >&2; exit 1; }
      TARGET="$2"
      shift 2
      ;;
    --output-dir)
      [[ $# -ge 2 ]] || { echo "[error] --output-dir requires a value" >&2; exit 1; }
      OUTPUT_DIR="$2"
      shift 2
      ;;
    --skip-build)
      SKIP_BUILD=1
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "[error] Unknown argument: $1" >&2
      usage >&2
      exit 1
      ;;
  esac
done

if [[ -z "$TARGET" ]]; then
  HOST_ARCH="$(uname -m)"
  case "$HOST_ARCH" in
    arm64|aarch64)
      TARGET="aarch64-apple-darwin"
      ;;
    x86_64)
      TARGET="x86_64-apple-darwin"
      ;;
    *)
      echo "[error] Unsupported host architecture: $HOST_ARCH (pass --target explicitly)" >&2
      exit 1
      ;;
  esac
fi

case "$TARGET" in
  aarch64-apple-darwin)
    ARCH_LABEL="aarch64"
    MACHO_ARCH="arm64"
    ;;
  x86_64-apple-darwin)
    ARCH_LABEL="x64"
    MACHO_ARCH="x86_64"
    ;;
  *)
    echo "[error] Unsupported --target '$TARGET'. Expected aarch64-apple-darwin or x86_64-apple-darwin." >&2
    exit 1
    ;;
esac

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
DESKTOP_DIR="$REPO_ROOT/desktop"
ROOT_CARGO="$REPO_ROOT/Cargo.toml"
TAURI_CONF="$DESKTOP_DIR/src-tauri/tauri.conf.json"
TAURI_MACOS_CONF="$DESKTOP_DIR/src-tauri/tauri.macos.conf.json"

for required_file in "$ROOT_CARGO" "$TAURI_CONF" "$TAURI_MACOS_CONF"; do
  if [[ ! -f "$required_file" ]]; then
    echo "[error] Required file not found: $required_file" >&2
    exit 1
  fi
done

if ! command -v python3 >/dev/null 2>&1; then
  echo "[error] python3 is required by build_macos.sh" >&2
  exit 1
fi

# 1. Validate version alignment between root Cargo.toml, tauri.conf.json, and tauri.macos.conf.json
VERSION="$(python3 - "$ROOT_CARGO" "$TAURI_CONF" "$TAURI_MACOS_CONF" <<'PY'
import json
import re
import sys

cargo_path, tauri_conf_path, macos_conf_path = sys.argv[1:4]

cargo_version = None
in_ws_pkg = False
with open(cargo_path, "r", encoding="utf-8") as fh:
    for raw in fh:
        line = raw.strip()
        m_sec = re.match(r"^\[(.+)\]$", line)
        if m_sec:
            in_ws_pkg = (m_sec.group(1).strip() == "workspace.package")
            continue
        if in_ws_pkg:
            m_ver = re.match(r'^version\s*=\s*"([^"]+)"', line)
            if m_ver:
                cargo_version = m_ver.group(1)
                break

if not cargo_version:
    sys.stderr.write(f"[error] Unable to read [workspace.package].version from {cargo_path}\n")
    sys.exit(1)

with open(tauri_conf_path, "r", encoding="utf-8") as fh:
    tauri_conf = json.load(fh)
tauri_version = str(tauri_conf.get("version") or "").strip()
if tauri_version != cargo_version:
    sys.stderr.write(
        f"[error] Version mismatch: Cargo.toml={cargo_version} vs tauri.conf.json={tauri_version}\n"
    )
    sys.exit(1)

with open(macos_conf_path, "r", encoding="utf-8") as fh:
    macos_conf = json.load(fh)
if "version" in macos_conf and macos_conf["version"] is not None:
    macos_version = str(macos_conf["version"]).strip()
    if macos_version != cargo_version:
        sys.stderr.write(
            f"[error] Version mismatch: Cargo.toml={cargo_version} vs tauri.macos.conf.json={macos_version}\n"
        )
        sys.exit(1)

print(cargo_version)
PY
)"

if [[ "$OUTPUT_DIR" = /* ]]; then
  DIST_DIR="$OUTPUT_DIR"
else
  DIST_DIR="$REPO_ROOT/$OUTPUT_DIR"
fi
mkdir -p "$DIST_DIR"

echo "[build-macos] Version: $VERSION | Target: $TARGET ($ARCH_LABEL) | Output: $DIST_DIR"

# Sanitize optional Apple signing/notarization env vars before invoking Tauri bundler:
# GitHub Actions exports unset secrets as empty strings "", which can mislead Tauri v2 bundler.
for apple_var in APPLE_SIGNING_IDENTITY APPLE_ID APPLE_PASSWORD APPLE_TEAM_ID APPLE_CERTIFICATE APPLE_CERTIFICATE_PASSWORD; do
  if [[ -z "${!apple_var:-}" ]]; then
    unset "$apple_var"
  fi
done
if [[ -z "${APPLE_SIGNING_IDENTITY:-}" ]]; then
  unset APPLE_ID APPLE_PASSWORD APPLE_TEAM_ID
elif [[ -z "${APPLE_ID:-}" || -z "${APPLE_PASSWORD:-}" || -z "${APPLE_TEAM_ID:-}" ]]; then
  unset APPLE_ID APPLE_PASSWORD APPLE_TEAM_ID
fi

# 2. Build Tauri macOS bundles (.app and .dmg)
if [[ "$SKIP_BUILD" -eq 0 ]]; then
  pushd "$DESKTOP_DIR" >/dev/null
  if [[ ! -d "$DESKTOP_DIR/node_modules/@tauri-apps/cli" ]]; then
    if [[ -f "$DESKTOP_DIR/package-lock.json" ]]; then
      echo "[build-macos] Installing @tauri-apps/cli via npm ci..."
      npm ci
    else
      echo "[build-macos] Installing @tauri-apps/cli via npm install..."
      npm install
    fi
  fi

  echo "[build-macos] Running npx tauri build --config src-tauri/tauri.macos.conf.json --target $TARGET --bundles app,dmg..."
  npx tauri build --config src-tauri/tauri.macos.conf.json --target "$TARGET" --bundles app,dmg
  popd >/dev/null
fi

# 3. Locate built BiliWave.app and Tauri-generated .dmg
TARGET_DIRS=()
if [[ -n "${CARGO_TARGET_DIR:-}" ]]; then
  if [[ "$CARGO_TARGET_DIR" = /* ]]; then
    TARGET_DIRS+=("$CARGO_TARGET_DIR")
  else
    TARGET_DIRS+=("$DESKTOP_DIR/src-tauri/$CARGO_TARGET_DIR" "$REPO_ROOT/$CARGO_TARGET_DIR")
  fi
fi
TARGET_DIRS+=("$DESKTOP_DIR/src-tauri/target" "$REPO_ROOT/target")

APP_PATH=""
TAURI_DMG_PATH=""
for base_dir in "${TARGET_DIRS[@]}"; do
  for sub in "$TARGET/release/bundle" "release/bundle"; do
    candidate_app="$base_dir/$sub/macos/BiliWave.app"
    if [[ -d "$candidate_app" ]]; then
      APP_PATH="$candidate_app"
      dmg_dir="$base_dir/$sub/dmg"
      if [[ -d "$dmg_dir" ]]; then
        found_dmg="$(find "$dmg_dir" -maxdepth 1 -type f -name '*.dmg' | sort | head -n 1 || true)"
        if [[ -n "$found_dmg" ]]; then
          TAURI_DMG_PATH="$found_dmg"
        fi
      fi
      break 2
    fi
  done
done

if [[ -z "$APP_PATH" || ! -d "$APP_PATH" ]]; then
  echo "[error] Built BiliWave.app not found under target/$TARGET/release/bundle/macos" >&2
  exit 1
fi

echo "[build-macos] Located app bundle: $APP_PATH"

# 4. Validate bundled legal files, Info.plist version/copyright, and Mach-O architecture
LICENSE_PATH="$APP_PATH/Contents/Resources/LICENSE"
NOTICE_PATH="$APP_PATH/Contents/Resources/NOTICE"
INFO_PLIST="$APP_PATH/Contents/Info.plist"

for legal_file in "$LICENSE_PATH" "$NOTICE_PATH"; do
  if [[ ! -s "$legal_file" ]]; then
    echo "[error] Missing or empty bundled legal file: $legal_file" >&2
    exit 1
  fi
  if ! grep -q "Dongyurocket" "$legal_file"; then
    echo "[error] Bundled legal file missing 'Dongyurocket' attribution: $legal_file" >&2
    exit 1
  fi
done

if [[ ! -f "$INFO_PLIST" ]]; then
  echo "[error] Missing Info.plist in app bundle: $INFO_PLIST" >&2
  exit 1
fi

python3 - "$INFO_PLIST" "$VERSION" <<'PY'
import plistlib
import sys

plist_path, expected_ver = sys.argv[1:3]
with open(plist_path, "rb") as fh:
    plist = plistlib.load(fh)

bundle_ver = str(plist.get("CFBundleShortVersionString") or "").strip()
if bundle_ver != expected_ver:
    sys.stderr.write(
        f"[error] Info.plist CFBundleShortVersionString mismatch: got '{bundle_ver}', expected '{expected_ver}'\n"
    )
    sys.exit(1)

copyright_text = str(plist.get("NSHumanReadableCopyright") or "").strip()
if not copyright_text or "Dongyurocket" not in copyright_text:
    sys.stderr.write(
        f"[error] Info.plist NSHumanReadableCopyright missing 'Dongyurocket': '{copyright_text}'\n"
    )
    sys.exit(1)

print(f"[build-macos] Verified Info.plist version={bundle_ver}, copyright='{copyright_text}'")
PY

MAIN_EXEC="$(python3 - "$INFO_PLIST" <<'PY'
import plistlib
import sys
with open(sys.argv[1], "rb") as fh:
    plist = plistlib.load(fh)
print(plist.get("CFBundleExecutable", "BiliWave"))
PY
)"
EXEC_PATH="$APP_PATH/Contents/MacOS/$MAIN_EXEC"
if [[ ! -x "$EXEC_PATH" ]]; then
  echo "[error] Executable missing or not executable: $EXEC_PATH" >&2
  exit 1
fi
if command -v lipo >/dev/null 2>&1; then
  ACTUAL_ARCHS="$(lipo -archs "$EXEC_PATH")"
  if [[ " $ACTUAL_ARCHS " != *" $MACHO_ARCH "* ]]; then
    echo "[error] Binary arch mismatch for $EXEC_PATH: expected '$MACHO_ARCH', found '$ACTUAL_ARCHS'" >&2
    exit 1
  fi
  echo "[build-macos] Verified Mach-O arch: $ACTUAL_ARCHS"
fi

# 5. Signing and DMG packaging (D-03 Option A)
DMG_NAME="BiliWave_${VERSION}_macos-${ARCH_LABEL}.dmg"
FINAL_DMG="$DIST_DIR/$DMG_NAME"
SIGNING_MODE="ad-hoc"
DMG_TMP_STAGE=""

cleanup_stage() {
  if [[ -n "${DMG_TMP_STAGE:-}" && -d "$DMG_TMP_STAGE" ]]; then
    rm -rf "$DMG_TMP_STAGE"
  fi
}
trap cleanup_stage EXIT

repack_dmg_from_app() {
  local src_app="$1"
  local out_dmg="$2"
  DMG_TMP_STAGE="$(mktemp -d "${TMPDIR:-/tmp}/biliwave-dmg-stage.XXXXXX")"

  ditto "$src_app" "$DMG_TMP_STAGE/BiliWave.app"
  ln -s /Applications "$DMG_TMP_STAGE/Applications"
  rm -f "$out_dmg"
  hdiutil create \
    -volname "BiliWave" \
    -srcfolder "$DMG_TMP_STAGE" \
    -ov \
    -format UDZO \
    "$out_dmg"
  rm -rf "$DMG_TMP_STAGE"
  DMG_TMP_STAGE=""
}

if [[ -n "${APPLE_SIGNING_IDENTITY:-}" ]]; then
  echo "[build-macos] Formal signing mode enabled (APPLE_SIGNING_IDENTITY is set)."
  SIGNING_MODE="developer-id"

  APP_SIG_INFO="$(codesign -dv "$APP_PATH" 2>&1 || true)"
  if ! codesign --verify --deep --strict --verbose=2 "$APP_PATH" \
    || grep -q "Signature=adhoc" <<<"$APP_SIG_INFO" \
    || ! grep -q "Authority=" <<<"$APP_SIG_INFO"; then
    echo "[build-macos] Signing BiliWave.app with Developer ID identity..."
    codesign --force --deep --options runtime --timestamp --sign "$APPLE_SIGNING_IDENTITY" "$APP_PATH"
    codesign --verify --deep --strict --verbose=2 "$APP_PATH"
    TAURI_DMG_PATH=""
  fi

  if [[ -n "$TAURI_DMG_PATH" && -f "$TAURI_DMG_PATH" ]]; then
    cp -f "$TAURI_DMG_PATH" "$FINAL_DMG"
  else
    echo "[build-macos] Tauri DMG not found; creating DMG from signed app bundle..."
    repack_dmg_from_app "$APP_PATH" "$FINAL_DMG"
  fi

  codesign --force --timestamp --sign "$APPLE_SIGNING_IDENTITY" "$FINAL_DMG"
  codesign --verify --verbose=2 "$FINAL_DMG"

  if [[ -n "${APPLE_ID:-}" && -n "${APPLE_PASSWORD:-}" && -n "${APPLE_TEAM_ID:-}" ]]; then
    echo "[build-macos] Submitting DMG for Apple notarization via xcrun notarytool..."
    xcrun notarytool submit "$FINAL_DMG" \
      --apple-id "$APPLE_ID" \
      --password "$APPLE_PASSWORD" \
      --team-id "$APPLE_TEAM_ID" \
      --wait
    echo "[build-macos] Stapling notarization ticket to DMG..."
    xcrun stapler staple "$FINAL_DMG"
    xcrun stapler validate "$FINAL_DMG"
    SIGNING_MODE="developer-id-notarized"
  else
    echo "[build-macos] Notarization credentials incomplete; skipping xcrun notarytool."
  fi
else
  echo "[build-macos] APPLE_SIGNING_IDENTITY not set; applying ad-hoc signature (D-03 Option A)..."
  codesign --force --deep --sign - "$APP_PATH"
  codesign --verify --deep --strict --verbose=2 "$APP_PATH"

  echo "[build-macos] Repacking DMG with ad-hoc signed BiliWave.app..."
  repack_dmg_from_app "$APP_PATH" "$FINAL_DMG"
fi

echo "[build-macos] Verifying DMG image integrity..."
hdiutil verify "$FINAL_DMG"

# 6. Emit macOS build manifest
DMG_SHA256="$(shasum -a 256 "$FINAL_DMG" | awk '{print tolower($1)}')"
DMG_BYTES="$(stat -f%z "$FINAL_DMG" 2>/dev/null || stat -c%s "$FINAL_DMG")"
MANIFEST_NAME="build-manifest-macos-${ARCH_LABEL}.json"
MANIFEST_PATH="$DIST_DIR/$MANIFEST_NAME"

python3 - "$REPO_ROOT" "$APP_PATH" "$MANIFEST_PATH" "$VERSION" "$TARGET" "$ARCH_LABEL" "$SIGNING_MODE" "$DMG_NAME" "$DMG_BYTES" "$DMG_SHA256" <<'PY'
import datetime
import json
import os
import sys

(
    repo_root,
    app_path,
    manifest_path,
    version,
    target,
    arch_label,
    signing_mode,
    dmg_name,
    dmg_bytes_str,
    dmg_sha256,
) = sys.argv[1:11]

dmg_bytes = int(dmg_bytes_str)
try:
    app_rel = os.path.relpath(app_path, repo_root).replace("\\", "/")
except ValueError:
    app_rel = os.path.basename(app_path)

manifest = {
    "product": "BiliWave",
    "version": version,
    "platform": "macos",
    "target": target,
    "arch": arch_label,
    "signingMode": signing_mode,
    "builtAtUtc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    "app": {
        "sourcePath": app_rel,
        "bundleVersion": version,
    },
    "artifacts": [
        {
            "name": dmg_name,
            "kind": "macos-dmg",
            "bytes": dmg_bytes,
            "mb": round(dmg_bytes / (1024 * 1024), 2),
            "sha256": dmg_sha256,
        }
    ],
}

with open(manifest_path, "w", encoding="utf-8", newline="\n") as fh:
    json.dump(manifest, fh, indent=2)
    fh.write("\n")
PY

echo ""
echo "BiliWave v${VERSION} macOS (${ARCH_LABEL}) packaging complete:"
echo "  DMG      : ${FINAL_DMG} (${DMG_BYTES} bytes)"
echo "  SHA-256  : ${DMG_SHA256}"
echo "  Signing  : ${SIGNING_MODE}"
echo "  Manifest : ${MANIFEST_PATH}"
