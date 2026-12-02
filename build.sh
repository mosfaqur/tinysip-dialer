#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
if [ -d /usr/lib/jvm/java-21-openjdk-amd64 ]; then
    export JAVA_HOME="/usr/lib/jvm/java-21-openjdk-amd64"
    export PATH="$JAVA_HOME/bin:$PATH"
fi
SDK_DIR="/usr/lib/android-sdk"
BUILD_TOOLS="$SDK_DIR/build-tools/34.0.0"
ANDROID_JAR="$SDK_DIR/platforms/android-34/android.jar"

AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"

BUILD_DIR="$ROOT_DIR/build"
RES_DIR="$ROOT_DIR/app/src/main/res"
MANIFEST="$ROOT_DIR/app/src/main/AndroidManifest.xml"
JAVA_DIR="$ROOT_DIR/app/src/main/java"

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/res_compiled" "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex"

echo "[1/5] Compiling resources..."
"$AAPT2" compile --dir "$RES_DIR" -o "$BUILD_DIR/res.zip"

echo "[2/5] Linking resources and manifest..."
"$AAPT2" link \
    -o "$BUILD_DIR/app-unaligned.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$MANIFEST" \
    --java "$BUILD_DIR/gen" \
    --min-sdk-version 21 \
    --target-sdk-version 34 \
    -R "$BUILD_DIR/res.zip" \
    --auto-add-overlay

echo "[3/5] Compiling Java sources..."
mapfile -t JAVA_FILES < <(find "$JAVA_DIR" "$BUILD_DIR/gen" -name "*.java" | sort)
javac -source 1.8 -target 1.8 -Xlint:-options \
    -bootclasspath "$ANDROID_JAR:$BUILD_TOOLS/core-lambda-stubs.jar" \
    -d "$BUILD_DIR/classes" \
    "${JAVA_FILES[@]}"

# R8 in build-tools 34.0.0 throws NPE on unnamed mandated MethodParameters emitted by JDK 21+
python3 - "$BUILD_DIR/classes" <<'PY'
import os, struct, sys

def strip_method_params(data):
    pos = 8
    cp_count, = struct.unpack_from(">H", data, pos); pos += 2
    utf8 = {}
    i = 1
    while i < cp_count:
        tag = data[pos]; pos += 1
        if tag == 1:
            ln, = struct.unpack_from(">H", data, pos); pos += 2
            utf8[i] = data[pos:pos+ln]; pos += ln
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18): pos += 4
        elif tag in (5, 6): pos += 8; i += 1
        elif tag in (7, 8, 16, 19, 20): pos += 2
        elif tag == 15: pos += 3
        else: raise ValueError(f"Unknown CP tag {tag}")
        i += 1
    pos += 6  # access, this, super
    if_cnt, = struct.unpack_from(">H", data, pos); pos += 2 + 2 * if_cnt
    fld_cnt, = struct.unpack_from(">H", data, pos); pos += 2
    for _ in range(fld_cnt):
        pos += 6
        ac, = struct.unpack_from(">H", data, pos); pos += 2
        for _ in range(ac):
            _, al = struct.unpack_from(">HI", data, pos); pos += 6 + al
    out = bytearray(data[:pos])
    m_cnt, = struct.unpack_from(">H", data, pos); pos += 2
    out.extend(struct.pack(">H", m_cnt))
    changed = False
    for _ in range(m_cnt):
        out.extend(data[pos:pos+6]); pos += 6
        ac, = struct.unpack_from(">H", data, pos); pos += 2
        kept = []
        for _ in range(ac):
            an, al = struct.unpack_from(">HI", data, pos)
            raw_attr = data[pos:pos+6+al]; pos += 6 + al
            if utf8.get(an) == b"MethodParameters":
                changed = True
            else:
                kept.append(raw_attr)
        out.extend(struct.pack(">H", len(kept)))
        for a in kept: out.extend(a)
    out.extend(data[pos:])
    return bytes(out) if changed else None

for root, _, files in os.walk(sys.argv[1]):
    for fn in files:
        if fn.endswith(".class"):
            p = os.path.join(root, fn)
            with open(p, "rb") as f: raw = f.read()
            patched = strip_method_params(raw)
            if patched is not None:
                with open(p, "wb") as f: f.write(patched)
PY

echo "[4/5] Converting bytecode to DEX..."
mapfile -t CLASS_FILES < <(find "$BUILD_DIR/classes" -name "*.class" | sort)
"$D8" --min-api 21 --lib "$ANDROID_JAR" --output "$BUILD_DIR/dex" "${CLASS_FILES[@]}"

echo "[5/5] Packaging, aligning, and signing APK..."
cp "$BUILD_DIR/app-unaligned.apk" "$BUILD_DIR/app-dex.apk"
(cd "$BUILD_DIR/dex" && zip -q -u "$BUILD_DIR/app-dex.apk" classes*.dex)

"$ZIPALIGN" -f 4 "$BUILD_DIR/app-dex.apk" "$BUILD_DIR/app-aligned.apk"

KEYSTORE="$ROOT_DIR/debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -v \
        -keystore "$KEYSTORE" \
        -storepass android \
        -alias androiddebugkey \
        -keypass android \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000 \
        -dname "CN=TinySip Debug,O=TinySip,C=US" >/dev/null 2>&1
fi

"$APKSIGNER" sign \
    --ks "$KEYSTORE" \
    --ks-pass pass:android \
    --key-pass pass:android \
    --ks-key-alias androiddebugkey \
    --out "$BUILD_DIR/tinysip-dialer.apk" \
    "$BUILD_DIR/app-aligned.apk"

"$APKSIGNER" verify --verbose "$BUILD_DIR/tinysip-dialer.apk" >/dev/null

ls -lh "$BUILD_DIR/tinysip-dialer.apk"
echo "Built: $BUILD_DIR/tinysip-dialer.apk"
