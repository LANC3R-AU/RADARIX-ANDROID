#!/bin/sh
set -eu
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres <<SQL
CREATE ROLE radarix LOGIN PASSWORD '$(cat /run/secrets/app_password)';
CREATE ROLE identity_service LOGIN PASSWORD '$(cat /run/secrets/identity_password)';
CREATE DATABASE radarix OWNER radarix;
CREATE DATABASE identity_service OWNER identity_service;
REVOKE CONNECT ON DATABASE radarix FROM PUBLIC;
REVOKE CONNECT ON DATABASE identity_service FROM PUBLIC;
GRANT CONNECT ON DATABASE radarix TO radarix;
GRANT CONNECT ON DATABASE identity_service TO identity_service;
SQL
