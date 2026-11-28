-- 002: perfiles, historial de procesamiento y métricas GPU.

create table public.profiles (
  id           uuid primary key references auth.users (id) on delete cascade,
  username     text not null unique check (username ~ '^[a-z0-9_.]{3,30}$'),
  display_name text check (char_length(display_name) <= 60),
  bio          text check (char_length(bio) <= 200),
  avatar_path  text,                                   -- ruta en bucket `posts` (público)
  created_at   timestamptz not null default now(),
  updated_at   timestamptz not null default now()
);
create trigger profiles_updated_at before update on public.profiles
  for each row execute function public.set_updated_at();

-- Una fila por solicitud de procesamiento. `id` es el identificador que viaja app -> backend -> GPU.
create table public.processing_jobs (
  id              uuid primary key default gen_random_uuid(),
  user_id         uuid not null references public.profiles (id) on delete cascade,
  filter_code     text not null references public.filters (code),
  params          jsonb not null default '{}'::jsonb,
  status          public.job_status not null default 'PENDING',
  original_path   text not null,                       -- bucket `originals`: {user_id}/{job_id}/original.ext
  result_path     text,                                -- bucket `results`:   {user_id}/{job_id}/result.png
  error_code      text,
  error_message   text,
  idempotency_key text check (char_length(idempotency_key) between 8 and 80),
  created_at      timestamptz not null default now(),
  started_at      timestamptz,
  finished_at     timestamptz,
  unique (id, user_id),                                -- permite FKs compuestas que fuerzan "mismo usuario"
  unique (user_id, idempotency_key),                   -- evita envíos duplicados accidentales
  constraint job_done_has_result check (status <> 'DONE' or result_path is not null),
  constraint job_failed_has_error check (status not in ('FAILED', 'REJECTED') or error_message is not null),
  constraint job_times_ordered check (
    (started_at is null or started_at >= created_at) and
    (finished_at is null or finished_at >= created_at))
);
create index processing_jobs_user_created_idx on public.processing_jobs (user_id, created_at desc);
create index processing_jobs_status_idx on public.processing_jobs (status) where status in ('PENDING', 'RUNNING');

-- Métricas GPU 1:1 con el job. Si la solicitud falla antes del lanzamiento, los campos de
-- lanzamiento quedan NULL y launched = false: nunca se inventan valores.
create table public.gpu_metrics (
  job_id         uuid primary key,
  user_id        uuid not null,
  filter_code    text not null references public.filters (code),
  status         public.job_status not null,
  launched       boolean not null,                     -- ¿se llegó a lanzar al menos un kernel?
  width          integer check (width > 0),
  height         integer check (height > 0),
  block_x        integer check (block_x > 0),
  block_y        integer check (block_y > 0),
  grid_x         integer check (grid_x > 0),
  grid_y         integer check (grid_y > 0),
  total_threads  bigint  check (total_threads > 0),   -- grid_x*grid_y*block_x*block_y
  kernel_ms      double precision check (kernel_ms >= 0),   -- eventos CUDA, milisegundos
  h2d_ms         double precision check (h2d_ms >= 0),
  d2h_ms         double precision check (d2h_ms >= 0),
  queue_wait_ms  double precision check (queue_wait_ms >= 0),
  gpu_name       text,
  recorded_at    timestamptz not null default now(),
  foreign key (job_id, user_id) references public.processing_jobs (id, user_id) on delete cascade,
  constraint metrics_launch_consistent check (
    (launched and width is not null and height is not null and block_x is not null and block_y is not null
       and grid_x is not null and grid_y is not null and total_threads is not null and kernel_ms is not null)
    or
    (not launched and block_x is null and block_y is null and grid_x is null and grid_y is null
       and total_threads is null and kernel_ms is null)),
  constraint metrics_threads_match check (
    total_threads is null or
    total_threads = grid_x::bigint * grid_y::bigint * block_x::bigint * block_y::bigint)
);
create index gpu_metrics_user_idx on public.gpu_metrics (user_id, recorded_at desc);
