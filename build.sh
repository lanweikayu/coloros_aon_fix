#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
OUT_DIR="$PROJECT_DIR/build"
WORK_DIR="$OUT_DIR/work"
LOCAL_DIR="$PROJECT_DIR/.local"
KEYSTORE="${AON_KEYSTORE:-$LOCAL_DIR/aon-build.jks}"
KEY_ALIAS="${AON_KEY_ALIAS:-aon}"
KEY_PASSWORD="${AON_KEY_PASSWORD:-coloros-aon-fix}"
VERSION_CODE="16000011"
VERSION_NAME="16.0.11"

die() {
    echo "error: $*" >&2
    exit 1
}

find_sdk_root() {
    local candidate
    for candidate in \
        "${ANDROID_SDK_ROOT:-}" \
        "${ANDROID_HOME:-}" \
        "$HOME/Android/Sdk" \
        "$HOME/Android/sdk" \
        "$HOME/.android-sdk" \
        "$HOME/.android-sdk-lenovopen"; do
        if [ -n "$candidate" ] && [ -d "$candidate/build-tools" ] \
                && [ -d "$candidate/platforms" ]; then
            echo "$candidate"
            return 0
        fi
    done
    return 1
}

SDK_ROOT="$(find_sdk_root)" || die \
    "Android SDK not found; set ANDROID_SDK_ROOT to an SDK containing platform 36 and build-tools"

if [ -n "${ANDROID_BUILD_TOOLS:-}" ]; then
    BUILD_TOOLS="$ANDROID_BUILD_TOOLS"
else
    BUILD_TOOLS="$(find "$SDK_ROOT/build-tools" -mindepth 1 -maxdepth 1 -type d \
        -exec test -x '{}/aapt2' \; -exec test -x '{}/d8' \; \
        -exec test -x '{}/apksigner' \; -print | sort -V | tail -n 1)"
fi
[ -n "$BUILD_TOOLS" ] || die "aapt2, d8 and apksigner were not found in Android build-tools"

AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
APKSIGNER="$BUILD_TOOLS/apksigner"

if [ -n "${ANDROID_JAR:-}" ]; then
    FRAMEWORK_JAR="$ANDROID_JAR"
else
    FRAMEWORK_JAR="$(find "$SDK_ROOT/platforms" -mindepth 2 -maxdepth 2 \
        -name android.jar -print | sort -V | tail -n 1)"
fi
[ -f "$FRAMEWORK_JAR" ] || die "android.jar was not found; install Android SDK Platform 36"

for command_name in javac jar java zip keytool sha256sum; do
    command -v "$command_name" >/dev/null || die "missing command: $command_name"
done

if [ ! -f "$KEYSTORE" ]; then
    mkdir -p "$(dirname "$KEYSTORE")"
    keytool -genkeypair \
        -keystore "$KEYSTORE" \
        -storepass "$KEY_PASSWORD" \
        -keypass "$KEY_PASSWORD" \
        -alias "$KEY_ALIAS" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 36500 \
        -dname "CN=lwky.oplus.aon,O=Local Build" \
        -noprompt >/dev/null
    chmod 0600 "$KEYSTORE"
    echo "Generated local signing key: $KEYSTORE"
fi

rm -rf "$OUT_DIR"
mkdir -p "$WORK_DIR/stubs" "$WORK_DIR/classes" "$WORK_DIR/dex"

mapfile -t STUB_SOURCES < <(find "$PROJECT_DIR/app/stubs" -name '*.java' -print | sort)
[ "${#STUB_SOURCES[@]}" -gt 0 ] || die "compile stubs are missing"

javac --release 8 -d "$WORK_DIR/stubs" "${STUB_SOURCES[@]}"
jar cf "$WORK_DIR/android-compile-stubs.jar" -C "$WORK_DIR/stubs" .

javac --release 8 \
    -classpath "$WORK_DIR/android-compile-stubs.jar" \
    -d "$WORK_DIR/classes" \
    "$PROJECT_DIR/app/src/lwky/oplus/aon/AONAttentionService.java"
jar cf "$WORK_DIR/aon-app.jar" -C "$WORK_DIR/classes" .

"$D8" \
    --min-api 31 \
    --output "$WORK_DIR/dex" \
    "$WORK_DIR/aon-app.jar"

"$AAPT2" link \
    -o "$WORK_DIR/aon-app-unsigned.apk" \
    -I "$FRAMEWORK_JAR" \
    --manifest "$PROJECT_DIR/app/AndroidManifest.xml" \
    --min-sdk-version 31 \
    --target-sdk-version 36 \
    --version-code "$VERSION_CODE" \
    --version-name "$VERSION_NAME"

cp "$WORK_DIR/aon-app-unsigned.apk" "$WORK_DIR/aon-app-with-dex.apk"
(cd "$WORK_DIR/dex" && zip -q -0 "$WORK_DIR/aon-app-with-dex.apk" classes.dex)

"$APKSIGNER" sign \
    --v4-signing-enabled false \
    --ks "$KEYSTORE" \
    --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$KEY_PASSWORD" \
    --key-pass "pass:$KEY_PASSWORD" \
    --out "$OUT_DIR/aon_app.apk" \
    "$WORK_DIR/aon-app-with-dex.apk"

"$AAPT2" compile \
    --dir "$PROJECT_DIR/overlay/res" \
    -o "$WORK_DIR/overlay-compiled.zip"
"$AAPT2" link \
    -o "$WORK_DIR/overlay-unsigned.apk" \
    -I "$FRAMEWORK_JAR" \
    --manifest "$PROJECT_DIR/overlay/AndroidManifest.xml" \
    --auto-add-overlay \
    -R "$WORK_DIR/overlay-compiled.zip"

"$APKSIGNER" sign \
    --v4-signing-enabled false \
    --ks "$KEYSTORE" \
    --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$KEY_PASSWORD" \
    --key-pass "pass:$KEY_PASSWORD" \
    --out "$OUT_DIR/overlay.apk" \
    "$WORK_DIR/overlay-unsigned.apk"

"$APKSIGNER" verify "$OUT_DIR/aon_app.apk"
"$APKSIGNER" verify "$OUT_DIR/overlay.apk"

(
    cd "$PROJECT_DIR"
    sha256sum build/aon_app.apk build/overlay.apk > build/SHA256SUMS.txt
)

echo
echo "Build completed:"
echo "  $OUT_DIR/aon_app.apk"
echo "  $OUT_DIR/overlay.apk"
echo "  $OUT_DIR/SHA256SUMS.txt"
cat "$OUT_DIR/SHA256SUMS.txt"
