begin;

alter table cpi_community.profiles
    add column public_id uuid not null default gen_random_uuid() unique;
create index cpi_configs_author_catalog_order on cpi_community.configs
    (author_id, pinned desc, created_at desc, id desc);

create table cpi_community.config_comments (
    id uuid primary key default gen_random_uuid(),
    config_id uuid not null references cpi_community.configs(id) on delete cascade,
    author_id uuid not null references cpi_community.profiles(user_id) on delete cascade,
    parent_id uuid references cpi_community.config_comments(id) on delete set null,
    body text check (body is null or char_length(body) between 1 and 2000),
    mentions jsonb not null,
    created_at timestamptz not null default now()
);
create index cpi_config_comments_recent on cpi_community.config_comments (config_id, created_at desc, id desc);
create index cpi_config_comments_visible on cpi_community.config_comments (config_id) where body is not null;
create index cpi_config_comments_author on cpi_community.config_comments (author_id, created_at desc);
create index cpi_config_comments_parent on cpi_community.config_comments (parent_id) where parent_id is not null;

create table cpi_community.profile_follows (
    follower_id uuid not null references cpi_community.profiles(user_id) on delete cascade,
    followed_id uuid not null references cpi_community.profiles(user_id) on delete cascade,
    primary key (follower_id, followed_id),
    check (follower_id <> followed_id)
);
create index cpi_profile_follows_incoming on cpi_community.profile_follows (followed_id, follower_id);

create table cpi_community.notifications (
    id uuid primary key default gen_random_uuid(),
    recipient_id uuid not null references cpi_community.profiles(user_id) on delete cascade,
    actor_id uuid not null references cpi_community.profiles(user_id) on delete cascade,
    kind text not null check (kind in ('follow', 'comment', 'reply', 'mention')),
    comment_id uuid references cpi_community.config_comments(id) on delete cascade,
    created_at timestamptz not null default now(),
    read_at timestamptz,
    check (recipient_id <> actor_id),
    check ((kind = 'follow') = (comment_id is null))
);
create index cpi_notifications_recent on cpi_community.notifications (recipient_id, created_at desc, id desc);
create index cpi_notifications_unread on cpi_community.notifications (recipient_id) where read_at is null;
create index cpi_notifications_actor on cpi_community.notifications (actor_id, created_at desc);
create unique index cpi_notifications_follow_once on cpi_community.notifications (recipient_id, actor_id)
    where kind = 'follow';
create unique index cpi_notifications_comment_once on cpi_community.notifications (comment_id, recipient_id)
    where comment_id is not null;

alter table cpi_community.config_comments enable row level security;
alter table cpi_community.profile_follows enable row level security;
alter table cpi_community.notifications enable row level security;
revoke all on cpi_community.config_comments, cpi_community.profile_follows, cpi_community.notifications
    from public, anon, authenticated;

create or replace function public.cpi_get_own_profile()
returns jsonb
language sql stable security definer set search_path = ''
as $$
    select jsonb_build_object('id', p.public_id, 'nickname', p.nickname, 'avatar_key', p.avatar_key)
    from cpi_community.profiles p where p.user_id = (select auth.uid());
$$;

create function public.cpi_get_public_profile(profile_id uuid default null, profile_nickname text default null)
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
        'config_count', (select count(*) from cpi_community.configs c where c.author_id = p.user_id)
    )
    from cpi_community.profiles p
    where (profile_nickname is null and p.public_id = profile_id)
       or (profile_id is null and profile_nickname ~ '^[A-Za-z0-9_]{3,24}$'
           and lower(p.nickname) = lower(profile_nickname));
$$;

create function public.cpi_find_mention_profiles(nickname_prefix text)
returns table (id uuid, nickname text, avatar_key uuid)
language sql stable security definer set search_path = ''
as $$
    select p.public_id, p.nickname, p.avatar_key
    from cpi_community.profiles p
    where nickname_prefix ~ '^[A-Za-z0-9_]{1,24}$'
      and starts_with(lower(p.nickname), lower(nickname_prefix))
    order by lower(p.nickname)
    limit 5;
$$;

create function public.cpi_find_configs_v4(
    search_text text, own_only boolean, favorites_only boolean,
    after_pinned boolean, after_time timestamptz, after_id uuid
)
returns table (id uuid, title text, description text, author text, created_at timestamptz,
    pinned boolean, likes bigint, favorites bigint, liked boolean, favorited boolean, avatar_key uuid,
    author_id uuid, comments bigint)
