#!/usr/bin/env bash
# 빌드된 APK 두 개를 검사하고 dist/ 에 규약 이름과 .sha256 짝으로 모은다.
# 입력(env): VERSION, TAG, ANDROID_KEYSTORE_PATH, ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS, EXPECTED_CERT(선택)
set -euo pipefail
SLUG=m100-kakaobridge
tool() { find "$ANDROID_HOME/build-tools" -maxdepth 2 -name "$1" -type f | sort -V | tail -n1; }
KEY_SHA="$(keytool -list -v -keystore "$ANDROID_KEYSTORE_PATH" -storepass "$ANDROID_KEYSTORE_PASSWORD" -alias "$ANDROID_KEY_ALIAS" 2>/dev/null \
  | sed -n 's/^[[:space:]]*SHA256: *//p' | head -n1 | tr -d ': ' | tr 'A-F' 'a-f')"
[ -n "$KEY_SHA" ] || { echo "::error::키스토어에서 인증서 지문을 읽지 못했어요."; exit 1; }
WANT="$(printf '%s' "${EXPECTED_CERT:-}" | tr -d ': ' | tr 'A-F' 'a-f')"
if [ -n "$WANT" ] && [ "$WANT" != "$KEY_SHA" ]; then
  echo "::error::서명 키 지문이 저장소 변수 ANDROID_CERT_SHA256 과 달라요."; exit 1
fi

rm -rf dist; mkdir dist
for pair in phone-companion:phone watch-client:watch; do
  module="${pair%%:*}"; NAME="$SLUG-${pair##*:}-$TAG.apk"
  SRC="$module/build/outputs/apk/release/$module-release.apk"
  [ -s "$SRC" ] || { echo "::error::$SRC 가 없거나 비어 있어요."; exit 1; }
  CERT="$("$(tool apksigner)" verify --print-certs "$SRC" | sed -nE 's/.*certificate SHA-256 digest: ([0-9a-f]{64}).*/\1/p' | head -n1)"
  [ "$CERT" = "$KEY_SHA" ] || { echo "::error::$NAME 이 고정 릴리스 키로 서명되지 않았어요."; exit 1; }
  BADGING="$("$(tool aapt2)" dump badging "$SRC")"
  grep -q "versionName='$VERSION'" <<< "$BADGING" || { echo "::error::$NAME 의 versionName 이 $VERSION 이 아니에요."; exit 1; }
  # 앱 안 업데이트에 필요한 권한과 파일 제공자가 빠지지 않았는지 (규약 2장)
  XML="$("$(tool aapt2)" dump xmltree --file AndroidManifest.xml "$SRC")"
  APP_ID="$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<< "$BADGING")"
  [ "$module" = phone-companion ] && PROVIDER=androidx.core.content.FileProvider || PROVIDER="$APP_ID.ApkProvider"
  for need in android.permission.REQUEST_INSTALL_PACKAGES "$PROVIDER" "$APP_ID.update_files"; do
    grep -qF "\"$need\"" <<< "$XML" || { echo "::error::$NAME 매니페스트에 $need 가 없어요."; exit 1; }
  done
  cp "$SRC" "dist/$NAME"
  ( cd dist && sha256sum "$NAME" > "$NAME.sha256" && sha256sum -c "$NAME.sha256" )
done
echo "cert=$KEY_SHA" >> "${GITHUB_OUTPUT:-/dev/null}"
