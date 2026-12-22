#!/usr/bin/env bash
# Secrets 의 키스토어를 복원하고, 서명에 쓸 수 있는지 단계별로 확인한다.
# 로그가 공개되므로 값(비밀번호, 별칭, 항목 이름)은 출력하지 않고 무엇이 틀렸는지만 알린다.
# 입력(env): KEYSTORE_BASE64, ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS, ANDROID_KEY_PASSWORD(선택), KS(복원할 경로)
set -euo pipefail
export LC_ALL=C.UTF-8
fail() { echo "::error::$1 README 의 '서명 키' 절 참고."; exit 1; }

for v in KEYSTORE_BASE64 ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_ALIAS; do
  [ -n "${!v:-}" ] || fail "Secret '${v/#KEYSTORE_BASE64/ANDROID_KEYSTORE_BASE64}' 가 없어 릴리스를 멈춰요."
done
for v in ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_ALIAS ANDROID_KEY_PASSWORD; do
  if [[ "${!v:-}" =~ ^[[:space:]]|[[:space:]]$ ]]; then echo "::warning::Secret '$v' 의 앞이나 뒤에 공백 또는 줄바꿈이 있어요."; fi
done

umask 077
printf '%s' "$KEYSTORE_BASE64" | base64 -di > "$KS" 2>/dev/null || fail "ANDROID_KEYSTORE_BASE64 가 올바른 base64 가 아니에요."
case "$(head -c 4 "$KS" | od -An -tx1 | tr -d ' \n')" in
  30*) TYPE=PKCS12 ;;
  feedfeed) TYPE=JKS ;;
  *) fail "ANDROID_KEYSTORE_BASE64 를 풀었지만 키스토어 파일이 아니에요 ($(stat -c %s "$KS")바이트)." ;;
esac
echo "키스토어 형식: $TYPE, $(stat -c %s "$KS")바이트"

if ! LIST="$(keytool -J-Duser.language=en -list -keystore "$KS" -storepass:env ANDROID_KEYSTORE_PASSWORD 2>&1)"; then
  if grep -qiE 'password was incorrect|keystore password' <<< "$LIST"; then fail "ANDROID_KEYSTORE_PASSWORD 가 이 키스토어의 비밀번호가 아니에요."; fi
  fail "키스토어를 읽지 못했어요. 파일이 잘렸거나 손상됐을 수 있어요."
fi
echo "키스토어 비밀번호: 맞음 (개인 키 $(grep -c PrivateKeyEntry <<< "$LIST" || true)개)"
keytool -list -keystore "$KS" -storepass:env ANDROID_KEYSTORE_PASSWORD -alias "$ANDROID_KEY_ALIAS" 2>/dev/null | grep -q PrivateKeyEntry \
  || fail "ANDROID_KEY_ALIAS 와 같은 이름의 개인 키가 키스토어에 없어요."
echo "키 별칭: 맞음"

# 개인 키를 실제로 꺼내 본다. (PKCS12 는 보통 키 비밀번호가 키스토어 비밀번호와 같다)
export KEY_PW="${ANDROID_KEY_PASSWORD:-$ANDROID_KEYSTORE_PASSWORD}"
keytool -certreq -keystore "$KS" -storepass:env ANDROID_KEYSTORE_PASSWORD -keypass:env KEY_PW -alias "$ANDROID_KEY_ALIAS" >/dev/null 2>&1 \
  || fail "ANDROID_KEY_PASSWORD 로 개인 키를 열 수 없어요. 키스토어 비밀번호와 같다면 이 Secret 을 지우세요."
echo "키 비밀번호: 맞음"
echo "ANDROID_KEYSTORE_PATH=$KS" >> "${GITHUB_ENV:-/dev/null}"
