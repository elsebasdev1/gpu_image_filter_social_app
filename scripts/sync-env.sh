#!/bin/sh
# Crea el .env de la raíz (el que usa docker-compose.yml) a partir de .env.example y de supabase/.env.
#   sh scripts/sync-env.sh            crea .env si no existe
#   sh scripts/sync-env.sh --force    lo regenera (sobrescribe el existente)
# Opcional: SUPABASE_PUBLIC_URL=http://<IP>:8080/supabase sh scripts/sync-env.sh --force
#
# Parte de .env.example (conserva sus comentarios en español) y solo rellena los valores secretos o derivados:
#   SUPABASE_ANON_KEY         <- ANON_KEY de supabase/.env
#   SUPABASE_SERVICE_ROLE_KEY <- SERVICE_ROLE_KEY
#   SUPABASE_JWT_SECRET       <- JWT_SECRET
#   DB_PASSWORD               <- POSTGRES_PASSWORD
# El .env contiene secretos de servidor: está en .gitignore y nunca va en el código ni en la APK.
set -e
cd "$(dirname "$0")/.."
[ -f supabase/.env ] || { echo "Falta supabase/.env: primero ejecuta  cd supabase && cp .env.example .env && sh utils/generate-keys.sh --update-env"; exit 1; }
if [ -f .env ] && [ "$1" != "--force" ]; then echo ".env ya existe (usa --force para regenerarlo)"; exit 0; fi

get() { grep -E "^$1=" supabase/.env | head -1 | cut -d= -f2-; }
# fijar CLAVE VALOR: reemplaza la línea CLAVE=... del .env (ENVIRON evita que awk interprete barras del valor)
fijar() { V="$2" awk -v k="$1" 'BEGIN{FS=OFS="="} $1==k {print k "=" ENVIRON["V"]; next} {print}' .env > .env.tmp && mv .env.tmp .env; }

cp .env.example .env
fijar SUPABASE_ANON_KEY "$(get ANON_KEY)"
fijar SUPABASE_SERVICE_ROLE_KEY "$(get SERVICE_ROLE_KEY)"
fijar SUPABASE_JWT_SECRET "$(get JWT_SECRET)"
fijar DB_PASSWORD "$(get POSTGRES_PASSWORD)"
[ -n "$SUPABASE_PUBLIC_URL" ] && fijar SUPABASE_PUBLIC_URL "$SUPABASE_PUBLIC_URL"
chmod 600 .env
echo ".env generado a partir de .env.example (SUPABASE_PUBLIC_URL=$(grep -E '^SUPABASE_PUBLIC_URL=' .env | cut -d= -f2-))"
