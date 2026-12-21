#!/usr/bin/env bash
set -euo pipefail

base_url="${RELEASE_BASE_URL:-http://127.0.0.1:8080}"
base_url="${base_url%/}"

request_body() {
  local path="$1"
  curl --fail --silent --show-error --max-time 10 "${base_url}${path}"
}

health="$(request_body "/actuator/health")"
case "$health" in
  *'"status":"UP"'*) ;;
  *) echo "release smoke: health is not UP" >&2; exit 1 ;;
esac

readiness="$(request_body "/actuator/health/readiness")"
case "$readiness" in
  *'"status":"UP"'*) ;;
  *) echo "release smoke: readiness is not UP" >&2; exit 1 ;;
esac

shell_status="$(curl --silent --show-error --max-time 10 --output /dev/null --write-out '%{http_code}' "${base_url}/web/index.html")"
if [ "$shell_status" != "200" ]; then
  echo "release smoke: Mini App shell returned HTTP ${shell_status}" >&2
  exit 1
fi

if [ "${RELEASE_WEB_API_EXPECTED:-false}" = "true" ]; then
  api_status="$(curl --silent --show-error --max-time 10 --output /dev/null --write-out '%{http_code}' "${base_url}/api/web/portfolio")"
  if [ "$api_status" != "401" ]; then
    echo "release smoke: unauthenticated web API returned HTTP ${api_status}" >&2
    exit 1
  fi
fi

printf '%s\n' "release smoke: health, readiness and Mini App shell passed"
