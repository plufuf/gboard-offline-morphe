#!/usr/bin/env bash
# Lightweight Gradle bootstrap for this source project (not the standard Gradle wrapper).
set -euo pipefail
VERSION="9.9.4"
HOME_DIR="${GRADLE_USER_HOME:-$HOME/.gradle}"
DIST_DIR="$HOME_DIR/gboard-offline-bootstrap/gradle-$VERSION"
BIN="$DIST_DIR/bin/gradle"
if [[ ! -x "$BIN" ]]; then
  mkdir -p "$HOME_DIR/gboard-offline-bootstrap"
  ZIP="$HOME_DIR/gboard-offline-bootstrap/gradle-$VERSION-bin.zip"
  URL="https://services.gradle.org/distributions/gradle-$VERSION-bin.zip"
  if command -v curl >/dev/null 2>&1; then curl -fL "$URL" -o "$ZIP"
  elif command -v wget >/dev/null 2>&1; then wget -O "$ZIP" "$URL"
  else echo "curl or wget is required to bootstrap Gradle." >&2; exit 1
  fi
  EXPECTED="b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b"
  if command -v sha256sum >/dev/null 2>&1; then ACTUAL="$(sha256sum "$ZIP" | awk '{print $1}')"
  elif command -v shasum >/dev/null 2>&1; then ACTUAL="$(shasum -a 256 "$ZIP" | awk '{print $1}')"
  else echo "sha256sum or shasum is required to verify the Gradle distribution." >&2; exit 1
  fi
  [[ "$ACTUAL" == "$EXPECTED" ]] || { echo "Gradle distribution SHA-256 mismatch" >&2; exit 1; }
  unzip -q -o "$ZIP" -d "$HOME_DIR/gboard-offline-bootstrap"
fi
exec "$BIN" "$@"
