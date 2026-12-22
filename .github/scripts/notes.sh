#!/usr/bin/env bash
# CHANGELOG.md 의 "## X.Y.Z" 절로 릴리스 본문을 만들어 표준 출력으로 낸다. 입력(env): VERSION, CERT, SOURCE
set -euo pipefail
SECTION="$(awk -v v="$VERSION" '
  /^## / { if (on) exit; s=$0; sub(/^##[ \t]+\[?v?/, "", s); if (index(s,v)==1 && substr(s,length(v)+1,1) !~ /[0-9.]/) { on=1; next } }
  on { print }' CHANGELOG.md)"
[ -n "${SECTION//[[:space:]]/}" ] || { echo "::warning::CHANGELOG.md 에 '## $VERSION' 절이 없어요." >&2; SECTION="[CHANGELOG.md](https://github.com/${GITHUB_REPOSITORY:-}/blob/main/CHANGELOG.md) 참고"; }
printf '%s\n\n## 변경 사항\n%s\n\n## 설치 파일\n' "$SOURCE" "$SECTION"
for f in dist/*.apk; do
  case "$f" in *-phone-*) d="휴대폰(Android 8.0 이상)";; *) d="M100 워치(Android 4.4 이상)";; esac
  printf -- '- `%s` — %s\n' "$(basename "$f")" "$d"
done
printf '\n서명 인증서 SHA-256: `%s`\n' "$CERT"
