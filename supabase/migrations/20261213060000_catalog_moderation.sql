begin;

alter table cpi_community.notifications
    drop constraint notifications_kind_check,
    drop constraint notifications_check1,
    add column moderation_reason text,
    add column moderation_config_title text,
    add constraint cpi_notification_payload check (
        (kind = 'follow' and comment_id is null and moderation_reason is null and moderation_config_title is null)
        or (kind in ('comment', 'reply', 'mention') and comment_id is not null
            and moderation_reason is null and moderation_config_title is null)
        or (kind in ('moderate_config', 'moderate_comment') and comment_id is null
            and moderation_reason is not null and char_length(moderation_reason) between 1 and 400
            and moderation_config_title is not null and char_length(moderation_config_title) between 1 and 80)
    );

create function cpi_community.can_moderate_catalog(action text)
returns boolean
language sql stable set search_path = ''
as $$
    select coalesce(action in ('config', 'comment'), false) and public.cpi_can_pin_configs();
$$;

create function cpi_community.require_moderation_reason(action text, reason text)
returns text
language plpgsql stable set search_path = ''
as $$
declare
    normalized text;
begin
    if cpi_community.can_moderate_catalog(action) is not true or not exists (
        select 1 from cpi_community.profiles p where p.user_id = (select auth.uid())
    ) then
        raise exception using errcode = '42501', message = 'Administrator profile required';
    end if;
    normalized := regexp_replace(reason, '^[[:space:]]+|[[:space:]]+$', '', 'g');
    if normalized is null or char_length(normalized) not between 1 and 400 then
        raise exception using errcode = '22023', message = 'Invalid moderation reason';
    end if;
    return normalized;
end;
$$;

create function public.cpi_moderate_catalog_config(config_id uuid, reason text)
returns boolean
language plpgsql security definer set search_path = ''
as $$
declare
    caller uuid := auth.uid();
    normalized text := cpi_community.require_moderation_reason('config', reason);
    target_author uuid;
    target_title text;
begin
    select c.author_id, c.title into target_author, target_title
    from cpi_community.configs c where c.id = $1 for update;
    if not found then
        return false;
    end if;
    if target_author = caller then
        raise exception using errcode = '42501', message = 'Use author deletion for your own config';
    end if;

    delete from cpi_community.configs c where c.id = $1;
    insert into cpi_community.notifications (recipient_id, actor_id, kind, moderation_reason, moderation_config_title)
    values (target_author, caller, 'moderate_config', normalized, target_title);
    return true;
end;
$$;

create function public.cpi_moderate_config_comment(config_id uuid, comment_id uuid, reason text)
returns boolean
language plpgsql security definer set search_path = ''
as $$
declare
    caller uuid := auth.uid();
    normalized text := cpi_community.require_moderation_reason('comment', reason);
    target_author uuid;
    target_title text;
begin
    select c.title into target_title from cpi_community.configs c where c.id = $1 for key share;
    if not found then
        return false;
    end if;
    select c.author_id into target_author from cpi_community.config_comments c
    where c.config_id = $1 and c.id = $2 and c.body is not null for update;
    if not found then
        return false;
    end if;
    if target_author = caller then
        raise exception using errcode = '42501', message = 'Use author deletion for your own comment';
    end if;

    update cpi_community.config_comments c set body = null, mentions = '{}'::jsonb where c.id = $2;
    delete from cpi_community.notifications n where n.comment_id = $2;
    insert into cpi_community.notifications (recipient_id, actor_id, kind, moderation_reason, moderation_config_title)
    values (target_author, caller, 'moderate_comment', normalized, target_title);
    return true;
end;
$$;

create function cpi_community.notification_page(after_time timestamptz, after_id uuid, include_moderation boolean)
returns table (id uuid, kind text, actor_id uuid, actor text, avatar_key uuid,
    config_id uuid, config_title text, comment_id uuid, created_at timestamptz, read_at timestamptz,
    moderation_reason text)
