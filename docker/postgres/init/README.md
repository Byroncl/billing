# PostgreSQL init folder

Mounted read-only at `/docker-entrypoint-initdb.d` of the `kodicia-billing-db` container.

- Scripts here run **only the first time** the data volume `kodicia-billing-pgdata` is created. Editing them later has no effect on an existing volume.
- To re-run them, reset this project's data (this deletes the database of THIS project only):
  `docker compose -p kodicia-billing down -v`
- `01-init.sql` only sets the database timezone to UTC. The schema belongs to Flyway (`src/main/resources/db/migration`); never add tables or seed data here.
