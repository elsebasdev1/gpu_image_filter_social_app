-- 007: Realtime. La app se suscribe a cambios de estas tablas (se filtran por RLS del suscriptor).
-- REPLICA IDENTITY FULL permite que los eventos DELETE incluyan post_id/user_id y se puedan filtrar.

alter table public.likes           replica identity full;
alter table public.comments        replica identity full;
alter table public.posts           replica identity full;
alter table public.processing_jobs replica identity full;

alter publication supabase_realtime add table public.likes, public.comments, public.posts, public.processing_jobs;
