#!/usr/bin/env bash
set -euo pipefail

fail() { printf 'Build failed: %s\n' "$*" >&2; exit 1; }

ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
SRC="$ROOT/app/src/main"
PKG=local.usbdebugtile
COMPILE_SDK=36
MIN_SDK=29
TARGET_SDK=35
TOOLS_VERSION=36.0.0

SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [[ -z "$SDK" ]]; then
    for candidate in "$HOME/Library/Android/sdk" /opt/homebrew/share/android-commandlinetools \
        /usr/local/share/android-commandlinetools "$HOME/Android/Sdk"; do
        if [[ -f "$candidate/platforms/android-$COMPILE_SDK/android.jar" && \
              -x "$candidate/build-tools/$TOOLS_VERSION/aapt2" ]]; then
            SDK=$candidate
            break
        fi
    done
fi
[[ -n "$SDK" ]] || fail 'set ANDROID_HOME to an SDK with platforms;android-36 and build-tools;36.0.0'
ANDROID_JAR="$SDK/platforms/android-$COMPILE_SDK/android.jar"
TOOLS="$SDK/build-tools/$TOOLS_VERSION"
[[ -r "$ANDROID_JAR" ]] || fail "missing $ANDROID_JAR"
for tool in aapt2 d8 zipalign apksigner; do
    [[ -x "$TOOLS/$tool" ]] || fail "missing $TOOLS/$tool"
done

if [[ -z ${JAVA_HOME:-} ]]; then
    for candidate in /opt/homebrew/opt/openjdk@17 /opt/homebrew/opt/openjdk@21 \
        /usr/local/opt/openjdk@17 /usr/local/opt/openjdk@21; do
        if [[ -x "$candidate/bin/javac" ]]; then
            JAVA_HOME=$candidate
            break
        fi
    done
fi
if [[ -n ${JAVA_HOME:-} ]]; then
    [[ -x "$JAVA_HOME/bin/javac" ]] || fail "no javac in JAVA_HOME=$JAVA_HOME"
    export JAVA_HOME
    export PATH="$JAVA_HOME/bin:$PATH"
fi
for tool in java javac jar keytool curl unzip zip shasum; do
    command -v "$tool" >/dev/null || fail "missing $tool; use JDK 17 or 21 for Java tools"
done

[[ -f "$SRC/AndroidManifest.xml" && -d "$SRC/res" && -d "$SRC/java" ]] || \
    fail "missing Android manifest, resources, or Java source in $SRC"
