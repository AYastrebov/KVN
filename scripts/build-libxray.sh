#!/bin/bash
set -euo pipefail

# Build libXray for Android (AAR), iOS (XCFramework), and Desktop (binary)
# Prerequisites: Go 1.22+, Python 3, Android NDK (for Android), Xcode (for iOS)

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_ROOT="$(dirname "$SCRIPT_DIR")"
LIBXRAY_DIR="$PROJECT_ROOT/.libxray-src"
XRAY_CORE_DIR="$PROJECT_ROOT/.xray-core-src"
LIBS_DIR="$PROJECT_ROOT/krayLib/libs"

LIBXRAY_VERSION="${LIBXRAY_VERSION:-main}"
XRAY_CORE_VERSION="${XRAY_CORE_VERSION:-main}"

echo "=== Building libXray (version: $LIBXRAY_VERSION) ==="

# Clone or update libXray source
if [ -d "$LIBXRAY_DIR" ]; then
    echo "Updating existing libXray checkout..."
    cd "$LIBXRAY_DIR"
    git fetch origin
    git checkout "$LIBXRAY_VERSION"
    git pull origin "$LIBXRAY_VERSION" 2>/dev/null || true
else
    echo "Cloning libXray..."
    git clone https://github.com/XTLS/libXray.git "$LIBXRAY_DIR"
    cd "$LIBXRAY_DIR"
    git checkout "$LIBXRAY_VERSION"
fi

# Add GOPATH/bin to PATH so gomobile is found after install
export PATH="$(go env GOPATH)/bin:$PATH"

# Ensure gomobile is installed (needed for android/ios)
ensure_gomobile() {
    if ! command -v gomobile &> /dev/null; then
        echo "Installing gomobile..."
        go install golang.org/x/mobile/cmd/gomobile@latest
        gomobile init
    fi
}

# --- Android AAR ---
build_android() {
    echo ""
    echo "=== Building Android AAR ==="
    ensure_gomobile
    cd "$LIBXRAY_DIR"
    python3 build/main.py android

    cp -f "$LIBXRAY_DIR/libXray.aar" "$LIBS_DIR/android/libXray.aar"
    echo "Android AAR → $LIBS_DIR/android/libXray.aar"
}

# --- iOS XCFramework ---
build_ios() {
    echo ""
    echo "=== Building iOS XCFramework ==="
    ensure_gomobile
    cd "$LIBXRAY_DIR"
    python3 build/main.py apple gomobile

    rm -rf "$LIBS_DIR/ios/LibXray.xcframework"
    cp -rf "$LIBXRAY_DIR/LibXray.xcframework" "$LIBS_DIR/ios/LibXray.xcframework"
    echo "iOS XCFramework → $LIBS_DIR/ios/LibXray.xcframework"
}

# --- Desktop binary (xray-core compiled from source) ---
build_desktop() {
    echo ""
    echo "=== Building Desktop xray-core binary ==="

    # Clone or update xray-core (the full binary, not libXray)
    if [ -d "$XRAY_CORE_DIR" ]; then
        echo "Updating existing xray-core checkout..."
        cd "$XRAY_CORE_DIR"
        git fetch origin
        git checkout "$XRAY_CORE_VERSION"
        git pull origin "$XRAY_CORE_VERSION" 2>/dev/null || true
    else
        echo "Cloning xray-core..."
        git clone https://github.com/XTLS/Xray-core.git "$XRAY_CORE_DIR"
        cd "$XRAY_CORE_DIR"
        git checkout "$XRAY_CORE_VERSION"
    fi

    cd "$XRAY_CORE_DIR"

    # Detect host OS and architecture
    HOST_OS="$(uname -s | tr '[:upper:]' '[:lower:]')"
    HOST_ARCH="$(uname -m)"

    case "$HOST_ARCH" in
        x86_64)  GOARCH="amd64" ;;
        arm64|aarch64) GOARCH="arm64" ;;
        *) echo "Unsupported architecture: $HOST_ARCH"; exit 1 ;;
    esac

    case "$HOST_OS" in
        darwin) GOOS="darwin"; BINARY_NAME="xray" ;;
        linux)  GOOS="linux";  BINARY_NAME="xray" ;;
        mingw*|msys*|cygwin*) GOOS="windows"; BINARY_NAME="xray.exe" ;;
        *) echo "Unsupported OS: $HOST_OS"; exit 1 ;;
    esac

    echo "Building for $GOOS/$GOARCH..."

    CGO_ENABLED=0 GOOS="$GOOS" GOARCH="$GOARCH" \
        go build -trimpath -ldflags "-s -w" \
        -o "$LIBS_DIR/desktop/$BINARY_NAME" \
        ./main

    chmod +x "$LIBS_DIR/desktop/$BINARY_NAME"
    echo "Desktop binary → $LIBS_DIR/desktop/$BINARY_NAME"

    # Also download geo data files
    echo "Downloading geo data files..."
    if [ ! -f "$LIBS_DIR/desktop/geoip.dat" ]; then
        curl -sL "https://github.com/v2fly/geoip/releases/latest/download/geoip.dat" \
            -o "$LIBS_DIR/desktop/geoip.dat"
    fi
    if [ ! -f "$LIBS_DIR/desktop/geosite.dat" ]; then
        curl -sL "https://github.com/v2fly/domain-list-community/releases/latest/download/dlc.dat" \
            -o "$LIBS_DIR/desktop/geosite.dat"
    fi
    echo "Geo data → $LIBS_DIR/desktop/"
}

# Parse arguments
TARGETS="${1:-all}"

case "$TARGETS" in
    android)
        build_android
        ;;
    ios)
        build_ios
        ;;
    desktop)
        build_desktop
        ;;
    all)
        build_android
        build_ios
        build_desktop
        ;;
    *)
        echo "Usage: $0 [android|ios|desktop|all]"
        exit 1
        ;;
esac

echo ""
echo "=== Done ==="
echo "Artifacts in: $LIBS_DIR"
ls -la "$LIBS_DIR/android/" 2>/dev/null || true
ls -la "$LIBS_DIR/ios/" 2>/dev/null || true
ls -la "$LIBS_DIR/desktop/" 2>/dev/null || true
