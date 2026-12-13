begin;

create table cpi_community.comment_likes (
    comment_id uuid not null references cpi_community.config_comments(id) on delete cascade,
    user_id uuid not null references auth.users(id) on delete cascade,
    primary key (comment_id, user_id)
);
create index cpi_comment_likes_by_user on cpi_community.comment_likes (user_id);
alter table cpi_community.comment_likes enable row level security;
revoke all on cpi_community.comment_likes from public, anon, authenticated;

create function cpi_community.comment_like_status(target uuid)
returns table (likes bigint, liked boolean)
language sql stable set search_path = ''
as $$
    select count(*), coalesce(bool_or(r.user_id = (select auth.uid())), false)
    from cpi_community.comment_likes r where r.comment_id = target;
$$;

create function public.cpi_set_config_comment_like(config_id uuid, comment_id uuid, selected boolean)
returns table (likes bigint, liked boolean)
language plpgsql security definer set search_path = ''
as $$
declare
    caller uuid := auth.uid();
begin
    if caller is null or not exists (select 1 from cpi_community.profiles p where p.user_id = caller) then
        raise exception using errcode = '42501', message = 'Create a public profile first';
    end if;
    if selected is null then
        raise exception using errcode = '22023', message = 'Select or clear the like';
    end if;

    -- Serialize with soft deletion, and make the requested state idempotent.
    perform 1 from cpi_community.config_comments c
    where c.id = $2 and c.config_id = $1 and c.body is not null for update;
    if not found then
        raise exception using errcode = 'PT404', message = 'Comment not found';
    end if;
    if selected then
        insert into cpi_community.comment_likes values ($2, caller) on conflict do nothing;
    else
        delete from cpi_community.comment_likes l where l.comment_id = $2 and l.user_id = caller;
    end if;
    return query select * from cpi_community.comment_like_status($2);
end;
$$;

create function public.cpi_find_config_comment_threads_v2(
    config_id uuid, after_time timestamptz, after_id uuid, focus_id uuid,
    popular boolean, after_likes bigint
)
returns table (id uuid, parent_id uuid, body text, author_id uuid, author text, avatar_key uuid,
    created_at timestamptz, can_delete boolean, reply_to text, reply_to_id uuid, mentions jsonb,
    reply_count bigint, likes bigint, liked boolean)
language sql stable security definer set search_path = ''
as $$
    with recent as (
        select c.id, c.created_at, c.reply_count, 0::bigint as rank
        from public.cpi_find_config_comment_threads($1, $2, $3, $4) c
        where $5 is not true or $4 is not null
    ), ranked as (
        select c.id, c.created_at, coalesce(r.likes, 0) as rank
        from cpi_community.config_comments c
        cross join lateral (
            select count(*) as likes from cpi_community.comment_likes l
            where l.comment_id = c.id and c.body is not null
        ) r
        where $5 is true and $4 is null and c.config_id = $1 and c.parent_id is null
          and (c.body is not null or exists (select 1 from cpi_community.config_comments child
              where child.parent_id = c.id))
          and ($2 is null or (r.likes, c.created_at, c.id) < ($6, $2, $3))
        order by r.likes desc, c.created_at desc, c.id desc
        limit 24
    ), page as (
        select * from recent
        union all
        select p.id, p.created_at,
            (select count(*) from cpi_community.visible_comment_descendants($1, p.id)), p.rank
        from ranked p
    )
    select c.id, c.parent_id, c.body, c.author_id, c.author, c.avatar_key, c.created_at, c.can_delete,
        c.reply_to, c.reply_to_id, c.mentions, p.reply_count,
        case when c.body is null then 0 else l.likes end, c.body is not null and l.liked
    from page p
    join cpi_community.comment_thread_rows c on c.id = p.id
    cross join lateral cpi_community.comment_like_status(p.id) l
    order by p.rank desc, p.created_at desc, p.id desc;
$$;

create function public.cpi_find_config_comment_replies_v2(
    config_id uuid, root_id uuid, after_time timestamptz, after_id uuid, focus_id uuid
)
returns table (id uuid, parent_id uuid, body text, author_id uuid, author text, avatar_key uuid,
    created_at timestamptz, can_delete boolean, reply_to text, reply_to_id uuid, mentions jsonb,
    reply_count bigint, likes bigint, liked boolean)
language sql stable security definer set search_path = ''
as $$
    select c.*, case when c.body is null then 0 else l.likes end, c.body is not null and l.liked
    from public.cpi_find_config_comment_replies($1, $2, $3, $4, $5) c
    cross join lateral cpi_community.comment_like_status(c.id) l
    order by c.created_at desc, c.id desc;
$$;

revoke all on function cpi_community.comment_like_status(uuid),
    public.cpi_set_config_comment_like(uuid, uuid, boolean),
    public.cpi_find_config_comment_threads_v2(uuid, timestamptz, uuid, uuid, boolean, bigint),
    public.cpi_find_config_comment_replies_v2(uuid, uuid, timestamptz, uuid, uuid)
    from public, anon, authenticated;
grant execute on function public.cpi_set_config_comment_like(uuid, uuid, boolean) to authenticated;
grant execute on function public.cpi_find_config_comment_threads_v2(uuid, timestamptz, uuid, uuid, boolean, bigint),
    public.cpi_find_config_comment_replies_v2(uuid, uuid, timestamptz, uuid, uuid) to anon, authenticated;

notify pgrst, 'reload schema';
commit;
