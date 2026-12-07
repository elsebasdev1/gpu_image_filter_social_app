## Comandos de demo

contraseña del envoy con:
grep DASHBOARD_PASSWORD supabase/.env

Los usuarios que existen ya: demo_ana@demo.local, demo_beto@demo.local y demo_carla@demo.local, todos con la contraseña Demo12345!. 9 posts publicados con likes y comentarios.

curl -s localhost:8080/healthz
curl -s localhost:8080/api/config

Registrar un usuario nuevo:

curl -s -XPOST localhost:8080/api/auth/register -H 'Content-Type: application/json' -d '{"email":"profe@demo.local","password":"Profe12345!","username":"profe"}'

Login y guardar el token:

TOKEN=$(curl -s -XPOST localhost:8080/api/auth/login -H 'Content-Type: application/json' -d '{"email":"demo_ana@demo.local","password":"Demo12345!"}' | python3 -c 'import sys,json;print(json.load(sys.stdin)["accessToken"])')

Con token consultar tu perfil, los filtros y el feed:

curl -s localhost:8080/api/me -H "Authorization: Bearer $TOKEN"
curl -s localhost:8080/api/filters -H "Authorization: Bearer $TOKEN"
curl -s "localhost:8080/api/feed?size=5" -H "Authorization: Bearer $TOKEN"

Procesar una imagen en la GPU:

curl -s -XPOST localhost:8080/api/jobs -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: demo-1" -F "image=@foto.jpg" -F "filter=sobel"

Los nombres de los campos del multipart y los ids de los filtros están en docs/api.md. El GET /api/filters te muestra los filtros disponibles. El job devuelve un id que se consulta con GET /api/jobs/{id}.

Para mostrar el balanceo, repite esto y mira que X-Instance cambia entre las dos réplicas:

for i in 1 2 3 4; do curl -s -D- -o /dev/null localhost:8080/api/filters | grep -i x-instance; done

Para ver la GPU trabajando mientras procesas:

watch -n1 nvidia-smi
Pruebas automáticas, por si el profe las pide
sh scripts/e2e_backend.sh                    # flujo completo (0 fallos)
sh supabase/tests/smoke.sh                   # 35 chequeos de Supabase
python3 scripts/seed_demo.py                 # recarga los datos de demo

Corrí el seed y el e2e del backend. El smoke de Supabase no lo corrí en esta sesión.

Apagar y volver a levantar
docker compose down                          # apaga el stack de la app
docker compose up -d                         # lo vuelve a levantar

Supabase queda aparte y se apaga con docker compose down dentro de supabase/.