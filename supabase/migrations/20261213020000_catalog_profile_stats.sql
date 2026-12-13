begin;

create or replace function public.cpi_get_public_profile(profile_id uuid default null, profile_nickname text default null)
returns jsonb
language sql stable security definer set search_path = ''
as $$
    select jsonb_build_object(
        'id', p.public_id,
        'nickname', p.nickname,
        'avatar_key', p.avatar_key,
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

create function public.cpi_find_profile_connections(
    profile_id uuid, outgoing boolean, after_name text, after_id uuid
)
returns table (id uuid, nickname text, avatar_key uuid)
language sql stable security definer set search_path = ''
as $$
    with connected as (
        select f.followed_id as user_id
        from cpi_community.profiles owner
        join cpi_community.profile_follows f on f.follower_id = owner.user_id
        where owner.public_id = profile_id and outgoing
        union all
        select f.follower_id
        from cpi_community.profiles owner
        join cpi_community.profile_follows f on f.followed_id = owner.user_id
        where owner.public_id = profile_id and not outgoing
    )
    select p.public_id, p.nickname, p.avatar_key
    from connected c
    join cpi_community.profiles p on p.user_id = c.user_id
    where after_name is null or (lower(p.nickname), p.public_id) > (lower(after_name), after_id)
    order by lower(p.nickname), p.public_id
    limit 24;
$$;

revoke all on function public.cpi_find_profile_connections(uuid, boolean, text, uuid)
    from public, anon, authenticated;
grant execute on function public.cpi_find_profile_connections(uuid, boolean, text, uuid)
    to anon, authenticated;

notify pgrst, 'reload schema';
commit;
