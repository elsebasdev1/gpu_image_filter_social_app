-- 009: ajustes para el módulo social estilo Instagram.
--  * posts.width/height: la app reserva el espacio de la foto antes de descargarla (sin saltos de layout en el feed).
--  * Índices para paginación por cursor (keyset) de feed, comentarios y "me gusta", y para buscar usuarios por prefijo.
--  * La vista `feed` expone las dimensiones (PostgREST); el backend usa consultas propias con el usuario explícito.

alter table public.posts
  add column if not exists width  integer check (width  > 0),
  add column if not exists height integer check (height > 0);

-- Publicaciones de un perfil (cuadrícula del perfil), de la más reciente a la más antigua.
-- (posts_user_idx ya existe como (user_id, created_at desc); se añade id para desempatar de forma estable.)
create index if not exists posts_user_keyset_idx on public.posts (user_id, created_at desc, id desc);

-- Comentarios de una publicación en orden cronológico, paginados por (created_at, id).
create index if not exists comments_post_keyset_idx on public.comments (post_id, created_at, id);

-- Quién dio "me gusta" a una publicación, más reciente primero.
create index if not exists likes_post_recent_idx on public.likes (post_id, created_at desc, user_id);

-- Búsqueda de usuarios por prefijo (LIKE 'ana%') y por nombre visible.
create index if not exists profiles_username_prefix_idx on public.profiles (username text_pattern_ops);
create index if not exists profiles_display_name_prefix_idx on public.profiles (lower(display_name) text_pattern_ops);

create or replace view public.feed with (security_invoker = true) as
select p.id, p.user_id, pr.username, pr.display_name, pr.avatar_path,
       p.job_id, p.filter_code, p.caption, p.image_path, p.created_at,
       (select count(*) from public.likes l where l.post_id = p.id)    as like_count,
       (select count(*) from public.comments c where c.post_id = p.id) as comment_count,
       exists (select 1 from public.likes l where l.post_id = p.id and l.user_id = auth.uid()) as liked_by_me,
       p.width, p.height
from public.posts p
join public.profiles pr on pr.id = p.user_id;
