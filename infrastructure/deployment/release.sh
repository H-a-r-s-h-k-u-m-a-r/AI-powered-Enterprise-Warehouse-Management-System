#!/usr/bin/env bash
set -Eeuo pipefail
umask 077

if [[ "$#" -ne 4 ]]; then
  printf 'Usage: bash release.sh /path/deployment.env /path/release-images.env /private/backups https://hostname\n' >&2
  exit 2
fi
config="$(realpath "$1")"
manifest="$(realpath "$2")"
backup_root="$(realpath "$3")"
origin="$4"
source_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
compose=(docker compose --env-file "$config" --env-file "$manifest" -f "$source_dir/compose.yml" --profile release)

for private in "$config" "$backup_root"; do
  mode="$(stat -c %a "$private")"
  if (( (8#$mode & 077) != 0 )); then
    printf 'Use owner-only permissions on the environment file and backup directory.\n' >&2
    exit 2
  fi
done
exec 9>"$backup_root/.warehouseos-release.lock"
flock -n 9

if [[ ! "$origin" =~ ^https://[a-z0-9]([a-z0-9.-]*[a-z0-9])?$ ]]; then
  printf 'Supply the external HTTPS origin.\n' >&2
  exit 2
fi
images="$("${compose[@]}" config --images)"
if grep -qvE '@sha256:[0-9a-f]{64}$' <<<"$images"; then
  printf 'Every deployment image must be pinned by digest.\n' >&2
  exit 2
fi
expected_host="$("${compose[@]}" config --format json |
  python3 -c 'import json,sys; print(json.load(sys.stdin)["services"]["edge"]["environment"]["WAREHOUSE_PUBLIC_HOST"])')"
if [[ "$origin" != "https://$expected_host" ]]; then
  printf 'The external origin must match the configured hostname.\n' >&2
  exit 2
fi
trap 'printf "Release failed. See the runbook and retain the database backup.\n" >&2' ERR

old_database="$("${compose[@]}" ps -aq postgres)"
if [[ -n "$old_database" ]]; then
  existing_image="$(docker inspect -f '{{.Config.Image}}' "$old_database")"
  if [[ "$existing_image" == *-bookworm* ]]; then
    printf 'The existing PostgreSQL volume uses Debian collation. Follow the isolated logical restore procedure before deploying the Alpine image.\n' >&2
    exit 2
  fi
fi
"${compose[@]}" pull postgres identity backend ai edge migrate
if [[ -n "$old_database" ]]; then
  "${compose[@]}" stop --timeout 60 edge
  "${compose[@]}" start postgres
  for ((attempt=0; attempt<45; attempt++)); do
    if "${compose[@]}" exec -T postgres pg_isready -h 127.0.0.1 -U warehouse_local_admin -d postgres >/dev/null; then break; fi
    sleep 1
  done
  psql=("${compose[@]}" exec -T postgres psql -X -Aqt -v ON_ERROR_STOP=1 -U warehouse_local_admin -d warehouse_os)
  if [[ "$("${psql[@]}" -c "SELECT to_regclass('scheduler.job_execution') IS NOT NULL")" == t ]]; then
    for ((attempt=0; attempt<60; attempt++)); do
      busy="$("${psql[@]}" -c "SELECT count(*) FROM scheduler.job_execution WHERE status IN ('RUNNING','CANCEL_REQUESTED')")"
      if [[ "$busy" == 0 ]]; then break; fi
      sleep 1
    done
    if [[ "$busy" != 0 ]]; then
      "${compose[@]}" start edge
      printf 'The scheduler still has active executions. Complete the drain before releasing.\n' >&2
      exit 1
    fi
  fi
  "${compose[@]}" stop --timeout 60 ai backend identity
else
  "${compose[@]}" up -d --wait --wait-timeout 180 --no-build postgres
fi

directory="$(mktemp -d "$backup_root/warehouseos-$(date -u +%Y%m%dT%H%M%SZ)-XXXXXXXX")"
for database in warehouse_os warehouse_identity; do
  dump="$directory/$database.dump"
  "${compose[@]}" exec -T postgres pg_dump -U warehouse_local_admin -Fc "$database" >"$dump.partial"
  "${compose[@]}" exec -T postgres pg_restore --list <"$dump.partial" >/dev/null
  mv "$dump.partial" "$dump"
done
(cd "$directory" && sha256sum -- *.dump > SHA256SUMS)
printf 'Verified archives stored in %s\n' "$directory"

"${compose[@]}" up -d --wait --wait-timeout 180 --no-build postgres
"${compose[@]}" run --rm --no-deps -T migrate
"${compose[@]}" up -d --wait --wait-timeout 240 --no-build backend ai identity edge
for ((attempt=0; attempt<12; attempt++)); do
  if python3 "$source_dir/check-public.py" "$origin"; then exit 0; fi
  sleep 5
done
printf 'The external HTTPS smoke did not pass. Deployment requires operator review.\n' >&2
exit 1
