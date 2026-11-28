-- 005: permisos (RLS). El backend usa el rol `postgres`/service_role (se salta RLS) para escribir
-- historial y métricas; los clientes con JWT de usuario (rol `authenticated`) solo tienen lo siguiente.

alter table public.profiles        enable row level security;
alter table public.filters         enable row level security;
alter table public.processing_jobs enable row level security;
alter table public.gpu_metrics     enable row level security;
alter table public.posts           enable row level security;
alter table public.comments        enable row level security;
alter table public.likes           enable row level security;

-- anon no necesita nada del modelo; authenticated recibe privilegios mínimos.
revoke all on public.profiles, public.filters, public.processing_jobs, public.gpu_metrics,
              public.posts, public.comments, public.likes, public.feed from anon;
revoke all on public.profiles, public.filters, public.processing_jobs, public.gpu_metrics,
              public.posts, public.comments, public.likes, public.feed from authenticated;

grant select                         on public.filters, public.processing_jobs, public.gpu_metrics, public.feed to authenticated;
grant select, update (display_name, bio, avatar_path) on public.profiles to authenticated;
grant select, insert, update (caption), delete on public.posts to authenticated;
grant select, insert, delete         on public.comments to authenticated;
grant select, insert, delete         on public.likes to authenticated;

-- filters: catálogo de lectura
create policy filters_read on public.filters for select to authenticated using (true);

-- profiles: todos ven perfiles; cada quien edita solo el suyo (el alta la hace el trigger)
create policy profiles_read   on public.profiles for select to authenticated using (true);
create policy profiles_update on public.profiles for update to authenticated
  using (id = auth.uid()) with check (id = auth.uid());

-- historial y métricas: solo lectura de lo propio; escribe el backend
create policy jobs_read_own    on public.processing_jobs for select to authenticated using (user_id = auth.uid());
create policy metrics_read_own on public.gpu_metrics     for select to authenticated using (user_id = auth.uid());

-- posts: feed visible para todos; solo el dueño crea/edita/borra los suyos
create policy posts_read   on public.posts for select to authenticated using (true);
create policy posts_insert on public.posts for insert to authenticated with check (user_id = auth.uid());
create policy posts_update on public.posts for update to authenticated
  using (user_id = auth.uid()) with check (user_id = auth.uid());
create policy posts_delete on public.posts for delete to authenticated using (user_id = auth.uid());

-- comments: ver todos; comentar como uno mismo; borrar el propio o los de mi publicación
create policy comments_read   on public.comments for select to authenticated using (true);
create policy comments_insert on public.comments for insert to authenticated with check (user_id = auth.uid());
create policy comments_delete on public.comments for delete to authenticated using (
  user_id = auth.uid()
  or exists (select 1 from public.posts p where p.id = post_id and p.user_id = auth.uid()));

-- likes
create policy likes_read   on public.likes for select to authenticated using (true);
create policy likes_insert on public.likes for insert to authenticated with check (user_id = auth.uid());
create policy likes_delete on public.likes for delete to authenticated using (user_id = auth.uid());
