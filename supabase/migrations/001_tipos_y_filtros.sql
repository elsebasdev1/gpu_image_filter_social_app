-- 001: tipos enumerados, función de updated_at y catálogo de filtros.
-- Todas las tablas viven en el schema `public` (expuesto por PostgREST/Realtime).
-- Las contraseñas y la identidad las gestiona Supabase Auth (auth.users); aquí no se guardan.

create type public.job_status as enum ('PENDING', 'RUNNING', 'DONE', 'FAILED', 'REJECTED');
create type public.filter_kind as enum ('convolution', 'transform', 'composition');

create function public.set_updated_at() returns trigger
language plpgsql as $$
begin
  new.updated_at = now();
  return new;
end $$;

-- Catálogo de filtros disponibles. `code` es la clave natural que usan app, backend y servicio GPU.
create table public.filters (
  code          text primary key check (code ~ '^[a-z][a-z0-9_]{1,31}$'),
  name          text not null,
  description   text not null,
  kind          public.filter_kind not null,
  params_schema jsonb not null default '{}'::jsonb,   -- parámetros permitidos (la app arma la UI con esto)
  enabled       boolean not null default true,
  sort_order    smallint not null default 0
);
comment on table public.filters is 'Catálogo de los 6 filtros/efectos GPU. kind distingue convolución de transformación/composición.';
