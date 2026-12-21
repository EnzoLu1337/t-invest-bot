#!/usr/bin/env bash
set -euo pipefail

backup_path="${1:-}"
if [ -z "$backup_path" ] || [ ! -f "$backup_path" ]; then
  echo "usage: $0 PATH_TO_CUSTOM_FORMAT_PG_DUMP" >&2
  exit 2
fi

if ! command -v pg_restore >/dev/null 2>&1; then
  echo "pg_restore is required to verify a PostgreSQL custom-format backup" >&2
  exit 2
fi

listing="$(pg_restore --list "$backup_path")"
case "$listing" in
  *TABLE*|*TABLE\ DATA*) ;;
  *) echo "backup verification: no table entries found" >&2; exit 1 ;;
esac

printf '%s\n' "backup verification: archive is readable and contains table entries"
