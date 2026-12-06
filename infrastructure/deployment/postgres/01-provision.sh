#!/bin/sh
set -eu

psql -X --set ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres <<'SQL'
\getenv migration_password WAREHOUSE_MIGRATION_PASSWORD
\getenv runtime_password WAREHOUSE_DB_PASSWORD
\getenv diagnostics_password WAREHOUSE_DIAGNOSTICS_PASSWORD
\getenv identity_password WAREHOUSE_IDENTITY_DB_PASSWORD

CREATE ROLE warehouse_app LOGIN PASSWORD :'migration_password';
CREATE ROLE warehouse_runtime LOGIN PASSWORD :'runtime_password';
CREATE ROLE warehouse_diagnostics LOGIN NOINHERIT PASSWORD :'diagnostics_password';
CREATE ROLE warehouse_identity LOGIN PASSWORD :'identity_password';

ALTER ROLE warehouse_diagnostics SET default_transaction_read_only TO on;
ALTER ROLE warehouse_diagnostics SET search_path TO pg_catalog;
ALTER ROLE warehouse_diagnostics SET statement_timeout TO '2500ms';
ALTER ROLE warehouse_diagnostics SET lock_timeout TO '200ms';
ALTER ROLE warehouse_diagnostics SET idle_in_transaction_session_timeout TO '15s';

CREATE DATABASE warehouse_os OWNER warehouse_app;
CREATE DATABASE warehouse_identity OWNER warehouse_identity;
REVOKE CONNECT ON DATABASE warehouse_os FROM PUBLIC;
REVOKE CONNECT ON DATABASE warehouse_identity FROM PUBLIC;
GRANT CONNECT ON DATABASE warehouse_os TO warehouse_runtime, warehouse_diagnostics;
SQL
