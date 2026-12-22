#!/usr/bin/env bash
# ./gradlew 를 실행하되, 의존성 다운로드가 일시적으로 막히면(429, 5xx, 시간 초과) 쉬었다 다시 한다.
# GitHub 러너는 공용 IP 라 Maven Central 의 요청 제한에 걸리곤 한다. 받은 파일은 남으므로 재시도할수록 진행된다.
# 컴파일, lint, 테스트 실패는 재시도하지 않고 바로 실패시킨다.
set -uo pipefail
LOG="$(mktemp)"
TRANSIENT='status code (429|5[0-9][0-9]) from server|MavenArtifactFetcher|Could not (GET|HEAD) .*(timed out|Connection reset)|(Read|Connect) timed out'
for try in 1 2 3 4 5; do
  ./gradlew "$@" --no-daemon 2>&1 | tee "$LOG"
  rc=${PIPESTATUS[0]}
  [ "$rc" -eq 0 ] && exit 0
  if [ "$try" -eq 5 ] || ! grep -qE "$TRANSIENT" "$LOG"; then exit "$rc"; fi
  wait=$((try * ${RETRY_WAIT:-30}))
  echo "::warning::의존성 다운로드 제한으로 ${wait}초 뒤 다시 시도해요 ($try/5)"
  sleep "$wait"
done
