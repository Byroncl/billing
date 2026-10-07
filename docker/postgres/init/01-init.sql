-- Runs once, when the data volume is created (docker-entrypoint-initdb.d), against POSTGRES_DB.
-- Idempotent and minimal on purpose: the schema belongs to Flyway migrations, not to this folder.
DO $$
BEGIN
    EXECUTE format('ALTER DATABASE %I SET timezone TO %L', current_database(), 'UTC');
END
$$;
