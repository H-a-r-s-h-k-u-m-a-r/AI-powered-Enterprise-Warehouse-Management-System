#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(git rev-parse --show-toplevel)"
tmp="$(mktemp -d)"
deployment="$PWD/infrastructure/deployment"
compose=(docker compose -p warehouseos-ci -f "$deployment/compose.yml" -f "$tmp/compose.test.yml" --profile release)
cleanup() {
  "${compose[@]}" down -v >/dev/null 2>&1 || true
  rm -rf -- "$tmp"
}
trap cleanup EXIT

export WAREHOUSE_PUBLIC_HOST=warehouseos.localhost WAREHOUSE_TLS_EMAIL=ci@example.invalid
export WAREHOUSE_REALM_FILE="$tmp/realm.json"
export WAREHOUSE_BACKEND_IMAGE=warehouseos-ci/backend:verified WAREHOUSE_AI_IMAGE=warehouseos-ci/ai:verified
export WAREHOUSE_EDGE_IMAGE=warehouseos-ci/edge:verified WAREHOUSE_IDENTITY_IMAGE=warehouseos-ci/identity:verified
export WAREHOUSE_POSTGRES_IMAGE=warehouseos-ci/postgres:verified
export WAREHOUSE_RELEASE_SCHEMA_VERSION="$(find backend/src/main/resources/db/migration -name 'V*__*.sql' -printf '%f\n' |
  sed -E 's/^V([0-9]+)__.*/\1/' | sort -n | tail -n 1)"
for name in WAREHOUSE_POSTGRES_ADMIN_PASSWORD WAREHOUSE_MIGRATION_PASSWORD WAREHOUSE_DB_PASSWORD \
            WAREHOUSE_DIAGNOSTICS_PASSWORD WAREHOUSE_IDENTITY_DB_PASSWORD WAREHOUSE_COPILOT_INTERNAL_TOKEN; do
  value="$(python -c 'import secrets; print(secrets.token_hex(32))')"
  if [[ "${GITHUB_ACTIONS:-}" == true ]]; then printf '::add-mask::%s\n' "$value"; fi
  export "$name=$value"
done
python "$deployment/render-realm.py" "$WAREHOUSE_PUBLIC_HOST" "$WAREHOUSE_REALM_FILE"
chmod 644 "$WAREHOUSE_REALM_FILE"
sed '/^{$WAREHOUSE_EDGE_SITE} {/a\	tls internal' frontend/Caddyfile >"$tmp/Caddyfile"
chmod 644 "$tmp/Caddyfile"
cat >"$tmp/compose.test.yml" <<YAML
services:
  edge:
    volumes:
      - $tmp/Caddyfile:/etc/caddy/Caddyfile:ro
YAML

"${compose[@]}" config -q
"${compose[@]}" build postgres backend ai identity edge
"${compose[@]}" up -d --no-build --wait --wait-timeout 180 postgres
"${compose[@]}" run --rm --no-deps -T migrate
"${compose[@]}" up -d --no-build --wait --wait-timeout 240 edge
"${compose[@]}" cp edge:/data/caddy/pki/authorities/local/root.crt "$tmp/root.crt"
python "$deployment/check-public.py" "https://$WAREHOUSE_PUBLIC_HOST" --ca-file "$tmp/root.crt"

scanner=aquasec/trivy:0.70.0@sha256:be1190afcb28352bfddc4ddeb71470835d16462af68d310f9f4bca710961a41e
mkdir "$tmp/cache"
scan_status=0
for image in "$WAREHOUSE_BACKEND_IMAGE" "$WAREHOUSE_AI_IMAGE" "$WAREHOUSE_EDGE_IMAGE" "$WAREHOUSE_IDENTITY_IMAGE" \
  "$WAREHOUSE_POSTGRES_IMAGE"; do
  printf 'Scanning %s\n' "$image"
  docker save "$image" -o "$tmp/image.tar"
  if ! docker run --rm --user "$(id -u):$(id -g)" -v "$tmp/cache:/cache" -v "$tmp/image.tar:/scan/image.tar:ro" "$scanner" \
    image --cache-dir /cache --input /scan/image.tar --scanners vuln,secret --severity HIGH,CRITICAL --exit-code 1; then
    scan_status=1
  fi
done
exit "$scan_status"