language sql stable security definer set search_path = ''
as $$
    select entry.id, entry.title, entry.description, entry.author, entry.created_at,
        entry.pinned, entry.likes, entry.favorites, entry.liked, entry.favorited, entry.avatar_key,
        p.public_id, (select count(*) from cpi_community.config_comments comment
            where comment.config_id = entry.id and comment.body is not null)
    from public.cpi_find_configs_v3($1, $2, $3, $4, $5, $6) with ordinality as entry
    join cpi_community.configs c on c.id = entry.id
    join cpi_community.profiles p on p.user_id = c.author_id
    order by entry.ordinality;
$$;

create function cpi_community.catalog_social_entry(config_id uuid)
returns table (id uuid, title text, description text, author text, created_at timestamptz,
    pinned boolean, likes bigint, favorites bigint, liked boolean, favorited boolean, avatar_key uuid,
    author_id uuid, comments bigint)
language sql stable set search_path = ''
as $$
    select c.id, c.title, c.description, p.nickname, c.created_at, c.pinned,
        reactions.likes, reactions.favorites, reactions.liked, reactions.favorited, p.avatar_key, p.public_id,
        (select count(*) from cpi_community.config_comments comment
            where comment.config_id = c.id and comment.body is not null)
    from cpi_community.configs c
    join cpi_community.profiles p on p.user_id = c.author_id
    cross join lateral (
        select count(*) filter (where r.kind = 'like') as likes,
            count(*) filter (where r.kind = 'favorite') as favorites,
            coalesce(bool_or(r.user_id = (select auth.uid())) filter (where r.kind = 'like'), false) as liked,
            coalesce(bool_or(r.user_id = (select auth.uid())) filter (where r.kind = 'favorite'), false) as favorited
        from cpi_community.reactions r where r.config_id = c.id
    ) reactions
    where c.id = config_id;
$$;
revoke all on function cpi_community.catalog_social_entry(uuid) from public, anon, authenticated;

create function public.cpi_get_catalog_entry(config_id uuid)
returns table (id uuid, title text, description text, author text, created_at timestamptz,
    pinned boolean, likes bigint, favorites bigint, liked boolean, favorited boolean, avatar_key uuid,
    author_id uuid, comments bigint)
language sql stable security definer set search_path = ''
as $$
    select * from cpi_community.catalog_social_entry(config_id);
$$;

create function public.cpi_find_profile_configs(
    profile_id uuid, after_pinned boolean, after_time timestamptz, after_id uuid
)
returns table (id uuid, title text, description text, author text, created_at timestamptz,
    pinned boolean, likes bigint, favorites bigint, liked boolean, favorited boolean, avatar_key uuid,
    author_id uuid, comments bigint)
language sql stable security definer set search_path = ''
as $$
    with matches as (
        select c.id, c.created_at, c.pinned
        from cpi_community.profiles p
        join cpi_community.configs c on c.author_id = p.user_id
        where p.public_id = profile_id
          and (after_time is null or (c.pinned, c.created_at, c.id) < (after_pinned, after_time, after_id))
        order by c.pinned desc, c.created_at desc, c.id desc
        limit 24
    )
    select entry.* from matches m
    cross join lateral cpi_community.catalog_social_entry(m.id) entry
    order by m.pinned desc, m.created_at desc, m.id desc;
$$;

create function public.cpi_set_profile_follow(profile_id uuid, selected boolean)
returns jsonb
language plpgsql security definer set search_path = ''
as $$
declare
    caller uuid := auth.uid();
    target uuid;
