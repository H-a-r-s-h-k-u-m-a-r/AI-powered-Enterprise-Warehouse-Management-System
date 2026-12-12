#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(git rev-parse --show-toplevel)"
tmp="$(mktemp -d)"
children=()
cleanup() {
  for child in "${children[@]}"; do kill -TERM "$child" 2>/dev/null || true; done
  for child in "${children[@]}"; do wait "$child" 2>/dev/null || true; done
  docker rm -f -v warehouse-ci-keycloak warehouse-ci-postgres >/dev/null 2>&1 || true
  rm -rf -- "$tmp"
}
trap cleanup EXIT
sh backend/.mvn/install-linux-maven.sh "$tmp/maven"
maven="$tmp/maven/bin/mvn"

wait_http() {
  local url="$1"
  shift
  for ((attempt=0; attempt<120; attempt++)); do
    if curl -fsS --max-time 3 "$@" "$url" >/dev/null 2>&1; then return 0; fi
    sleep 1
  done
  printf 'Readiness failed for %s\n' "$url" >&2
  return 1
}

random_secret() { python -c 'import secrets; print(secrets.token_hex(32))'; }
export POSTGRES_PASSWORD="$(random_secret)" WAREHOUSE_DB_PASSWORD="$(random_secret)"
export WAREHOUSE_MIGRATION_PASSWORD="$(random_secret)" WAREHOUSE_DIAGNOSTICS_PASSWORD="$(random_secret)"
export WAREHOUSE_IDENTITY_DB_PASSWORD="$(random_secret)" KC_BOOTSTRAP_ADMIN_PASSWORD="$(random_secret)"
export WAREHOUSE_COPILOT_INTERNAL_TOKEN="$(random_secret)"
if [[ "${GITHUB_ACTIONS:-}" == true ]]; then
  for name in POSTGRES_PASSWORD WAREHOUSE_DB_PASSWORD WAREHOUSE_MIGRATION_PASSWORD WAREHOUSE_DIAGNOSTICS_PASSWORD \
              WAREHOUSE_IDENTITY_DB_PASSWORD KC_BOOTSTRAP_ADMIN_PASSWORD WAREHOUSE_COPILOT_INTERNAL_TOKEN; do
    printf '::add-mask::%s\n' "${!name}"
  done
fi

docker run -d --name warehouse-ci-postgres -p 127.0.0.1:55432:5432 \
  --mount "type=bind,src=$PWD/infrastructure/deployment/postgres/01-provision.sh,dst=/docker-entrypoint-initdb.d/01-provision.sh,readonly" \
  -e POSTGRES_USER=warehouse_local_admin -e POSTGRES_DB=postgres -e POSTGRES_PASSWORD \
  -e WAREHOUSE_DB_PASSWORD -e WAREHOUSE_MIGRATION_PASSWORD -e WAREHOUSE_DIAGNOSTICS_PASSWORD \
  -e WAREHOUSE_IDENTITY_DB_PASSWORD \
  postgres:18.7-bookworm@sha256:e742a2668255221388004f3a42b6150a2103f5054ab3a4a93ae9e4f01e551c35 >/dev/null
cp -R infrastructure/keycloak/themes/warehouseos "$tmp/warehouseos-theme"
mkdir -p "$tmp/warehouseos-theme/login/resources/fonts"
cp frontend/public/fonts/inter.woff2 frontend/public/fonts/Inter-OFL.txt "$tmp/warehouseos-theme/login/resources/fonts/"
chmod -R a+rX "$tmp/warehouseos-theme"
docker run -d --name warehouse-ci-keycloak -p 127.0.0.1:8180:8080 \
  --mount "type=bind,src=$tmp/warehouseos-theme,dst=/opt/keycloak/themes/warehouseos,readonly" \
  -e KC_BOOTSTRAP_ADMIN_USERNAME=ci-bootstrap -e KC_BOOTSTRAP_ADMIN_PASSWORD \
  quay.io/keycloak/keycloak:26.8.2@sha256:b12c63c23040beff917078db3d32acfefae21383dc96362cd4b47dd7a9e3ec43 \
  start-dev --hostname http://127.0.0.1:8180 >/dev/null
wait_http http://127.0.0.1:8180/realms/master/.well-known/openid-configuration
for ((attempt=0; attempt<90; attempt++)); do
  if docker exec warehouse-ci-postgres pg_isready -h 127.0.0.1 -U warehouse_local_admin -d postgres >/dev/null; then break; fi
  sleep 1
done
python infrastructure/ci/fixtures.py "$tmp/identities"
# shellcheck source=/dev/null
source "$tmp/identities"
if [[ "${GITHUB_ACTIONS:-}" == true ]]; then
  for name in WAREHOUSE_TEST_ADMIN_TOKEN WAREHOUSE_TEST_VIEWER_TOKEN WAREHOUSE_TEST_EXPIRED_TOKEN \
              WAREHOUSE_TEST_OTHER_AUDIENCE_TOKEN WAREHOUSE_TEST_OTHER_ISSUER_TOKEN WAREHOUSE_E2E_PASSWORD \
              WAREHOUSE_E2E_VIEWER_PASSWORD WAREHOUSE_TEST_SOURCE_CLIENT_SECRET WAREHOUSE_OPERATIONS_CLIENT_SECRET; do
    printf '::add-mask::%s\n' "${!name}"
  done
fi

