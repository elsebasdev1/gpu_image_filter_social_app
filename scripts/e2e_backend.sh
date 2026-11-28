#!/bin/bash
# Prueba de extremo a extremo del backend con el stack real (Supabase + backend + GPU).
# Uso: bash scripts/e2e_backend.sh [URL_API]     (por defecto http://localhost:8080)
API=${1:-http://localhost:8080}
T=$(mktemp -d); trap 'rm -rf $T' EXIT
FAILS=0
ok(){ echo "PASS  $1"; }
bad(){ echo "FAIL  $1  -> $2"; FAILS=$((FAILS+1)); }
j(){ python3 -c "import sys,json
try:
    d=json.load(sys.stdin)
    for k in sys.argv[1].split('.'):
        d=d[int(k)] if isinstance(d,list) else d.get(k) if isinstance(d,dict) else None
    print('' if d is None else d)
except Exception: print('')" "$1"; }
call(){ curl -s -o "$T/body" -w '%{http_code}' "$@"; }

magick -size 1200x800 gradient:'#ff8800-#0044ff' -attenuate 0.4 +noise Gaussian "$T/foto.jpg" 2>/dev/null
magick -size 40x40 xc:red "$T/chica.png"
echo "garbage" > "$T/basura.jpg"; printf '\xff\xd8\xff\xe0basura' > "$T/jpeg_falso.jpg"

R=$RANDOM; EMA="e2e$R@test.local"; EMB="e2eb$R@test.local"; PW='Prueba12345!'
echo "--- autenticación (Supabase Auth)"
c=$(call -X POST $API/api/auth/register -H 'Content-Type: application/json' -d "{\"email\":\"$EMA\",\"password\":\"$PW\",\"username\":\"ana$R\",\"displayName\":\"Ana\"}")
TA=$(j accessToken < $T/body); [ "$c" = 201 ] && [ -n "$TA" ] && ok "registro devuelve sesión (201)" || bad "registro" "$c $(cat $T/body)"
c=$(call -X POST $API/api/auth/register -H 'Content-Type: application/json' -d "{\"email\":\"$EMA\",\"password\":\"$PW\"}"); [ "$c" = 409 ] && ok "correo repetido -> 409 usuario_existente" || bad "registro duplicado" "$c $(cat $T/body)"
c=$(call -X POST $API/api/auth/register -H 'Content-Type: application/json' -d '{"email":"x","password":"1"}'); [ "$c" = 422 ] && ok "datos inválidos -> 422" || bad "validación registro" "$c"
c=$(call -X POST $API/api/auth/login -H 'Content-Type: application/json' -d "{\"email\":\"$EMA\",\"password\":\"mala\"}"); [ "$c" = 401 ] && [ "$(j error.code < $T/body)" = credenciales_invalidas ] && ok "contraseña errónea -> 401" || bad "login malo" "$c $(cat $T/body)"
c=$(call -X POST $API/api/auth/register -H 'Content-Type: application/json' -d "{\"email\":\"$EMB\",\"password\":\"$PW\",\"username\":\"beto$R\"}"); TB=$(j accessToken < $T/body)
c=$(call -X POST $API/api/auth/login -H 'Content-Type: application/json' -d "{\"email\":\"$EMA\",\"password\":\"$PW\"}"); RT=$(j refreshToken < $T/body); [ "$c" = 200 ] && ok "login" || bad login "$c"
c=$(call -X POST $API/api/auth/refresh -H 'Content-Type: application/json' -d "{\"refreshToken\":\"$RT\"}"); [ "$c" = 200 ] && ok "refresh de sesión" || bad refresh "$c $(cat $T/body)"
c=$(call $API/api/me); [ "$c" = 401 ] && ok "sin token -> 401" || bad "sin token" "$c"
c=$(call $API/api/me -H "Authorization: Bearer ${TA}x"); [ "$c" = 401 ] && ok "token alterado -> 401" || bad "token alterado" "$c"
c=$(call $API/api/me -H "Authorization: Bearer $TA"); [ "$c" = 200 ] && [ "$(j username < $T/body)" = "ana$R" ] && ok "GET /api/me: usuario y perfil (1:1)" || bad "me" "$c $(cat $T/body)"
c=$(call -X PATCH $API/api/me -H "Authorization: Bearer $TA" -H 'Content-Type: application/json' -d '{"bio":"hola mundo"}'); [ "$(j bio < $T/body)" = "hola mundo" ] && ok "PATCH /api/me actualiza el perfil" || bad "patch me" "$c $(cat $T/body)"
c=$(call $API/api/filters -H "Authorization: Bearer $TA"); [ "$(python3 -c "import json;print(len(json.load(open('$T/body'))))")" = 6 ] && ok "catálogo: 6 filtros" || bad filtros "$c"

echo "--- procesamiento: los 6 filtros desde la API (foto 1200x800)"
for F in media nitidez laplaciano sobel sepia ups; do
  c=$(call -X POST $API/api/jobs -H "Authorization: Bearer $TA" -H "Idempotency-Key: key-$F-$R" -F "image=@$T/foto.jpg" -F "filter=$F")
  ID=$(j id < $T/body); ST=$(j status < $T/body)
  [ "$c" = 202 ] && [ "$ST" = PENDING ] && [ -n "$ID" ] || { bad "crear $F" "$c $(cat $T/body)"; continue; }
  for i in $(seq 1 60); do c=$(call $API/api/jobs/$ID -H "Authorization: Bearer $TA"); ST=$(j status < $T/body); [ "$ST" = DONE ] || [ "$ST" = FAILED ] && break; sleep 0.5; done
  M=$(python3 -c "import json;m=json.load(open('$T/body'))['metrics'];print(m['launched'],m['totalThreads']==m['gridX']*m['gridY']*m['blockX']*m['blockY'],m['kernelMs']>0,m['unit'])")
  RU=$(j resultUrl < $T/body); OU=$(j originalUrl < $T/body)
  cr=$(curl -s -o "$T/res.jpg" -w '%{http_code}' "$RU"); co=$(curl -s -o "$T/orig.jpg" -w '%{http_code}' "$OU")
  DIM=$(magick identify -format '%wx%h' "$T/res.jpg" 2>/dev/null)
  [ "$ST" = DONE ] && [ "$M" = "True True True ms" ] && [ "$cr" = 200 ] && [ "$co" = 200 ] && [ "$DIM" = 1200x800 ] \
    && ok "$F: DONE, métricas coherentes, resultado y original descargables (URL firmada) $DIM" || bad "$F" "estado=$ST metricas=$M res=$cr orig=$co dim=$DIM"
  [ "$F" = ups ] && cp "$T/res.jpg" /tmp/e2e_ups.jpg
done

echo "--- idempotencia (envíos duplicados)"
c1=$(call -X POST $API/api/jobs -H "Authorization: Bearer $TA" -H "Idempotency-Key: dup-$R" -F "image=@$T/foto.jpg" -F "filter=sepia"); ID1=$(j id < $T/body)
c2=$(call -X POST $API/api/jobs -H "Authorization: Bearer $TA" -H "Idempotency-Key: dup-$R" -F "image=@$T/foto.jpg" -F "filter=sepia"); ID2=$(j id < $T/body)
[ "$c1" = 202 ] && [ "$c2" = 200 ] && [ "$ID1" = "$ID2" ] && ok "misma Idempotency-Key: 202 y luego 200 con el mismo job" || bad idempotencia "$c1 $c2 $ID1 $ID2"

echo "--- entradas inválidas (el servicio sigue sano)"
c=$(call -X POST $API/api/jobs -H "Authorization: Bearer $TA" -F "image=@$T/basura.jpg" -F "filter=media"); [ "$c" = 415 ] && [ "$(j error.code < $T/body)" = formato_no_soportado ] && ok "archivo que no es imagen -> 415" || bad basura "$c $(cat $T/body)"
c=$(call -X POST $API/api/jobs -H "Authorization: Bearer $TA" -F "image=@$T/jpeg_falso.jpg" -F "filter=media"); [ "$c" = 400 ] && [ "$(j error.code < $T/body)" = archivo_invalido ] && ok "cabecera JPEG falsa/corrupta -> 400 (valida el servicio GPU)" || bad jpegfalso "$c $(cat $T/body)"
c=$(call -X POST $API/api/jobs -H "Authorization: Bearer $TA" -F "image=@$T/chica.png" -F "filter=media"); [ "$c" = 422 ] && [ "$(j error.code < $T/body)" = dimensiones_invalidas ] || { [ "$c" = 202 ] && ok "40x40 aceptada" ; } && ok "imagen pequeña: $c $(j error.code < $T/body)"
c=$(call -X POST $API/api/jobs -H "Authorization: Bearer $TA" -F "image=@$T/foto.jpg" -F "filter=blur9000"); [ "$c" = 422 ] && [ "$(j error.code < $T/body)" = filtro_desconocido ] && ok "filtro desconocido -> 422" || bad filtro "$c $(cat $T/body)"
c=$(call -X POST $API/api/jobs -H "Authorization: Bearer $TA" -F "image=@$T/foto.jpg" -F "filter=media" -F 'params={"mask":5}'); [ "$c" = 422 ] && [ "$(j error.code < $T/body)" = parametros_invalidos ] && ok "parámetro no permitido -> 422 (lo valida el servicio GPU)" || bad params "$c $(cat $T/body)"
magick -size 7000x100 xc:blue "$T/ancha.png"; c=$(call -X POST $API/api/jobs -H "Authorization: Bearer $TA" -F "image=@$T/ancha.png" -F "filter=media"); [ "$c" = 413 ] && ok "imagen que supera el límite (7000 px de ancho) -> 413 $(j error.code < $T/body)" || bad "imagen grande" "$c $(cat $T/body)"
c=$(call -X POST $API/api/jobs -H "Authorization: Bearer $TA" -F "filter=media"); [ "$c" = 422 ] && ok "sin archivo -> 422" || bad sinarchivo "$c"
c=$(call -X POST $API/api/jobs -H "Authorization: Bearer $TA" -F "image=@$T/foto.jpg" -F "filter=sobel"); ID=$(j id < $T/body); [ "$c" = 202 ] && ok "tras los errores, una solicitud válida se acepta" || bad recuperacion "$c"

echo "--- aislamiento y permisos"
c=$(call $API/api/jobs/$ID -H "Authorization: Bearer $TB"); [ "$c" = 404 ] && ok "otro usuario no ve el job ajeno (404)" || bad aislamiento "$c"
c=$(call $API/api/jobs -H "Authorization: Bearer $TB"); [ "$(python3 -c "import json;print(len(json.load(open('$T/body'))['items']))")" = 0 ] && ok "el historial de B está vacío" || bad "historial B" "$(cat $T/body)"
c=$(call "$API/api/jobs?limit=3" -H "Authorization: Bearer $TA"); N=$(python3 -c "import json;d=json.load(open('$T/body'));print(len(d['items']),bool(d['nextCursor']))"); [ "$N" = "3 True" ] && ok "historial paginado (3 + cursor)" || bad paginacion "$N"
CUR=$(j nextCursor < $T/body); c=$(call -G "$API/api/jobs" --data-urlencode "cursor=$CUR" -H "Authorization: Bearer $TA"); [ "$c" = 200 ] && ok "página siguiente por cursor" || bad cursor "$c"
c=$(call $API/api/me/history -H "Authorization: Bearer $TA"); [ "$c" = 200 ] && ok "GET /api/me/history" || bad history "$c"
c=$(call -X POST $API/api/auth/logout -H "Authorization: Bearer $TA"); [ "$c" = 204 ] && ok "cierre de sesión (204)" || bad logout "$c $(cat $T/body)"

echo "== fallos: $FAILS"; exit $FAILS