language sql stable set search_path = ''
as $$
    select n.id, n.kind, p.public_id, p.nickname, p.avatar_key, c.id, coalesce(n.moderation_config_title, c.title),
        n.comment_id, n.created_at, n.read_at, n.moderation_reason
    from cpi_community.notifications n
    join cpi_community.profiles p on p.user_id = n.actor_id
    left join cpi_community.config_comments comment on comment.id = n.comment_id
    left join cpi_community.configs c on c.id = comment.config_id
    where n.recipient_id = (select auth.uid())
      and (include_moderation or n.moderation_reason is null)
      and (after_time is null or (n.created_at, n.id) < (after_time, after_id))
    order by n.created_at desc, n.id desc
    limit 24;
$$;

create function cpi_community.unread_notification_count(include_moderation boolean)
returns bigint
language sql stable set search_path = ''
as $$
    select count(*) from cpi_community.notifications n
    where n.recipient_id = (select auth.uid()) and n.read_at is null
      and (include_moderation or n.moderation_reason is null);
$$;

create function cpi_community.read_notifications(notification_id uuid, include_moderation boolean)
returns void
language sql volatile set search_path = ''
as $$
    update cpi_community.notifications n set read_at = now()
    where n.recipient_id = (select auth.uid()) and n.read_at is null
      and (include_moderation or n.moderation_reason is null)
      and (notification_id is null or n.id = notification_id);
$$;

create or replace function public.cpi_find_notifications(after_time timestamptz, after_id uuid)
returns table (id uuid, kind text, actor_id uuid, actor text, avatar_key uuid,
    config_id uuid, config_title text, comment_id uuid, created_at timestamptz, read_at timestamptz)
language sql stable security definer set search_path = ''
as $$
    select n.id, n.kind, n.actor_id, n.actor, n.avatar_key, n.config_id, n.config_title, n.comment_id, n.created_at, n.read_at
    from cpi_community.notification_page($1, $2, false) n
    order by n.created_at desc, n.id desc;
$$;

create or replace function public.cpi_unread_notification_count()
returns bigint
language sql stable security definer set search_path = ''
as $$
    select cpi_community.unread_notification_count(false);
$$;

create or replace function public.cpi_read_notifications(notification_id uuid)
returns void
language sql volatile security definer set search_path = ''
as $$
    select cpi_community.read_notifications(notification_id, false);
$$;

create function public.cpi_find_notifications_v2(after_time timestamptz, after_id uuid)
returns table (id uuid, kind text, actor_id uuid, actor text, avatar_key uuid,
    config_id uuid, config_title text, comment_id uuid, created_at timestamptz, read_at timestamptz,
    moderation_reason text)
language sql stable security definer set search_path = ''
as $$
    select n.* from cpi_community.notification_page($1, $2, true) n order by n.created_at desc, n.id desc;
$$;

create function public.cpi_unread_notification_count_v2()
returns bigint
language sql stable security definer set search_path = ''
as $$
    select cpi_community.unread_notification_count(true);
$$;

create function public.cpi_read_notifications_v2(notification_id uuid)
returns void
language sql volatile security definer set search_path = ''
as $$
    select cpi_community.read_notifications(notification_id, true);
$$;

revoke all on function cpi_community.can_moderate_catalog(text), cpi_community.require_moderation_reason(text, text),
    cpi_community.notification_page(timestamptz, uuid, boolean), cpi_community.unread_notification_count(boolean),
    cpi_community.read_notifications(uuid, boolean),
    public.cpi_moderate_catalog_config(uuid, text), public.cpi_moderate_config_comment(uuid, uuid, text),
    public.cpi_find_notifications_v2(timestamptz, uuid), public.cpi_unread_notification_count_v2(),
    public.cpi_read_notifications_v2(uuid) from public, anon, authenticated;
grant execute on function public.cpi_moderate_catalog_config(uuid, text), public.cpi_moderate_config_comment(uuid, uuid, text),
    public.cpi_find_notifications_v2(timestamptz, uuid), public.cpi_unread_notification_count_v2(),
    public.cpi_read_notifications_v2(uuid) to authenticated;

notify pgrst, 'reload schema';
commit;
