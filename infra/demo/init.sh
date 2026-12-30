#!/bin/sh
set -eu
export RESERVEX_APP_PASSWORD RESERVEX_MIGRATION_PASSWORD
RESERVEX_APP_PASSWORD=$(cat /tmp/bootstrap/app)
RESERVEX_MIGRATION_PASSWORD=$(cat /tmp/bootstrap/migration)
psql -X -v ON_ERROR_STOP=1 -U postgres -d reservex < /tmp/bootstrap/bootstrap.sql
