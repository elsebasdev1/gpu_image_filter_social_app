#!/bin/bash
# Prueba de humo del modelo relacional, RLS y constraints contra el Supabase local.
# Uso: bash supabase/tests/smoke.sh      (requiere el stack arriba y migraciones aplicadas)
# Crea usuarios @test.local, los limpia al inicio y al final. Imprime PASS/FAIL por comprobación.
cd "$(dirname "$0")/.." || exit 1
set -a; . ./.env; set +a
API=${API:-http://localhost:8000}
PW='Prueba12345!'
P="docker exec -i supabase-db psql -U postgres -d postgres -v ON_ERROR_STOP=1 -tA"
FAILS=0
ok(){ echo "PASS  $1"; }
bad(){ echo "FAIL  $1  -> $2"; FAILS=$((FAILS+1)); }
expect_err(){ # $1 nombre, $2 patrón esperado en el error, resto: SQL
  local name=$1 pat=$2; shift 2
  out=$($P -c "$*" 2>&1); if echo "$out" | grep -qiE "$pat"; then ok "$name"; else bad "$name" "$out"; fi; }
cleanup(){ $P -c "delete from auth.users where email like '%@test.local'" >/dev/null; }
cleanup

signup(){ for i in 1 2 3 4 5; do
  id=$(curl -s -X POST $API/auth/v1/signup -H "apikey: $ANON_KEY" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$1\",\"password\":\"$PW\"}" | python3 -c "import sys,json;print(json.load(sys.stdin).get('user',{}).get('id',''))")
  [ -n "$id" ] && { echo "$id"; return; }; sleep 2; done; }
login(){ curl -s -X POST "$API/auth/v1/token?grant_type=password" -H "apikey: $ANON_KEY" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$1\",\"password\":\"$PW\"}" | python3 -c "import sys,json;print(json.load(sys.stdin).get('access_token',''))"; }
rest(){ # $1 método, $2 ruta, $3 token, $4 cuerpo opcional -> "codigo cuerpo"
  curl -s -w ' %{http_code}' -X "$1" "$API/rest/v1/$2" -H "apikey: $ANON_KEY" -H "Authorization: Bearer $3" \
    -H 'Content-Type: application/json' -H 'Prefer: return=representation' ${4:+-d "$4"}; }

A=$(signup alice@test.local); B=$(signup bob@test.local)
[ -n "$A" ] && [ -n "$B" ] && ok "registro de dos usuarios en Supabase Auth" || { bad "registro" "A=$A B=$B"; exit 1; }
TA=$(login alice@test.local); TB=$(login bob@test.local)
[ -n "$TA" ] && [ -n "$TB" ] && ok "inicio de sesión (JWT emitido)" || bad "login" "sin token"

[ "$($P -c "select count(*) from profiles where id in ('$A','$B')")" = 2 ] && ok "trigger crea el perfil de cada usuario" || bad "perfiles" "faltan"

J=$($P -c "insert into processing_jobs(user_id,filter_code,status,original_path,result_path,idempotency_key) values ('$A','media','DONE','a/o.png','a/r.png','key-12345678') returning id" | head -1)
[ -n "$J" ] && ok "job DONE insertado" || bad "job" "no insertó"
$P -c "insert into gpu_metrics(job_id,user_id,filter_code,status,launched,width,height,block_x,block_y,grid_x,grid_y,total_threads,kernel_ms) values ('$J','$A','media','DONE',true,100,100,256,1,40,1,10240,1.5)" >/dev/null 2>&1 \
  && ok "métricas coherentes aceptadas (256*1*40*1 = 10240 hilos)" || bad "métricas válidas" "rechazadas"
expect_err "métricas con total_threads incoherente rechazadas" "metrics_threads_match" \
  "insert into gpu_metrics(job_id,user_id,filter_code,status,launched,width,height,block_x,block_y,grid_x,grid_y,total_threads,kernel_ms) values (gen_random_uuid(),'$A','media','DONE',true,1,1,256,1,40,1,999,1.5)"
expect_err "métricas de job inexistente rechazadas (FK compuesta)" "foreign key|violates" \
  "insert into gpu_metrics(job_id,user_id,filter_code,status,launched) values (gen_random_uuid(),'$A','media','FAILED',false)"
JF=$($P -c "insert into processing_jobs(user_id,filter_code,status,original_path,error_code,error_message) values ('$A','media','FAILED','a/f.png','gpu_no_disponible','sin GPU') returning id" | head -1)
$P -c "insert into gpu_metrics(job_id,user_id,filter_code,status,launched) values ('$JF','$A','media','FAILED',false)" >/dev/null 2>&1 \
  && ok "fallo previo al lanzamiento: métricas con launched=false y campos NULL" || bad "métricas de fallo" "rechazadas"
expect_err "fallo previo al lanzamiento no admite valores inventados" "metrics_launch_consistent" \
  "update gpu_metrics set kernel_ms = 5 where job_id='$JF'"
expect_err "envío duplicado (misma idempotency_key) rechazado" "duplicate key|unique" \
  "insert into processing_jobs(user_id,filter_code,original_path,idempotency_key) values ('$A','media','x','key-12345678')"
expect_err "job FAILED sin mensaje de error rechazado" "job_failed_has_error" \
  "insert into processing_jobs(user_id,filter_code,status,original_path) values ('$A','media','FAILED','x')"
JP=$($P -c "insert into processing_jobs(user_id,filter_code,original_path) values ('$A','sepia','a/p.png') returning id" | head -1)
expect_err "no se publica un job PENDING" "estado DONE" "insert into posts(user_id,job_id,image_path) values ('$A','$JP','a/p.png')"
expect_err "no se publica el job de otro usuario" "foreign key|violates" "insert into posts(user_id,job_id,image_path) values ('$B','$J','b/p.png')"
PID=$($P -c "insert into posts(user_id,job_id,image_path,caption) values ('$A','$J','a/p.png','hola') returning id" | head -1)
[ -n "$PID" ] && ok "A publica su resultado DONE" || bad "publicar" "falló"

echo "--- permisos (RLS) vía API REST con JWT de usuario"
r=$(rest GET "processing_jobs?select=id" "$TB"); [ "$r" = "[] 200" ] && ok "B no ve jobs de A" || bad "aislamiento de jobs" "$r"
r=$(rest GET "gpu_metrics?select=job_id" "$TB"); [ "$r" = "[] 200" ] && ok "B no ve métricas de A" || bad "aislamiento de métricas" "$r"
r=$(rest GET "processing_jobs?select=id" "$TA"); echo "$r" | grep -q "$J" && ok "A ve su propio historial" || bad "historial propio" "$r"
r=$(rest GET "feed?select=username,caption,like_count,liked_by_me" "$TB"); echo "$r" | grep -q '"username":"alice"' && ok "B ve en el feed la publicación de A" || bad "feed" "$r"
r=$(rest POST "likes" "$TB" "{\"post_id\":\"$PID\",\"user_id\":\"$B\"}"); echo "$r" | grep -q ' 201$' && ok "B da like" || bad "like" "$r"
r=$(rest POST "likes" "$TB" "{\"post_id\":\"$PID\",\"user_id\":\"$A\"}"); echo "$r" | grep -q ' 403$' && ok "B no puede dar like en nombre de A" || bad "like suplantado" "$r"
r=$(rest POST "likes" "$TB" "{\"post_id\":\"$PID\",\"user_id\":\"$B\"}"); echo "$r" | grep -q ' 409$' && ok "like duplicado rechazado (409)" || bad "like duplicado" "$r"
r=$(rest GET "feed?select=like_count,liked_by_me" "$TB"); echo "$r" | grep -q '"like_count":1,"liked_by_me":true' && ok "feed refleja like_count=1 y liked_by_me" || bad "contadores" "$r"
r=$(rest POST "comments" "$TB" "{\"post_id\":\"$PID\",\"user_id\":\"$B\",\"body\":\"bonito\"}"); echo "$r" | grep -q ' 201$' && ok "B comenta" || bad "comentario" "$r"
r=$(rest POST "comments" "$TB" "{\"post_id\":\"$PID\",\"user_id\":\"$B\",\"body\":\"   \"}"); echo "$r" | grep -q ' 400$' && ok "comentario vacío rechazado" || bad "comentario vacío" "$r"
r=$(rest DELETE "posts?id=eq.$PID" "$TB"); [ "$r" = "[] 200" ] && ok "B no puede borrar la publicación de A (0 filas)" || bad "borrado ajeno" "$r"
r=$(rest PATCH "posts?id=eq.$PID" "$TB" '{"caption":"hack"}'); [ "$r" = "[] 200" ] && ok "B no puede editar la publicación de A" || bad "edición ajena" "$r"
r=$(rest PATCH "posts?id=eq.$PID" "$TA" '{"caption":"editado"}'); echo "$r" | grep -q '"caption":"editado"' && ok "A edita su publicación" || bad "edición propia" "$r"
r=$(rest POST "processing_jobs" "$TA" "{\"user_id\":\"$A\",\"filter_code\":\"media\",\"original_path\":\"x\"}"); echo "$r" | grep -qE ' (401|403)$' && ok "el cliente no puede escribir en processing_jobs (solo backend)" || bad "escritura directa de jobs" "$r"
r=$(curl -s -w ' %{http_code}' "$API/rest/v1/posts?select=id" -H "apikey: $ANON_KEY"); echo "$r" | grep -qE ' (401|403)$' && ok "sin sesión (anon) no se lee nada" || bad "anon" "$r"
r=$(rest GET "filters?select=code&order=sort_order" "$TB"); [ "$(echo "$r" | grep -o '"code"' | wc -l)" = 6 ] && ok "catálogo con los 6 filtros" || bad "filtros" "$r"
r=$(rest DELETE "comments?post_id=eq.$PID" "$TA"); echo "$r" | grep -q 'bonito' && ok "dueño del post puede borrar comentarios de su post" || bad "moderación" "$r"

echo "--- storage"
r=$(curl -s -w ' %{http_code}' -X POST "$API/storage/v1/object/originals/$B/x/original.png" -H "apikey: $ANON_KEY" -H "Authorization: Bearer $TB" -H 'Content-Type: image/png' --data-binary 'x')
echo "$r" | grep -qE ' (400|401|403)$' && ok "el cliente no puede subir directo a originals" || bad "subida directa" "$r"
r=$(curl -s -w ' %{http_code}' -X POST "$API/storage/v1/object/originals/$A/$J/original.png" -H "apikey: $ANON_KEY" -H "Authorization: Bearer $SERVICE_ROLE_KEY" -H 'Content-Type: image/png' --data-binary 'x')
echo "$r" | grep -q ' 200$' && ok "backend (service_role) sube a originals" || bad "subida backend" "$r"
r=$(curl -s -w ' %{http_code}' "$API/storage/v1/object/authenticated/originals/$A/$J/original.png" -H "apikey: $ANON_KEY" -H "Authorization: Bearer $TB")
echo "$r" | grep -qE ' (400|403|404)$' && ok "B no puede leer el original de A" || bad "lectura ajena" "$r"
r=$(curl -s -w ' %{http_code}' "$API/storage/v1/object/authenticated/originals/$A/$J/original.png" -H "apikey: $ANON_KEY" -H "Authorization: Bearer $TA")
echo "$r" | grep -q ' 200$' && ok "A lee su propio original" || bad "lectura propia" "$r"
r=$(curl -s -w ' %{http_code}' -X DELETE "$API/storage/v1/object/originals/$A/$J/original.png" -H "apikey: $ANON_KEY" -H "Authorization: Bearer $TB")
echo "$r" | grep -qE ' (400|401|403|404)$' && ok "B no puede borrar archivos de A" || bad "borrado ajeno de storage" "$r"
curl -s -o /dev/null -X DELETE "$API/storage/v1/object/originals/$A/$J/original.png" -H "apikey: $ANON_KEY" -H "Authorization: Bearer $SERVICE_ROLE_KEY"

cleanup
echo "== fallos: $FAILS"; exit $FAILS
