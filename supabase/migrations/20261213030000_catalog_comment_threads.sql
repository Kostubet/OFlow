begin;

create index cpi_config_comment_roots on cpi_community.config_comments (config_id, created_at desc, id desc)
    where parent_id is null;

create view cpi_community.comment_thread_rows as
    select c.id, c.config_id, c.parent_id, c.body, p.public_id as author_id, p.nickname as author,
        p.avatar_key, c.created_at, c.body is not null and coalesce(c.author_id = (select auth.uid()), false) as can_delete,
        parent_author.nickname as reply_to, parent_author.public_id as reply_to_id, c.mentions
    from cpi_community.config_comments c
    join cpi_community.profiles p on p.user_id = c.author_id
    left join cpi_community.config_comments parent on parent.id = c.parent_id
    left join cpi_community.profiles parent_author on parent_author.user_id = parent.author_id;

-- Resolve existing parent links so deleting an account promotes the directly orphaned replies.
create function cpi_community.comment_thread_root(config_id uuid, comment_id uuid)
returns uuid
language sql stable set search_path = ''
as $$
    with recursive ancestors(id, parent_id) as (
        select c.id, c.parent_id
        from cpi_community.config_comments c where c.id = $2 and c.config_id = $1
        union all
        select parent.id, parent.parent_id
        from ancestors a
        join cpi_community.config_comments parent on parent.id = a.parent_id and parent.config_id = $1
    )
    select id from ancestors where parent_id is null;
$$;

-- Traverse every link in a requested branch before applying the existing visibility rule.
create function cpi_community.visible_comment_descendants(config_id uuid, root_id uuid)
returns table (id uuid, created_at timestamptz)
language sql stable set search_path = ''
as $$
    with recursive descendants(id, created_at, has_body) as (
        select c.id, c.created_at, c.body is not null
        from cpi_community.config_comments c where c.parent_id = $2 and c.config_id = $1
        union all
        select c.id, c.created_at, c.body is not null
        from descendants d
        join cpi_community.config_comments c on c.parent_id = d.id and c.config_id = $1
    )
    select d.id, d.created_at from descendants d
    where d.has_body or exists (select 1 from cpi_community.config_comments child where child.parent_id = d.id);
$$;

create function public.cpi_find_config_comment_threads(
    config_id uuid, after_time timestamptz, after_id uuid, focus_id uuid default null
)
returns table (id uuid, parent_id uuid, body text, author_id uuid, author text, avatar_key uuid,
    created_at timestamptz, can_delete boolean, reply_to text, reply_to_id uuid, mentions jsonb, reply_count bigint)
language sql stable security definer set search_path = ''
as $$
    with page as (
        (select c.id, c.created_at
        from cpi_community.config_comments c
        where $4 is null and c.config_id = $1 and c.parent_id is null
          and ($2 is null or (c.created_at, c.id) < ($2, $3))
          and (c.body is not null or exists (select 1 from cpi_community.config_comments child
              where child.parent_id = c.id))
        order by c.created_at desc, c.id desc
        limit 24)
        union all
        select c.id, c.created_at
        from cpi_community.config_comments c
        where $4 is not null and c.id = cpi_community.comment_thread_root($1, $4)
    )
    select c.id, c.parent_id, c.body, c.author_id, c.author, c.avatar_key, c.created_at, c.can_delete,
        c.reply_to, c.reply_to_id, c.mentions,
        (select count(*) from cpi_community.visible_comment_descendants($1, p.id))
    from page p
    join cpi_community.comment_thread_rows c on c.id = p.id
    order by p.created_at desc, p.id desc;
$$;

create function public.cpi_find_config_comment_replies(
    config_id uuid, root_id uuid, after_time timestamptz, after_id uuid, focus_id uuid default null
)
returns table (id uuid, parent_id uuid, body text, author_id uuid, author text, avatar_key uuid,
    created_at timestamptz, can_delete boolean, reply_to text, reply_to_id uuid, mentions jsonb, reply_count bigint)
language sql stable security definer set search_path = ''
as $$
    with page as (
        (select d.id, d.created_at
        from cpi_community.visible_comment_descendants($1, $2) d
        where $5 is null and exists (select 1 from cpi_community.config_comments root
            where root.id = $2 and root.config_id = $1 and root.parent_id is null)
          and ($3 is null or (d.created_at, d.id) < ($3, $4))
        order by d.created_at desc, d.id desc
        limit 24)
        union all
        select c.id, c.created_at
        from cpi_community.config_comments c
        where $5 is not null and $5 <> $2 and c.id = $5 and $2 = cpi_community.comment_thread_root($1, $5)
    )
    select c.id, c.parent_id, c.body, c.author_id, c.author, c.avatar_key, c.created_at, c.can_delete,
        c.reply_to, c.reply_to_id, c.mentions, 0::bigint
    from page p
    join cpi_community.comment_thread_rows c on c.id = p.id
    order by p.created_at desc, p.id desc;
$$;

revoke all on cpi_community.comment_thread_rows from public, anon, authenticated;
revoke all on function cpi_community.comment_thread_root(uuid, uuid),
    cpi_community.visible_comment_descendants(uuid, uuid),
    public.cpi_find_config_comment_threads(uuid, timestamptz, uuid, uuid),
    public.cpi_find_config_comment_replies(uuid, uuid, timestamptz, uuid, uuid)
    from public, anon, authenticated;
grant execute on function public.cpi_find_config_comment_threads(uuid, timestamptz, uuid, uuid),
    public.cpi_find_config_comment_replies(uuid, uuid, timestamptz, uuid, uuid) to anon, authenticated;

notify pgrst, 'reload schema';
commit;
