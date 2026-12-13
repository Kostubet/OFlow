-- Run against an isolated development database with all catalog migrations applied.
begin;

insert into auth.users (id, email) values
    ('30000000-0000-4000-8000-000000000001', 'threads-owner@example.test'),
    ('30000000-0000-4000-8000-000000000002', 'threads-reader@example.test');

set local role authenticated;
select set_config('request.jwt.claim.sub', '30000000-0000-4000-8000-000000000001', true);
select public.cpi_set_profile_name('test_threads_owner');
select set_config('cpi.threads_owner', public.cpi_get_own_profile() ->> 'id', true);
select set_config('cpi.threads_config', public.cpi_publish_config('Thread fixture', '',
    '{"format":"cherrypick-icons-settings","version":1,"settings":{"color_mode":0}}')::text, true);
select set_config('cpi.threads_other_config', public.cpi_publish_config('Second thread fixture', '',
    '{"format":"cherrypick-icons-settings","version":1,"settings":{"color_mode":0}}')::text, true);
select set_config('cpi.threads_root', public.cpi_add_config_comment(current_setting('cpi.threads_config')::uuid,
    null, 'Original comment')::text, true);

select set_config('request.jwt.claim.sub', '30000000-0000-4000-8000-000000000002', true);
select public.cpi_set_profile_name('test_threads_reader');
select set_config('cpi.threads_parent', public.cpi_add_config_comment(current_setting('cpi.threads_config')::uuid,
    current_setting('cpi.threads_root')::uuid, 'First reply')::text, true);
select set_config('cpi.threads_second_root', public.cpi_add_config_comment(current_setting('cpi.threads_config')::uuid,
    null, 'Independent thread')::text, true);
select set_config('cpi.threads_other_root', public.cpi_add_config_comment(current_setting('cpi.threads_other_config')::uuid,
    null, 'Other config thread')::text, true);

select set_config('request.jwt.claim.sub', '30000000-0000-4000-8000-000000000001', true);
select set_config('cpi.threads_descendant', public.cpi_add_config_comment(current_setting('cpi.threads_config')::uuid,
    current_setting('cpi.threads_parent')::uuid, 'Reply to a reply @test_threads_reader')::text, true);
select set_config('cpi.threads_orphan', public.cpi_add_config_comment(current_setting('cpi.threads_config')::uuid,
    current_setting('cpi.threads_second_root')::uuid, 'Later promoted to a root')::text, true);
do $$
declare
    config uuid := current_setting('cpi.threads_config')::uuid;
    root_id uuid := current_setting('cpi.threads_root')::uuid;
    descendant uuid := current_setting('cpi.threads_descendant')::uuid;
    entry record;
begin
    select * into strict entry from public.cpi_find_config_comment_threads(config, null, null, descendant);
    if entry.id <> root_id or entry.parent_id is not null or entry.reply_count <> 2 or not entry.can_delete
        or entry.author_id::text <> current_setting('cpi.threads_owner') then
        raise exception 'Focused descendant did not return its editable root: %', entry;
    end if;
    if exists (select 1 from public.cpi_find_config_comment_replies(config,
            current_setting('cpi.threads_second_root')::uuid, null, null, descendant))
        or exists (select 1 from public.cpi_find_config_comment_threads(
            current_setting('cpi.threads_other_config')::uuid, null, null, descendant))
        or exists (select 1 from public.cpi_find_config_comment_replies(config,
            current_setting('cpi.threads_other_root')::uuid, null, null))
        or exists (select 1 from public.cpi_find_config_comment_replies(config,
            current_setting('cpi.threads_parent')::uuid, null, null))
        or exists (select 1 from public.cpi_find_config_comment_replies(config, root_id, null, null, root_id)) then
        raise exception 'A root or descendant crossed its config or branch boundary';
    end if;
    select * into strict entry from public.cpi_find_config_comment_replies(config, root_id, null, null, descendant);
    if entry.id <> descendant or entry.parent_id::text <> current_setting('cpi.threads_parent')
        or entry.reply_to <> 'test_threads_reader' or entry.reply_to_id is null or entry.reply_count <> 0
        or not (entry.mentions ? 'test_threads_reader') then
        raise exception 'Focused nested reply lost its parent or mentions: %', entry;
    end if;
    if (select count(*) from public.cpi_find_config_comments(config, null, null)) <> 5 then
        raise exception 'Original flat endpoint changed';
    end if;
