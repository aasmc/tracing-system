#!/bin/sh
set -eu

: "${TC_MIGRATOR_PASSWORD:?set TC_MIGRATOR_PASSWORD}"
: "${TC_INGESTER_PASSWORD:?set TC_INGESTER_PASSWORD}"
: "${TC_QUERY_PASSWORD:?set TC_QUERY_PASSWORD}"

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
    -v db_name="$POSTGRES_DB" \
    -v migrator_password="$TC_MIGRATOR_PASSWORD" \
    -v ingester_password="$TC_INGESTER_PASSWORD" \
    -v query_password="$TC_QUERY_PASSWORD" <<'SQL'
SELECT format('CREATE ROLE tc_owner NOLOGIN')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'tc_owner') \gexec

SELECT format('CREATE ROLE tc_migrator LOGIN PASSWORD %L', :'migrator_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'tc_migrator') \gexec
SELECT format('CREATE ROLE tc_ingester LOGIN PASSWORD %L', :'ingester_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'tc_ingester') \gexec
SELECT format('CREATE ROLE tc_query LOGIN PASSWORD %L', :'query_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'tc_query') \gexec

SELECT format('ALTER ROLE tc_migrator LOGIN PASSWORD %L', :'migrator_password') \gexec
SELECT format('ALTER ROLE tc_ingester LOGIN PASSWORD %L', :'ingester_password') \gexec
SELECT format('ALTER ROLE tc_query LOGIN PASSWORD %L', :'query_password') \gexec
GRANT tc_owner TO tc_migrator;

CREATE SCHEMA IF NOT EXISTS tc AUTHORIZATION tc_owner;
ALTER SCHEMA tc OWNER TO tc_owner;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO PUBLIC;
SELECT format('ALTER DATABASE %I SET timezone TO %L', :'db_name', 'UTC') \gexec
SQL