begin
    if caller is null or not exists (select 1 from cpi_community.profiles p where p.user_id = caller) then
        raise exception using errcode = '42501', message = 'Create a public profile first';
    end if;
    select p.user_id into target from cpi_community.profiles p where p.public_id = profile_id for key share;
    if not found then
        raise exception using errcode = 'PT404', message = 'Profile not found';
    end if;
    if target = caller or selected is null then
        raise exception using errcode = '22023', message = 'Invalid follow';
    end if;

    perform pg_advisory_xact_lock(hashtextextended(caller::text, 1));
    if selected then
        insert into cpi_community.profile_follows (follower_id, followed_id) values (caller, target)
        on conflict do nothing;
        if found then
            insert into cpi_community.notifications (recipient_id, actor_id, kind) values (target, caller, 'follow')
            on conflict (recipient_id, actor_id) where kind = 'follow' do nothing;
            if found and (select count(*) from cpi_community.notifications n
                where n.actor_id = caller and n.kind = 'follow' and n.created_at > now() - interval '1 minute') > 24 then
                raise exception using errcode = 'PT429', message = 'Follow limit reached';
            end if;
        end if;
    else
        delete from cpi_community.profile_follows f where f.follower_id = caller and f.followed_id = target;
    end if;
    return public.cpi_get_public_profile(profile_id);
end;
$$;

create function public.cpi_find_config_comments(
    config_id uuid, after_time timestamptz, after_id uuid, focus_id uuid default null
)
returns table (id uuid, parent_id uuid, body text, author_id uuid, author text, avatar_key uuid,
    created_at timestamptz, can_delete boolean, reply_to text, reply_to_id uuid, mentions jsonb)
language sql stable security definer set search_path = ''
as $$
    select c.id, c.parent_id, c.body, p.public_id, p.nickname, p.avatar_key, c.created_at,
        c.body is not null and coalesce(c.author_id = (select auth.uid()), false),
        parent_author.nickname, parent_author.public_id, c.mentions
    from cpi_community.config_comments c
    join cpi_community.profiles p on p.user_id = c.author_id
    left join cpi_community.config_comments parent on parent.id = c.parent_id
    left join cpi_community.profiles parent_author on parent_author.user_id = parent.author_id
    where c.config_id = $1
      and (($4 is not null and c.id = $4) or ($4 is null
          and (after_time is null or (c.created_at, c.id) < (after_time, after_id))
          and (c.body is not null or exists (select 1 from cpi_community.config_comments child
              where child.parent_id = c.id))))
    order by c.created_at desc, c.id desc
    limit 24;
$$;

create function public.cpi_add_config_comment(config_id uuid, parent_id uuid, comment_body text)
returns uuid
language plpgsql security definer set search_path = ''
as $$
declare
    caller uuid := auth.uid();
    config_author uuid;
    parent_author uuid;
    normalized_body text;
    resolved_mentions jsonb;
    result uuid;
begin
    if caller is null or not exists (select 1 from cpi_community.profiles p where p.user_id = caller) then
        raise exception using errcode = '42501', message = 'Create a public profile first';
    end if;
    if comment_body is null or char_length(comment_body) > 2000 then
        raise exception using errcode = '22023', message = 'Invalid comment';
    end if;
    normalized_body := regexp_replace(comment_body, '^[[:space:]]+|[[:space:]]+$', '', 'g');
    if normalized_body = '' then
        raise exception using errcode = '22023', message = 'Invalid comment';
    end if;

    perform pg_advisory_xact_lock(hashtextextended(caller::text, 2));
    if (select count(*) from cpi_community.config_comments c
        where c.author_id = caller and c.created_at > now() - interval '1 minute') >= 12 then
        raise exception using errcode = 'PT429', message = 'Comment limit reached';
    end if;
    select c.author_id into config_author from cpi_community.configs c where c.id = $1 for key share;
    if not found then
        raise exception using errcode = 'PT404', message = 'Config not found';
    end if;
    if $2 is not null then
        select c.author_id into parent_author from cpi_community.config_comments c
        where c.id = $2 and c.config_id = $1 and c.body is not null for share;
        if not found then
            raise exception using errcode = 'PT404', message = 'Comment not found';
        end if;
    end if;

    select coalesce(jsonb_object_agg(lower(p.nickname), p.public_id), '{}'::jsonb) into resolved_mentions
    from cpi_community.profiles p
    join (select distinct lower(match[1]) as nickname
        from regexp_matches(normalized_body, '(?<![A-Za-z0-9_@])@([A-Za-z0-9_]{3,24})(?![A-Za-z0-9_])', 'g') as match
    ) names on names.nickname = lower(p.nickname);
    if (select count(*) from jsonb_object_keys(resolved_mentions)) > 12 then
        raise exception using errcode = '22023', message = 'Too many mentions';
    end if;

    insert into cpi_community.config_comments (config_id, author_id, parent_id, body, mentions)
    values ($1, caller, $2, normalized_body, resolved_mentions) returning id into result;

    -- Send one notification per recipient. An explicit reply takes precedence over a mention.
    insert into cpi_community.notifications (recipient_id, actor_id, kind, comment_id)
    select distinct on (recipient_id) recipient_id, caller, kind, result
    from (
        select parent_author as recipient_id, 'reply' as kind, 1 as priority
        union all
        select p.user_id, 'mention', 2
        from jsonb_each_text(resolved_mentions) m
        join cpi_community.profiles p on p.public_id = m.value::uuid
        union all
        select config_author, 'comment', 3
    ) recipients
    where recipient_id is not null and recipient_id <> caller
    order by recipient_id, priority;
    return result;
