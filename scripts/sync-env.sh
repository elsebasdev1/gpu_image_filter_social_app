#!/bin/sh
# Genera el .env raíz (usado por docker-compose.yml) a partir de supabase/.env. No sobrescribe un .env existente
# salvo con --force. El .env contiene secretos de servidor: está en .gitignore y nunca va en el código ni en la APK.
set -e
cd "$(dirname "$0")/.."
[ -f supabase/.env ] || { echo "Falta supabase/.env (ejecute supabase/utils/generate-keys.sh primero)"; exit 1; }
if [ -f .env ] && [ "$1" != "--force" ]; then echo ".env ya existe (use --force para regenerarlo)"; exit 0; fi
get() { grep -E "^$1=" supabase/.env | head -1 | cut -d= -f2-; }
cat > .env <<ENV
# Generado por scripts/sync-env.sh a partir de supabase/.env
SUPABASE_URL=http://supabase-gateway:8000
SUPABASE_PUBLIC_URL=${SUPABASE_PUBLIC_URL:-http://localhost:8080/supabase}
SUPABASE_ANON_KEY=$(get ANON_KEY)
SUPABASE_SERVICE_ROLE_KEY=$(get SERVICE_ROLE_KEY)
SUPABASE_JWT_SECRET=$(get JWT_SECRET)
DB_URL=r2dbc:postgresql://supabase-db:5432/postgres
DB_USER=postgres
DB_PASSWORD=$(get POSTGRES_PASSWORD)
GPU_SERVICE_URL=http://gpu-service:8000
GPU_ORDINAL=0
MAX_UPLOAD_MB=16
MAX_PIXELES=16000000
MAX_LADO=6000
TAMANO_COLA=8
TIEMPO_MAX_COLA_S=120
ENV
chmod 600 .env
echo ".env generado"
