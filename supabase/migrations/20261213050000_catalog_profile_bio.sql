begin;

alter table cpi_community.profiles
    add column bio text,
    add constraint cpi_public_bio_length check (char_length(bio) <= 280);

create or replace function public.cpi_get_public_profile(profile_id uuid default null, profile_nickname text default null)
returns jsonb
language sql stable security definer set search_path = ''
as $$
    select jsonb_build_object(
        'id', p.public_id,
        'nickname', p.nickname,
        'avatar_key', p.avatar_key,
        'bio', p.bio,
        'is_self', coalesce(p.user_id = (select auth.uid()), false),
        'following', exists (select 1 from cpi_community.profile_follows f
            where f.follower_id = (select auth.uid()) and f.followed_id = p.user_id),
        'followed_by', exists (select 1 from cpi_community.profile_follows f
            where f.follower_id = p.user_id and f.followed_id = (select auth.uid())),
        'followers', (select count(*) from cpi_community.profile_follows f where f.followed_id = p.user_id),
        'following_count', (select count(*) from cpi_community.profile_follows f where f.follower_id = p.user_id),
        'config_count', (select count(*) from cpi_community.configs c where c.author_id = p.user_id),
        'received_likes', (select count(*) from cpi_community.configs c
            join cpi_community.reactions r on r.config_id = c.id and r.kind = 'like'
            where c.author_id = p.user_id and r.user_id <> p.user_id)
    )
    from cpi_community.profiles p
    where (profile_nickname is null and p.public_id = profile_id)
       or (profile_id is null and profile_nickname ~ '^[A-Za-z0-9_]{3,24}$'
           and lower(p.nickname) = lower(profile_nickname));
$$;

create or replace function public.cpi_get_own_profile()
returns jsonb
language sql stable security definer set search_path = ''
as $$
    select jsonb_build_object('id', p.public_id, 'nickname', p.nickname,
        'avatar_key', p.avatar_key, 'bio', p.bio)
    from cpi_community.profiles p where p.user_id = (select auth.uid());
$$;

create function public.cpi_set_profile_bio(description text)
returns text
language plpgsql security definer set search_path = ''
as $$
declare
    caller uuid := auth.uid();
    cleaned text;
begin
    if caller is null then
        raise exception using errcode = '42501', message = 'Sign in first';
    end if;
    cleaned := nullif(regexp_replace(coalesce(description, ''), '^[[:space:]]+|[[:space:]]+$', '', 'g'), '');
    if char_length(cleaned) > 280 then
        raise exception using errcode = '22023', message = 'Bio exceeds 280 characters';
    end if;
    update cpi_community.profiles p set bio = cleaned where p.user_id = caller;
    if not found then
        raise exception using errcode = 'PT404', message = 'Create a public profile first';
    end if;
    return cleaned;
end;
$$;

revoke all on function public.cpi_set_profile_bio(text) from public, anon, authenticated;
grant execute on function public.cpi_set_profile_bio(text) to authenticated;

notify pgrst, 'reload schema';
commit;
