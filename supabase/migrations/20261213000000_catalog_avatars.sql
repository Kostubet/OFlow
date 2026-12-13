begin;

alter table cpi_community.profiles
    add column avatar_key uuid unique,
    add column avatar_jpeg bytea,
    add constraint cpi_profile_avatar check (
        (avatar_key is null and avatar_jpeg is null)
        or (avatar_key is not null and avatar_jpeg is not null
            and octet_length(avatar_jpeg) between 4 and 49152
            and substring(avatar_jpeg, 1, 3) = decode('ffd8ff', 'hex')
            and substring(avatar_jpeg, octet_length(avatar_jpeg) - 1) = decode('ffd9', 'hex'))
    );

create function public.cpi_get_own_profile()
returns jsonb
language sql stable security definer set search_path = ''
as $$
    select jsonb_build_object('nickname', p.nickname, 'avatar_key', p.avatar_key)
    from cpi_community.profiles p where p.user_id = (select auth.uid());
$$;

-- A fresh opaque key invalidates cached pictures without exposing an account ID.
-- Passing null deletes the current picture and invalidates its public key.
create function public.cpi_set_profile_avatar(jpeg_base64 text)
returns uuid
language plpgsql security definer set search_path = ''
as $$
declare
    caller uuid := auth.uid();
    picture bytea;
    new_key uuid;
begin
    if caller is null then
        raise exception using errcode = '42501', message = 'Sign in first';
    end if;
    if jpeg_base64 is not null then
        if length(jpeg_base64) > 65536 or jpeg_base64 !~ '^[A-Za-z0-9+/]+={0,2}$' then
            raise exception using errcode = '22023', message = 'Invalid avatar';
        end if;
        picture := decode(jpeg_base64, 'base64');
        new_key := gen_random_uuid();
    end if;
    update cpi_community.profiles p set avatar_key = new_key, avatar_jpeg = picture
    where p.user_id = caller;
    if not found then
        raise exception using errcode = 'PT404', message = 'Create a public profile first';
    end if;
    return new_key;
end;
$$;

create function public.cpi_get_catalog_avatar(picture_key uuid)
returns text
language sql stable security definer set search_path = ''
as $$
    select replace(encode(p.avatar_jpeg, 'base64'), chr(10), '')
    from cpi_community.profiles p where p.avatar_key = picture_key;
$$;

-- Keep both old catalog signatures intact and reuse their filtering and pagination.
create function public.cpi_find_configs_v3(
    search_text text, own_only boolean, favorites_only boolean,
    after_pinned boolean, after_time timestamptz, after_id uuid
)
returns table (id uuid, title text, description text, author text, created_at timestamptz,
    pinned boolean, likes bigint, favorites bigint, liked boolean, favorited boolean, avatar_key uuid)
language sql stable security definer set search_path = ''
as $$
    select entry.id, entry.title, entry.description, entry.author, entry.created_at,
        entry.pinned, entry.likes, entry.favorites, entry.liked, entry.favorited, p.avatar_key
    from public.cpi_find_configs_v2($1, $2, $3, $4, $5, $6) with ordinality as entry
    join cpi_community.configs c on c.id = entry.id
    join cpi_community.profiles p on p.user_id = c.author_id
    order by entry.ordinality;
$$;

revoke all on function public.cpi_get_own_profile(), public.cpi_set_profile_avatar(text),
    public.cpi_get_catalog_avatar(uuid),
    public.cpi_find_configs_v3(text, boolean, boolean, boolean, timestamptz, uuid)
    from public, anon, authenticated;
grant execute on function public.cpi_get_own_profile(), public.cpi_set_profile_avatar(text) to authenticated;
grant execute on function public.cpi_get_catalog_avatar(uuid),
    public.cpi_find_configs_v3(text, boolean, boolean, boolean, timestamptz, uuid) to anon, authenticated;

notify pgrst, 'reload schema';
commit;
