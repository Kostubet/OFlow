begin;

create function public.cpi_save_profile(profile_nickname text, description text, replace_avatar boolean, jpeg_base64 text)
returns jsonb
language plpgsql security definer set search_path = ''
as $$
begin
    -- Reuse the current validation and keep all changes in the same RPC transaction.
    perform public.cpi_set_profile_name($1);
    perform public.cpi_set_profile_bio($2);
    if $3 is true then
        perform public.cpi_set_profile_avatar($4);
    end if;
    return public.cpi_get_own_profile();
end;
$$;

create function public.cpi_find_comment_mentions(nickname_prefix text)
returns table (id uuid, nickname text, avatar_key uuid)
language sql stable security definer set search_path = ''
as $$
    with caller as (select auth.uid() as id),
    mutual as (
        select p.public_id as id, p.nickname, p.avatar_key
        from caller c
        join cpi_community.profile_follows outgoing on outgoing.follower_id = c.id
        join cpi_community.profile_follows incoming
          on incoming.followed_id = c.id and incoming.follower_id = outgoing.followed_id
        join cpi_community.profiles p on p.user_id = outgoing.followed_id
        where $1 ~ '^[A-Za-z0-9_]{0,24}$' and starts_with(lower(p.nickname), lower($1))
        order by lower(p.nickname), p.public_id
        limit 5
    ),
    public_matches as (
        select p.id, p.nickname, p.avatar_key
        from caller c cross join public.cpi_find_mention_profiles($1) p
        where c.id is not null and $1 <> ''
          and not exists (select 1 from mutual m where m.id = p.id)
    )
    select matches.id, matches.nickname, matches.avatar_key
    from (
        select m.*, 0 as priority from mutual m
        union all
        select p.*, 1 as priority from public_matches p
    ) matches
    order by matches.priority, lower(matches.nickname), matches.id
    limit 5;
$$;

revoke all on function public.cpi_save_profile(text, text, boolean, text),
    public.cpi_find_comment_mentions(text) from public, anon, authenticated;
grant execute on function public.cpi_save_profile(text, text, boolean, text),
    public.cpi_find_comment_mentions(text) to authenticated;

notify pgrst, 'reload schema';
commit;
