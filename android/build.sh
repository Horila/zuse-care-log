#!/usr/bin/env bash
# Builds the Zuse Android app without Gradle. Run from Git Bash: bash android/build.sh
# Output: android/out/zuse-care-log-unsigned-aligned.apk
# Signed:  android/out/zuse-care-log.apk when ZUSE_KS, ZUSE_KS_PASS, ZUSE_KEY_ALIAS, ZUSE_KEY_PASS are set.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
if [[ "$(uname -s)" == Linux ]]; then
  # h (the home server): everything on the data drive. Signing: /mnt/storage/secrets/zuse-care-log/signing.env
  SDK="${ANDROID_HOME:-/mnt/storage/apps/android-sdk}"
  JDK="$(ls -d /mnt/storage/apps/jdk/jdk-* 2>/dev/null | head -1)"
  [[ -n "$JDK" ]] && export PATH="$JDK/bin:$PATH" JAVA_HOME="$JDK"
  X=""; B=""
  SIGN_ENV="${ZUSE_SIGN_ENV:-/mnt/storage/secrets/zuse-care-log/signing.env}"
  [[ -z "${ZUSE_KS:-}" && -r "$SIGN_ENV" ]] && source "$SIGN_ENV"
else
  SDK="${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}"
  export PATH="/c/Program Files/Android/Android Studio/jbr/bin:$PATH"
  X=".exe"; B=".bat"
fi
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-36/android.jar"
OUT=out   # relative on purpose: the repo path has spaces, and find output is word-split
TMP=out/build

cd "$HERE"
rm -rf "$TMP"; mkdir -p "$TMP/gen" "$TMP/classes" "$TMP/dex"

echo "== aapt2 compile/link"
"$BT/aapt2$X" compile --dir res -o "$TMP/res.zip"
"$BT/aapt2$X" link -I "$JAR" --manifest AndroidManifest.xml -o "$TMP/base.apk" \
  --min-sdk-version 24 --target-sdk-version 35 --version-code 10 --version-name 3.7 \
  --java "$TMP/gen" "$TMP/res.zip"

echo "== javac"
javac --release 17 -cp "$JAR" -d "$TMP/classes" -Xlint:-options \
  $(find src "$TMP/gen" -name '*.java')

echo "== d8"
"$BT/d8$B" --release --min-api 24 --lib "$JAR" --output "$TMP/dex" $(find "$TMP/classes" -name '*.class')

echo "== package"
(cd "$TMP/dex" && "$BT/aapt$X" add ../base.apk classes.dex >/dev/null)
"$BT/zipalign$X" -f -p 4 "$TMP/base.apk" "$OUT/zuse-care-log-unsigned-aligned.apk"
echo "built $OUT/zuse-care-log-unsigned-aligned.apk"

# Passwords: env vars ZUSE_KS_PASS / ZUSE_KEY_PASS, or files ZUSE_KS_PASS_FILE / ZUSE_KEY_PASS_FILE (h's signing.env).
KSP=""; KEP=""
[[ -n "${ZUSE_KS_PASS:-}" ]] && KSP="env:ZUSE_KS_PASS"; [[ -n "${ZUSE_KS_PASS_FILE:-}" ]] && KSP="file:$ZUSE_KS_PASS_FILE"
[[ -n "${ZUSE_KEY_PASS:-}" ]] && KEP="env:ZUSE_KEY_PASS"; [[ -n "${ZUSE_KEY_PASS_FILE:-}" ]] && KEP="file:$ZUSE_KEY_PASS_FILE"
if [[ -n "${ZUSE_KS:-}" && -n "$KSP" && -n "${ZUSE_KEY_ALIAS:-}" && -n "$KEP" ]]; then
  echo "== sign"
  "$BT/apksigner$B" sign --ks "$ZUSE_KS" --ks-key-alias "$ZUSE_KEY_ALIAS" \
    --ks-pass "$KSP" --key-pass "$KEP" \
    --out "$OUT/zuse-care-log.apk" "$OUT/zuse-care-log-unsigned-aligned.apk"
  "$BT/apksigner$B" verify "$OUT/zuse-care-log.apk"
  echo "signed $OUT/zuse-care-log.apk"
fi
