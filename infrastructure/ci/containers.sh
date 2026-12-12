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
            WAREHOUSE_DIAGNOSTICS_PASSWORD WAREHOUSE_IDENTITY_DB_PASSWORD WAREHOUSE_COPILOT_INTERNAL_TOKEN \
            WAREHOUSE_CI_OIDC_PASSWORD; do
  value="$(python -c 'import secrets; print(secrets.token_hex(32))')"
  if [[ "${GITHUB_ACTIONS:-}" == true ]]; then printf '::add-mask::%s\n' "$value"; fi
  export "$name=$value"
done
python "$deployment/render-realm.py" "$WAREHOUSE_PUBLIC_HOST" "$WAREHOUSE_REALM_FILE"
export WAREHOUSE_CI_OIDC_SUBJECT="$(python -c 'import uuid; print(uuid.uuid4())')"
python - "$WAREHOUSE_REALM_FILE" <<'PY'
import json
import os
from pathlib import Path
import sys

path = Path(sys.argv[1])
realm = json.loads(path.read_text(encoding="utf-8"))
realm["users"] = [{
    "id": os.environ["WAREHOUSE_CI_OIDC_SUBJECT"],
    "username": "ci-container-reviewer",
    "firstName": "CI",
    "lastName": "Reviewer",
    "email": "ci-container-reviewer@example.invalid",
    "emailVerified": True,
    "enabled": True,
    "credentials": [{"type": "password", "value": os.environ["WAREHOUSE_CI_OIDC_PASSWORD"], "temporary": False}],
}]
path.write_text(json.dumps(realm), encoding="utf-8")
PY
chmod 644 "$WAREHOUSE_REALM_FILE"
sed '/^{$WAREHOUSE_EDGE_SITE} {/a\	tls internal' frontend/Caddyfile >"$tmp/Caddyfile"
chmod 644 "$tmp/Caddyfile"
cat >"$tmp/compose.test.yml" <<YAML
services:
  edge:
    ports: !reset []
    volumes:
      - $tmp/Caddyfile:/etc/caddy/Caddyfile:ro
YAML

"${compose[@]}" config -q
"${compose[@]}" build postgres backend ai identity edge
"${compose[@]}" up -d --no-build --wait --wait-timeout 180 postgres
"${compose[@]}" run --rm --no-deps -T migrate
"${compose[@]}" exec -T -e PGPASSWORD="$WAREHOUSE_MIGRATION_PASSWORD" postgres \
  psql -X -v ON_ERROR_STOP=1 -h 127.0.0.1 -U warehouse_app -d warehouse_os \
  -v "issuer=https://$WAREHOUSE_PUBLIC_HOST/realms/warehouseos" -v "subject=$WAREHOUSE_CI_OIDC_SUBJECT" <<'SQL'
INSERT INTO iam.user_profile (issuer, subject, display_name)
VALUES (:'issuer', :'subject', 'CI container reviewer');
SQL
"${compose[@]}" up -d --no-build --wait --wait-timeout 240 edge
"${compose[@]}" cp edge:/data/caddy/pki/authorities/local/root.crt "$tmp/root.crt"
chmod 644 "$tmp/root.crt"
edge_container=$("${compose[@]}" ps -q edge)
edge_address="$(docker inspect --format '{{(index .NetworkSettings.Networks "warehouseos-ci_ingress").IPAddress}}' "$edge_container")"
probe=(docker run --rm --network warehouseos-ci_ingress --add-host "$WAREHOUSE_PUBLIC_HOST:$edge_address"
  -v "$tmp/root.crt:/checks/root.crt:ro"
  -v "$deployment/check-public.py:/checks/check-public.py:ro"
  -v "$PWD/infrastructure/ci/check-container-auth.py:/checks/check-container-auth.py:ro"
  -e WAREHOUSE_CI_OIDC_PASSWORD "$WAREHOUSE_AI_IMAGE")
"${probe[@]}" python /checks/check-public.py "https://$WAREHOUSE_PUBLIC_HOST" --ca-file /checks/root.crt
"${probe[@]}" python /checks/check-container-auth.py "https://$WAREHOUSE_PUBLIC_HOST" /checks/root.crt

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