mkdir -p "$ROOT/dist"
DIST=$(cd -- "$ROOT/dist" && pwd -P)
[[ "$DIST" == "$ROOT/dist" ]] || fail 'dist must be inside the project and not a symlink'
OUT="$DIST/usb-debug-tile.apk"
[[ ! -L "$OUT" && ! -d "$OUT" ]] || fail "refusing to replace a symlink or directory at $OUT"
WORK=$(mktemp -d "$DIST/.build.XXXXXXXX")
KEY_WORK=''
KEY_DIR=''
cleanup() {
    if [[ "$WORK" == "$DIST"/.build.* && -d "$WORK" && ! -L "$WORK" ]]; then
        rm -rf -- "$WORK"
    fi
    if [[ -n "$KEY_DIR" && "$KEY_WORK" == "$KEY_DIR"/.usb-debug-tile-key.* && \
          -d "$KEY_WORK" && ! -L "$KEY_WORK" ]]; then
        rm -rf -- "$KEY_WORK"
    fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
mkdir -p "$WORK/deps" "$WORK/r" "$WORK/classes" "$WORK/dex"

download_locked() {
    local url=$1 expected=$2 dest=$3 actual
    curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
        --connect-timeout 10 --max-time 35 --retry 2 --output "$dest" "$url" || \
        fail "could not download $url"
    actual=$(shasum -a 256 "$dest")
    [[ "${actual%% *}" == "$expected" ]] || fail "SHA-256 mismatch for $url"
}

printf 'Downloading pinned Shizuku and AndroidX dependencies…\n'
MAVEN=https://repo.maven.apache.org/maven2/dev/rikka/shizuku
SHIZUKU=13.1.5
JARS=()
while read -r artifact digest; do
    aar="$WORK/deps/$artifact.aar"
    lib="$WORK/deps/$artifact.jar"
    download_locked "$MAVEN/$artifact/$SHIZUKU/$artifact-$SHIZUKU.aar" "$digest" "$aar"
    unzip -p "$aar" classes.jar > "$lib"
    JARS+=("$lib")
done <<'LOCK'
api 4def9bde498ef8626614c2fc5db9af4749c86f16f6c33e3f5658d35e70bab59b
provider b0f18cd9812464ec171c53cac93a819fe411718a3965c311f01eb4de265381b3
aidl 33fe7191cdd69fcb66d649264f3b0c47acb2f3d6343afc05b98dbbff6f221963
shared 4659642c9339be0a26e9c65bb8648f7ad6d8f4a465f557993ccbc78802381635
LOCK
ANNOTATION="$WORK/deps/annotation.jar"
download_locked \
    https://dl.google.com/dl/android/maven2/androidx/annotation/annotation/1.3.0/annotation-1.3.0.jar \
    97dc45afefe3a1e421da42b8b6e9f90491477c45fc6178203e3a5e8a05ee8553 "$ANNOTATION"
JARS+=("$ANNOTATION")

printf 'Compiling Android resources and Java…\n'
"$TOOLS/aapt2" compile --dir "$SRC/res" -o "$WORK/res.zip"
# The pinned AARs have no resources or native libraries. The main manifest
# explicitly declares the Shizuku provider, permission, and metadata.
"$TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest "$SRC/AndroidManifest.xml" \
    --min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK" \
    --java "$WORK/r" -A "$ROOT/build-tools/assets" -o "$WORK/unsigned.apk" "$WORK/res.zip"

collect_java() {
    local path
    for path in "$1"/*; do
        if [[ -d "$path" && ! -L "$path" ]]; then
            collect_java "$path"
        elif [[ -f "$path" && "$path" == *.java ]]; then
            SOURCES+=("$path")
        fi
    done
}
SOURCES=()
collect_java "$SRC/java"
[[ ${#SOURCES[@]} -gt 0 ]] || fail "no Java sources in $SRC/java"
collect_java "$WORK/r"
CLASSPATH="$ANDROID_JAR"
for lib in "${JARS[@]}"; do CLASSPATH="$CLASSPATH:$lib"; done
javac --release 11 -encoding UTF-8 -classpath "$CLASSPATH" -d "$WORK/classes" "${SOURCES[@]}"
jar cf "$WORK/app.jar" -C "$WORK/classes" .
"$TOOLS/d8" --release --min-api "$MIN_SDK" --lib "$ANDROID_JAR" \
    --output "$WORK/dex" "$WORK/app.jar" "${JARS[@]}"
[[ -f "$WORK/dex/classes.dex" ]] || fail 'D8 produced no classes.dex'
zip -q -j "$WORK/unsigned.apk" "$WORK/dex"/classes*.dex

printf 'Aligning, signing, and verifying the APK…\n'
"$TOOLS/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
mkdir -p "$HOME/.android"
KEY_DIR=$(cd -- "$HOME/.android" && pwd -P)
KEYSTORE="$KEY_DIR/debug.keystore"
if [[ ! -e "$KEYSTORE" && ! -L "$KEYSTORE" ]]; then
    # Prepare the standard debug key privately, then publish without replacing an
    # existing key (including if another build generated it concurrently).
    KEY_WORK=$(mktemp -d "$KEY_DIR/.usb-debug-tile-key.XXXXXXXX")
    (umask 077; keytool -genkeypair -noprompt -storetype JKS \
        -keystore "$KEY_WORK/debug.keystore" -storepass android -keypass android \
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
        -dname 'CN=Android Debug,O=Android,C=US')
    ln "$KEY_WORK/debug.keystore" "$KEYSTORE" 2>/dev/null || \
        [[ -f "$KEYSTORE" ]] || fail "could not create $KEYSTORE"
fi
[[ -f "$KEYSTORE" && -r "$KEYSTORE" ]] || fail "cannot read $KEYSTORE"
"$TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-key-alias androiddebugkey \
    --ks-pass pass:android --key-pass pass:android \
    --out "$WORK/signed.apk" "$WORK/aligned.apk"
"$TOOLS/zipalign" -c 4 "$WORK/signed.apk"
"$TOOLS/apksigner" verify --verbose "$WORK/signed.apk"

BADGING=$("$TOOLS/aapt2" dump badging "$WORK/signed.apk")
[[ "$BADGING" == "package: name='$PKG' "* && \
   "$BADGING" == *$'\n'"minSdkVersion:'$MIN_SDK'"$'\n'* && \
   "$BADGING" == *$'\n'"targetSdkVersion:'$TARGET_SDK'"$'\n'* ]] || \
    fail "expected $PKG, minSdk $MIN_SDK, and targetSdk $TARGET_SDK in the APK"

# Publish only after verifying, preserving the previous APK if this build fails.
[[ -f "$WORK/signed.apk" && ! -L "$OUT" && ! -d "$OUT" ]] || fail "invalid output path: $OUT"
mv -f -- "$WORK/signed.apk" "$OUT"
printf 'Built %s\n' "$OUT"
