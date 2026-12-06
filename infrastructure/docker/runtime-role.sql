-- Run as database owner, after migrations, in the intended Messenger database only.
-- Review and set the login password separately with psql \password; no plaintext here.
-- This creates a new runtime principal; it does not alter the existing operator account.
\set ON_ERROR_STOP on
BEGIN;
CREATE ROLE mango_runtime LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO mango_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO mango_runtime;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO mango_runtime;
-- Future migrations must run as this script's current database owner or repeat
-- ALTER DEFAULT PRIVILEGES FOR ROLE <actual_migration_owner> explicitly.
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO mango_runtime;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO mango_runtime;
-- Runtime must never edit Flyway bookkeeping even though it can read app data.
REVOKE ALL ON TABLE flyway_schema_history FROM mango_runtime;
COMMIT;