end;
$$;

create function public.cpi_remove_config_comment(comment_id uuid)
returns boolean
language plpgsql security definer set search_path = ''
as $$
begin
    update cpi_community.config_comments c set body = null, mentions = '{}'::jsonb
    where c.id = $1 and c.author_id = (select auth.uid()) and c.body is not null;
    if not found then
        return false;
    end if;
    delete from cpi_community.notifications n where n.comment_id = $1;
    return true;
end;
$$;

create function public.cpi_find_notifications(after_time timestamptz, after_id uuid)
returns table (id uuid, kind text, actor_id uuid, actor text, avatar_key uuid,
    config_id uuid, config_title text, comment_id uuid, created_at timestamptz, read_at timestamptz)
language sql stable security definer set search_path = ''
as $$
    select n.id, n.kind, p.public_id, p.nickname, p.avatar_key, c.id, c.title, n.comment_id, n.created_at, n.read_at
    from cpi_community.notifications n
    join cpi_community.profiles p on p.user_id = n.actor_id
    left join cpi_community.config_comments comment on comment.id = n.comment_id
    left join cpi_community.configs c on c.id = comment.config_id
    where n.recipient_id = (select auth.uid())
      and (after_time is null or (n.created_at, n.id) < (after_time, after_id))
    order by n.created_at desc, n.id desc
    limit 24;
$$;

create function public.cpi_unread_notification_count()
returns bigint
language sql stable security definer set search_path = ''
as $$
    select count(*) from cpi_community.notifications n
    where n.recipient_id = (select auth.uid()) and n.read_at is null;
$$;

create function public.cpi_read_notifications(notification_id uuid)
returns void
language sql volatile security definer set search_path = ''
as $$
    update cpi_community.notifications n set read_at = now()
    where n.recipient_id = (select auth.uid()) and n.read_at is null
      and (notification_id is null or n.id = notification_id);
$$;

revoke all on function public.cpi_get_own_profile(), public.cpi_get_public_profile(uuid, text),
    public.cpi_find_mention_profiles(text), public.cpi_find_configs_v4(text, boolean, boolean, boolean, timestamptz, uuid),
    public.cpi_get_catalog_entry(uuid), public.cpi_find_profile_configs(uuid, boolean, timestamptz, uuid),
    public.cpi_set_profile_follow(uuid, boolean),
    public.cpi_find_config_comments(uuid, timestamptz, uuid, uuid), public.cpi_add_config_comment(uuid, uuid, text),
    public.cpi_remove_config_comment(uuid), public.cpi_find_notifications(timestamptz, uuid),
    public.cpi_unread_notification_count(), public.cpi_read_notifications(uuid) from public, anon, authenticated;
grant execute on function public.cpi_get_public_profile(uuid, text), public.cpi_find_mention_profiles(text),
    public.cpi_find_configs_v4(text, boolean, boolean, boolean, timestamptz, uuid),
    public.cpi_get_catalog_entry(uuid), public.cpi_find_profile_configs(uuid, boolean, timestamptz, uuid),
    public.cpi_find_config_comments(uuid, timestamptz, uuid, uuid) to anon, authenticated;
grant execute on function public.cpi_get_own_profile(), public.cpi_set_profile_follow(uuid, boolean),
    public.cpi_add_config_comment(uuid, uuid, text), public.cpi_remove_config_comment(uuid),
    public.cpi_find_notifications(timestamptz, uuid), public.cpi_unread_notification_count(),
    public.cpi_read_notifications(uuid) to authenticated;

notify pgrst, 'reload schema';
commit;