end;
$$;

select set_config('request.jwt.claim.sub', '30000000-0000-4000-8000-000000000002', true);
select public.cpi_remove_config_comment(current_setting('cpi.threads_parent')::uuid);
select set_config('request.jwt.claim.sub', '30000000-0000-4000-8000-000000000001', true);
select public.cpi_remove_config_comment(current_setting('cpi.threads_root')::uuid);

reset role;
-- Fixture timestamps intentionally tie so both pages rely on the UUID tie-breaker.
insert into cpi_community.config_comments (config_id, author_id, parent_id, body, mentions)
select current_setting('cpi.threads_config')::uuid, '30000000-0000-4000-8000-000000000001',
    null, 'Root ' || n, '{}'::jsonb from generate_series(1, 23) n;
insert into cpi_community.config_comments (config_id, author_id, parent_id, body, mentions)
select current_setting('cpi.threads_config')::uuid, '30000000-0000-4000-8000-000000000001',
    current_setting('cpi.threads_root')::uuid, 'Reply ' || n, '{}'::jsonb from generate_series(1, 23) n;
insert into cpi_community.config_comments (config_id, author_id, parent_id, body, mentions)
values (current_setting('cpi.threads_config')::uuid, '30000000-0000-4000-8000-000000000001',
    current_setting('cpi.threads_root')::uuid, null, '{}'::jsonb);

set local role anon;
select set_config('request.jwt.claim.sub', '', true);
do $$
declare
    config uuid := current_setting('cpi.threads_config')::uuid;
    root_id uuid := current_setting('cpi.threads_root')::uuid;
    removed_reply uuid := current_setting('cpi.threads_parent')::uuid;
    entry record;
    cursor_row record;
begin
    select * into strict entry from public.cpi_find_config_comment_threads(config, null, null, removed_reply);
    if entry.id <> root_id or entry.body is not null or entry.can_delete or entry.reply_count <> 25 then
        raise exception 'Deleted root did not preserve its thread or counted a hidden reply: %', entry;
    end if;
    if not exists (select 1 from public.cpi_find_config_comment_replies(config, root_id, null, null, removed_reply) r
        where r.id = removed_reply and r.body is null and not r.can_delete and r.mentions = '{}'::jsonb) then
        raise exception 'Deleted intermediate reply lost its placeholder';
    end if;
    if (select count(*) from public.cpi_find_config_comment_threads(config, null, null)) <> 24
        or (select count(*) from public.cpi_find_config_comment_replies(config, root_id, null, null)) <> 24 then
        raise exception 'Thread or reply first page did not return 24 entries';
    end if;
    select * into strict cursor_row from public.cpi_find_config_comment_threads(config, null, null) offset 23;
    if (select count(*) from public.cpi_find_config_comment_threads(config, cursor_row.created_at, cursor_row.id)) <> 1 then
        raise exception 'Thread cursor dropped/fetched duplicate entries sharing a timestamp';
    end if;
    select * into strict cursor_row from public.cpi_find_config_comment_replies(config, root_id, null, null) offset 23;
    if (select count(*) from public.cpi_find_config_comment_replies(config, root_id, cursor_row.created_at, cursor_row.id)) <> 1 then
        raise exception 'Reply cursor dropped/fetched duplicate entries sharing a timestamp';
    end if;
    begin
        perform 1 from cpi_community.comment_thread_rows;
        raise exception 'Anonymous callers can select the internal view';
    exception when insufficient_privilege then null;
    end;
end;
$$;

reset role;
delete from auth.users where id = '30000000-0000-4000-8000-000000000002';
set local role anon;
do $$
declare
    config uuid := current_setting('cpi.threads_config')::uuid;
    orphan uuid := current_setting('cpi.threads_orphan')::uuid;
    descendant uuid := current_setting('cpi.threads_descendant')::uuid;
begin
    if not exists (select 1 from public.cpi_find_config_comment_threads(config, null, null, orphan)
        where id = orphan and parent_id is null and reply_count = 0)
        or not exists (select 1 from public.cpi_find_config_comment_threads(config, null, null, descendant)
            where id = descendant and parent_id is null and reply_count = 0) then
        raise exception 'Removing an author stranded orphaned replies';
    end if;
end;
$$;

rollback;
