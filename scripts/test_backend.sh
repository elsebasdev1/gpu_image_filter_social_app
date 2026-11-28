#!/bin/sh
# Pruebas JUnit del backend (unitarias, de capa web y de repositorios contra el Postgres real de Supabase) + cobertura JaCoCo.
# Requiere el stack de Supabase arriba y el .env raíz (scripts/sync-env.sh). Maven corre en un contenedor: no hace falta JDK en el anfitrión.
set -e
cd "$(dirname "$0")/.."
docker run --rm --network upsglam-net --env-file .env -e IT_DB=1 \
  -v "$PWD/backend":/src -v m2cache:/root/.m2 -w /src maven:3.9-eclipse-temurin-21 mvn -B test "$@"
echo "Informe de cobertura: backend/target/site/jacoco/index.html"
