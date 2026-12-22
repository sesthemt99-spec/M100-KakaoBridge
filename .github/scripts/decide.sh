#!/usr/bin/env bash
# 릴리스할지 판단해 publish / prerelease / version / tag 를 GITHUB_OUTPUT 에 쓴다.
# 입력(env): EVENT, PR_TITLE(병합 PR), REF_NAME(태그 푸시)
set -euo pipefail
VERSION="$(sed -n 's/^bridge\.versionName=//p' gradle.properties | tr -d '[:space:]')"
if ! [[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "::error::gradle.properties 의 bridge.versionName('$VERSION')이 X.Y.Z 형식이 아니에요."; exit 1
fi
PUBLISH=false; PRERELEASE=false; TAG="v$VERSION"

if [ "$EVENT" = push ]; then
  # 프리릴리스 태그 직접 푸시 (vX.Y.Z-rc.N, -beta.N, 예전 표기 -rcN)
  TAG="$REF_NAME"
  if ! [[ "$TAG" =~ ^v([0-9]+\.[0-9]+\.[0-9]+)-(rc|beta|alpha|pre)\.?[0-9]+$ ]]; then
    echo "::error::지원하지 않는 태그 '$TAG' (vX.Y.Z-rc.N 또는 vX.Y.Z-beta.N)"; exit 1
  fi
  if [ "${BASH_REMATCH[1]}" != "$VERSION" ]; then
    echo "::error::태그 $TAG 와 앱 버전 $VERSION 이 달라요."; exit 1
  fi
  PUBLISH=true; PRERELEASE=true; WHY="프리릴리스 태그 푸시"
else
  # 정식 태그(vX.Y.Z)만 비교한다.
  LATEST="$(git tag --list 'v*' | grep -E '^v[0-9]+\.[0-9]+\.[0-9]+$' | sort -V | tail -n1 || true)"
  HIGHEST="$(printf '%s\n%s\n' "${LATEST#v}" "$VERSION" | sort -V | tail -n1)"
  BUMPED=false
  if [ "$VERSION" != "${LATEST#v}" ] && [ "$HIGHEST" = "$VERSION" ]; then BUMPED=true; fi
  TITLE="$(printf '%s' "${PR_TITLE:-}" | tr '[:upper:]' '[:lower:]')"

  if [ "$EVENT" = workflow_dispatch ]; then PUBLISH=true; WHY="수동 실행"
  elif [[ "$TITLE" == *"[no-release]"* || "$TITLE" == *"[skip release]"* ]]; then WHY="PR 제목에 [no-release]"
  elif [[ "$TITLE" == *"[release]"* ]]; then PUBLISH=true; WHY="PR 제목에 [release]"
  elif [ "$BUMPED" = true ]; then PUBLISH=true; WHY="버전 상승 (${LATEST:-태그 없음} → v$VERSION)"
  else WHY="[release] 없음, 버전 변동 없음"; fi

  if [ "$PUBLISH" = true ]; then
    if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
      PUBLISH=false; WHY="태그 $TAG 가 이미 있어 건너뜀. gradle.properties 의 버전을 올려 다시 병합하세요"; echo "::notice::$WHY"
    elif [ "$BUMPED" = false ]; then
      PUBLISH=false; WHY="$TAG 가 최신 정식 태그 $LATEST 보다 낮아 건너뜀"; echo "::warning::$WHY"
    fi
  fi
fi

echo "publish=$PUBLISH prerelease=$PRERELEASE tag=$TAG · $WHY"
printf 'publish=%s\nprerelease=%s\nversion=%s\ntag=%s\n' "$PUBLISH" "$PRERELEASE" "$VERSION" "$TAG" >> "${GITHUB_OUTPUT:-/dev/null}"
printf '### 릴리스 판단\n- 태그: `%s`\n- 릴리스: **%s** — %s\n' "$TAG" "$PUBLISH" "$WHY" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
