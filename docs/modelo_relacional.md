# Modelo relacional UPSGlam (PostgreSQL / Supabase)

Scripts: `supabase/migrations/001..010_*.sql` + `supabase/seed.sql`. Aplicar: `sh supabase/migrate.sh`.
Prueba automática de constraints, RLS y Storage: `bash supabase/tests/smoke.sh`.

```mermaid
erDiagram
  AUTH_USERS ||--|| PROFILES : "id (trigger on_auth_user_created)"
  PROFILES ||--o{ PROCESSING_JOBS : "user_id"
  FILTERS  ||--o{ PROCESSING_JOBS : "filter_code"
  PROCESSING_JOBS ||--o| GPU_METRICS : "(job_id,user_id)"
  PROCESSING_JOBS ||--o| POSTS : "(job_id,user_id) UNIQUE"
  PROFILES ||--o{ POSTS : "user_id"
  POSTS ||--o{ COMMENTS : "post_id"
  POSTS ||--o{ LIKES : "post_id"
  POSTS ||--o{ POSTS : "parent_post_id (Remix)"
  PROFILES ||--o{ COMMENTS : "user_id"
  PROFILES ||--o{ LIKES : "user_id"

  PROFILES { uuid id PK "FK auth.users" text username UK text display_name text bio text avatar_path }
  FILTERS { text code PK text name filter_kind kind jsonb params_schema bool enabled }
  PROCESSING_JOBS { uuid id PK uuid user_id FK text filter_code FK jsonb params job_status status text original_path text result_path text error_message text idempotency_key "UNIQUE(user_id,key)" uuid source_post_id "FK posts, SET NULL (Remix)" }
  GPU_METRICS { uuid job_id PK "FK compuesta" uuid user_id bool launched int width int height int block_x int block_y int grid_x int grid_y bigint total_threads float kernel_ms }
  POSTS { uuid id PK uuid user_id uuid job_id UK text filter_code text caption text image_path uuid parent_post_id "FK posts, SET NULL (Remix)" }
  COMMENTS { uuid id PK uuid post_id FK uuid user_id FK text body }
  LIKES { uuid post_id PK uuid user_id PK }
```

## Reglas de integridad destacadas
- `gpu_metrics`: `total_threads = grid_x*grid_y*block_x*block_y`; si `launched = false`, los campos de lanzamiento y `kernel_ms` deben ser `NULL` (no se inventan valores).
- FKs compuestas `(job_id, user_id)` en `gpu_metrics` y `posts`: imposible asociar métricas o publicar el job de otro usuario.
- `processing_jobs`: `UNIQUE(user_id, idempotency_key)` evita envíos duplicados; `DONE` exige `result_path`; `FAILED/REJECTED` exigen `error_message`.
- `posts`: solo jobs `DONE` (trigger); un job se publica una sola vez.
- Remix (migración 010): `processing_jobs.source_post_id` y `posts.parent_post_id` apuntan a `posts(id)` con `on delete set null` (si se borra la original, el remix sobrevive como publicación propia). `parent_post_id` se copia del procesamiento al publicar; una restricción impide que una publicación sea su propio origen.
- `likes`: PK `(post_id, user_id)`; `comments.body` 1..500 caracteres tras `btrim`.

## Permisos (RLS) y Storage
| Recurso | Lectura | Escritura |
|---|---|---|
| `profiles` | cualquier autenticado | solo el dueño (display_name, bio, avatar) |
| `processing_jobs`, `gpu_metrics` | solo el dueño | solo backend (service_role) |
| `posts`, `comments`, `likes` | cualquier autenticado | solo como uno mismo; borrar lo propio (el dueño del post modera comentarios) |
| bucket `originals`, `results` (privados) | solo el dueño (URL firmada) | solo backend |
| bucket `posts` (público) | URL pública | solo backend |

Realtime (`supabase_realtime`): `likes`, `comments`, `posts`, `processing_jobs`.