docker exec -i warehouse-ci-postgres psql -X -v ON_ERROR_STOP=1 -U warehouse_local_admin -d postgres <<'SQL'
CREATE DATABASE warehouse_os_test OWNER warehouse_app;
REVOKE CONNECT ON DATABASE warehouse_os_test FROM PUBLIC;
GRANT CONNECT ON DATABASE warehouse_os_test TO warehouse_runtime, warehouse_diagnostics;
SQL
export WAREHOUSE_DB_URL=jdbc:postgresql://127.0.0.1:55432/warehouse_os_test WAREHOUSE_DB_USER=warehouse_runtime
export WAREHOUSE_TEST_POSTGRES=true WAREHOUSE_MIGRATION_USER=warehouse_app
export WAREHOUSE_UPGRADE_ADMIN_PASSWORD="$POSTGRES_PASSWORD"
export WAREHOUSE_RELEASE_DB_URL="$WAREHOUSE_DB_URL" WAREHOUSE_RELEASE_DB_USER="$WAREHOUSE_MIGRATION_USER"
export WAREHOUSE_RELEASE_DB_PASSWORD="$WAREHOUSE_MIGRATION_PASSWORD"
export WAREHOUSE_RELEASE_SCHEMA_VERSION="$(find backend/src/main/resources/db/migration -name 'V*__*.sql' -printf '%f\n' |
  sed -E 's/^V([0-9]+)__.*/\1/' | sort -n | tail -n 1)"

(cd backend && "$maven" -B -ntp -DskipTests package)
jar=backend/target/warehouseos-0.1.0-SNAPSHOT.jar
java -jar "$jar" migrate-release-database
docker exec -i -e PGPASSWORD="$WAREHOUSE_MIGRATION_PASSWORD" warehouse-ci-postgres \
  psql -X -v ON_ERROR_STOP=1 -h 127.0.0.1 -U warehouse_app -d warehouse_os_test \
  -v "issuer=$WAREHOUSE_OIDC_ISSUER" -v "subject=$WAREHOUSE_TEST_ADMIN_SUBJECT" <<'SQL'
BEGIN;
INSERT INTO iam.user_profile (issuer,subject,display_name) VALUES (:'issuer',:'subject','Verification administrator');
INSERT INTO iam.user_role (user_id,role_id,scope)
  SELECT actor.id,role.id,'GLOBAL' FROM iam.user_profile actor CROSS JOIN iam.role_master role
  WHERE actor.issuer=:'issuer' AND actor.subject=:'subject' AND role.code='PLATFORM_ADMIN';
COMMIT;
SQL

export WAREHOUSE_COPILOT_ENGINE_PORT=8093
(cd ai-engine && exec python -m uvicorn warehouse_copilot.service:app_factory --factory \
  --host 127.0.0.1 --port "$WAREHOUSE_COPILOT_ENGINE_PORT" --no-access-log) >"$tmp/engine.log" 2>&1 &
children+=("$!")
wait_http "http://127.0.0.1:$WAREHOUSE_COPILOT_ENGINE_PORT/internal/health" -H "Authorization: Bearer $WAREHOUSE_COPILOT_INTERNAL_TOKEN"
(cd backend && "$maven" -B -ntp verify)
python infrastructure/ci/verify-suites.py backend/target/surefire-reports

node frontend/e2e/fixtures/operations-receiver.mjs "$tmp/receiver.json" &
children+=("$!")
for ((attempt=0; attempt<40; attempt++)); do
  if [[ -s "$tmp/receiver.json" ]]; then break; fi
  sleep 1
done
receiver_port="$(python -c 'import json,sys; print(json.load(open(sys.argv[1]))["port"])' "$tmp/receiver.json")"
export WAREHOUSE_ENDPOINT_EDGE_RECEIVER="http://127.0.0.1:$receiver_port/warehouse-events"
export WAREHOUSE_OPERATIONS_WORKER_ENABLED=true WAREHOUSE_OPERATIONS_HOST_CODE=LOCAL
unset WAREHOUSE_MIGRATION_USER WAREHOUSE_MIGRATION_PASSWORD
java -jar "$jar" --spring.profiles.active=local --spring.flyway.enabled=false --server.port=18082 >"$tmp/backend.log" 2>&1 &
children+=("$!")
wait_http http://127.0.0.1:18082/actuator/health

export WAREHOUSE_BACKEND_ORIGIN=http://127.0.0.1:18082 WAREHOUSE_E2E_URL=http://127.0.0.1:5174
export VITE_WAREHOUSE_OIDC_URL=http://127.0.0.1:8180 VITE_WAREHOUSE_OIDC_REALM=warehouseos
export WAREHOUSE_E2E_VERIFY_REFRESH=true WAREHOUSE_E2E_BROWSER=msedge
export WAREHOUSE_E2E_OPERATIONS=true WAREHOUSE_E2E_COPILOT=true WAREHOUSE_E2E_WORKBENCH=true
export WAREHOUSE_E2E_SUPPORT=true WAREHOUSE_E2E_RECOVERY=true WAREHOUSE_E2E_PREDICTION=true WAREHOUSE_E2E_AUTOMATION=true
(cd frontend && exec node node_modules/vite/bin/vite.js --port 5174 --strictPort) >"$tmp/vite.log" 2>&1 &
children+=("$!")
wait_http "$WAREHOUSE_E2E_URL"
(cd frontend && npm run test:e2e -- --timeout=240000)
