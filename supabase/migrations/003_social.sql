-- 003: publicaciones, comentarios y likes.

create table public.posts (
  id         uuid primary key default gen_random_uuid(),
  user_id    uuid not null references public.profiles (id) on delete cascade,
  job_id     uuid not null unique,                     -- un resultado se publica una sola vez
  filter_code text not null references public.filters (code),   -- copiado del job (los demás no pueden leer jobs ajenos)
  caption    text not null default '' check (char_length(caption) <= 500),
  image_path text not null,                            -- bucket `posts` (público): {user_id}/{post_id}.png
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  unique (id, user_id),
  foreign key (job_id, user_id) references public.processing_jobs (id, user_id) on delete cascade
);
create index posts_feed_idx on public.posts (created_at desc, id desc);   -- feed cronológico (keyset)
create index posts_user_idx on public.posts (user_id, created_at desc);
create trigger posts_updated_at before update on public.posts
  for each row execute function public.set_updated_at();

-- Solo se publican resultados terminados con éxito.
create function public.check_post_job_done() returns trigger
language plpgsql as $$
declare v_filter text;
begin
  select j.filter_code into v_filter from public.processing_jobs j
   where j.id = new.job_id and j.status = 'DONE';
  if v_filter is null then
    raise exception 'Solo se pueden publicar procesamientos en estado DONE' using errcode = 'check_violation';
  end if;
  new.filter_code = v_filter;
  return new;
end $$;
create trigger posts_require_done_job before insert on public.posts
  for each row execute function public.check_post_job_done();

create table public.comments (
  id         uuid primary key default gen_random_uuid(),
  post_id    uuid not null references public.posts (id) on delete cascade,
  user_id    uuid not null references public.profiles (id) on delete cascade,
  body       text not null check (char_length(btrim(body)) between 1 and 500),
  created_at timestamptz not null default now()
);
create index comments_post_idx on public.comments (post_id, created_at);

create table public.likes (
  post_id    uuid not null references public.posts (id) on delete cascade,
  user_id    uuid not null references public.profiles (id) on delete cascade,
  created_at timestamptz not null default now(),
  primary key (post_id, user_id)                       -- un like por usuario y publicación
);
create index likes_user_idx on public.likes (user_id);

-- Feed con contadores. security_invoker: respeta el RLS de quien consulta.
create view public.feed with (security_invoker = true) as
select p.id, p.user_id, pr.username, pr.display_name, pr.avatar_path,
       p.job_id, p.filter_code, p.caption, p.image_path, p.created_at,
       (select count(*) from public.likes l where l.post_id = p.id)    as like_count,
       (select count(*) from public.comments c where c.post_id = p.id) as comment_count,
       exists (select 1 from public.likes l where l.post_id = p.id and l.user_id = auth.uid()) as liked_by_me
from public.posts p
join public.profiles pr on pr.id = p.user_id;
