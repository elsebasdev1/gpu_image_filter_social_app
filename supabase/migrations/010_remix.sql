-- 010: remix. Una publicación puede nacer de la foto de otra (se le aplica un filtro encima).
--  * processing_jobs.source_post_id: publicación de la que se tomó la imagen (null si el usuario subió su propia foto).
--  * posts.parent_post_id: publicación original a la que remixea. Se copia del procesamiento al publicar.
-- Si la publicación original se borra, las referencias quedan en null (el remix sigue existiendo como publicación propia).

alter table public.processing_jobs
  add column if not exists source_post_id uuid references public.posts (id) on delete set null;

alter table public.posts
  add column if not exists parent_post_id uuid references public.posts (id) on delete set null,
  add constraint posts_no_self_parent check (parent_post_id is null or parent_post_id <> id);

-- Remixes de una publicación, más reciente primero (paginación por cursor).
create index if not exists posts_parent_idx on public.posts (parent_post_id, created_at desc, id desc)
  where parent_post_id is not null;
