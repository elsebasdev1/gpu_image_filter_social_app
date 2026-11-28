-- 004: al registrarse en Supabase Auth se crea el perfil (relación 1:1 con auth.users).
-- username: el indicado en user_metadata.username o, si falta, la parte local del correo.
-- Se normaliza a [a-z0-9_.] y se desambigua con sufijo aleatorio si ya existe.

create function public.handle_new_user() returns trigger
language plpgsql security definer set search_path = public, pg_temp as $$
declare
  base_name text;
  candidate text;
  attempts  int := 0;
begin
  base_name := lower(coalesce(nullif(new.raw_user_meta_data ->> 'username', ''), split_part(coalesce(new.email, ''), '@', 1)));
  base_name := regexp_replace(base_name, '[^a-z0-9_.]', '', 'g');
  if char_length(base_name) < 3 then base_name := 'user' || base_name; end if;
  base_name := left(base_name, 24);
  candidate := base_name;
  loop
    begin
      insert into public.profiles (id, username, display_name)
      values (new.id, candidate, nullif(left(new.raw_user_meta_data ->> 'display_name', 60), ''));
      return new;
    exception when unique_violation then
      attempts := attempts + 1;
      if attempts > 8 then raise; end if;
      candidate := base_name || substr(md5(random()::text), 1, 4);
    end;
  end loop;
end $$;

create trigger on_auth_user_created after insert on auth.users
  for each row execute function public.handle_new_user();
