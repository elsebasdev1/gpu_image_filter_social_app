-- 006: buckets y políticas de Storage.
--   originals : PRIVADO, imagen subida por el usuario        {user_id}/{job_id}/original.ext
--   results   : PRIVADO, resultado del filtro                {user_id}/{job_id}/result.png
--   posts     : PÚBLICO, copia del resultado al publicar     {user_id}/{post_id}.png
-- Los clientes solo LEEN lo propio (URLs firmadas). Toda escritura la hace el backend con
-- service_role, de modo que nadie puede sobrescribir ni borrar imágenes ajenas.

insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types) values
  ('originals', 'originals', false, 16777216, array['image/jpeg', 'image/png', 'image/bmp']),
  ('results',   'results',   false, 33554432, array['image/png', 'image/jpeg']),
  ('posts',     'posts',     true,  33554432, array['image/png', 'image/jpeg'])
on conflict (id) do update
  set public = excluded.public, file_size_limit = excluded.file_size_limit,
      allowed_mime_types = excluded.allowed_mime_types;

create policy originals_read_own on storage.objects for select to authenticated
  using (bucket_id = 'originals' and (storage.foldername(name))[1] = auth.uid()::text);
create policy results_read_own on storage.objects for select to authenticated
  using (bucket_id = 'results' and (storage.foldername(name))[1] = auth.uid()::text);
-- posts es público: la lectura por URL pública no necesita política; sin políticas de escritura.
