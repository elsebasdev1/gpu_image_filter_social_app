#!/bin/sh
# Aplica supabase/migrations/*.sql (en orden) y seed.sql al Postgres del contenedor supabase-db.
# Lleva el registro en public.schema_migrations: solo ejecuta las que faltan. Uso: sh supabase/migrate.sh
set -e
cd "$(dirname "$0")"
PSQL="docker exec -i supabase-db psql -U postgres -d postgres -v ON_ERROR_STOP=1 -q"
$PSQL -c "create table if not exists public.schema_migrations (version text primary key, applied_at timestamptz not null default now());"
for f in migrations/*.sql; do
  v=$(basename "$f")
  done_already=$($PSQL -tA -c "select 1 from public.schema_migrations where version='$v'")
  if [ -z "$done_already" ]; then
    echo ">> aplicando $v"
    { echo "begin;"; cat "$f"; echo "insert into public.schema_migrations(version) values ('$v');"; echo "commit;"; } | $PSQL
  else
    echo "-- $v ya aplicada"
  fi
done
echo ">> seed.sql"
$PSQL < seed.sql
$PSQL -c "revoke all on public.schema_migrations from anon, authenticated;"
echo OK
