-- Run against an isolated development database with all catalog migrations applied.
begin;

insert into auth.users (id, email) values
    ('60000000-0000-4000-8000-000000000001', 'moderator@example.test'),
    ('60000000-0000-4000-8000-000000000002', 'config-author@example.test'),
    ('60000000-0000-4000-8000-000000000003', 'comment-author@example.test');
insert into auth.identities (provider, provider_id, user_id, identity_data)
values ('github', '336900904', '60000000-0000-4000-8000-000000000001', '{"sub":"336900904"}');

set local role authenticated;
select set_config('request.jwt.claim.sub', '60000000-0000-4000-8000-000000000002', true);
select public.cpi_set_profile_name('test_mod_config_author');
select set_config('cpi.mod_config_author', public.cpi_get_own_profile() ->> 'id', true);
select set_config('cpi.mod_config', public.cpi_publish_config('Moderated config fixture', '',
    '{"format":"cherrypick-icons-settings","version":1,"settings":{"color_mode":0}}')::text, true);

select set_config('request.jwt.claim.sub', '60000000-0000-4000-8000-000000000003', true);
select public.cpi_set_profile_name('Kostubet');
select public.cpi_set_profile_follow(current_setting('cpi.mod_config_author')::uuid, true);
select set_config('cpi.mod_comment', public.cpi_add_config_comment(current_setting('cpi.mod_config')::uuid,
    null, 'Comment to remove @test_mod_config_author')::text, true);
do $$
begin
    begin
        perform public.cpi_moderate_catalog_config(current_setting('cpi.mod_config')::uuid, 'Impersonated moderator');
        raise exception 'Matching a moderator nickname granted moderation access';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.cpi_moderate_config_comment(current_setting('cpi.mod_config')::uuid,
            current_setting('cpi.mod_comment')::uuid, 'Impersonated moderator');
        raise exception 'An unprivileged user could moderate comments';
    exception when insufficient_privilege then null;
    end;
end;
$$;

select set_config('request.jwt.claim.sub', '60000000-0000-4000-8000-000000000001', true);
do $$
begin
    begin
        perform public.cpi_moderate_catalog_config(current_setting('cpi.mod_config')::uuid, 'No public profile');
        raise exception 'Moderation did not require a GitHub administrator to have a public profile';
    exception when insufficient_privilege then null;
    end;
end;
$$;
select public.cpi_set_profile_name('test_mod_admin');
select set_config('cpi.mod_admin', public.cpi_get_own_profile() ->> 'id', true);
select set_config('cpi.mod_own_config', public.cpi_publish_config('Moderator own config', '',
    '{"format":"cherrypick-icons-settings","version":1,"settings":{"color_mode":0}}')::text, true);
select set_config('cpi.mod_reply', public.cpi_add_config_comment(current_setting('cpi.mod_config')::uuid,
    current_setting('cpi.mod_comment')::uuid, 'This reply remains until config deletion')::text, true);

do $$
declare
    cfg uuid := current_setting('cpi.mod_config')::uuid;
    comment uuid := current_setting('cpi.mod_comment')::uuid;
    own_cfg uuid := current_setting('cpi.mod_own_config')::uuid;
    own_reply uuid := current_setting('cpi.mod_reply')::uuid;
    reason text;
begin
    for reason in select unnest(array[null::text, E' \n\t ', repeat('a', 401)]) loop
        begin
            perform public.cpi_moderate_catalog_config(cfg, reason);
            raise exception 'Moderation accepted an invalid config reason';
        exception when invalid_parameter_value then null;
        end;
        begin
            perform public.cpi_moderate_config_comment(cfg, comment, reason);
            raise exception 'Moderation accepted an invalid comment reason';
        exception when invalid_parameter_value then null;
        end;
    end loop;
    begin
        perform public.cpi_moderate_catalog_config(own_cfg, 'Own config');
        raise exception 'Moderator was allowed to use moderation to remove an own config';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.cpi_moderate_config_comment(cfg, own_reply, 'Own reply');
        raise exception 'Moderator was allowed to use moderation to remove an own comment';
    exception when insufficient_privilege then null;
    end;
    if public.cpi_moderate_config_comment(own_cfg, comment, 'Wrong config') is distinct from false then
        raise exception 'Moderation removed a comment in the wrong config';
    end if;
    if not public.cpi_moderate_config_comment(cfg, comment, E'\n  Comment reason \t')
        or public.cpi_moderate_config_comment(cfg, comment, 'Repeated') then
        raise exception 'Comment moderation was not applied exactly once';
    end if;
    if not exists (select 1 from public.cpi_find_config_comment_threads(cfg, null, null, comment)
            where id = comment and body is null and mentions = '{}'::jsonb and reply_count = 1)
        or not exists (select 1 from public.cpi_find_config_comment_replies(cfg, comment, null, null)
            where parent_id = comment and body is not null) then
        raise exception 'Moderation did not redact the comment while preserving replies';
    end if;
    if exists (select 1 from public.cpi_find_notifications_v2(null, null) where kind like 'moderate_%') then
        raise exception 'Moderation notices were sent to the moderator rather than authors';
    end if;
    if not public.cpi_moderate_catalog_config(cfg, ' ' || repeat('a', 400) || ' ')
        or public.cpi_moderate_catalog_config(cfg, 'Repeated') then
        raise exception 'Config moderation was not applied exactly once';
    end if;
    if exists (select 1 from public.cpi_get_catalog_entry(cfg))
        or exists (select 1 from public.cpi_find_config_comments(cfg, null, null)) then
        raise exception 'Moderation left the config or its comments available';
    end if;
end;
$$;

select set_config('request.jwt.claim.sub', '60000000-0000-4000-8000-000000000002', true);
do $$
declare
    notice record;
begin
    if public.cpi_unread_notification_count() <> 1 or public.cpi_unread_notification_count_v2() <> 2
        or (select count(*) from public.cpi_find_notifications(null, null) where kind = 'follow') <> 1
        or exists (select 1 from public.cpi_find_notifications(null, null) where kind <> 'follow') then
        raise exception 'Legacy inbox counted moderation or config cascade left old notifications';
    end if;
    select * into strict notice from public.cpi_find_notifications_v2(null, null) where kind = 'moderate_config';
    if notice.config_title <> 'Moderated config fixture' or notice.config_id is not null or notice.comment_id is not null
        or notice.moderation_reason is distinct from repeat('a', 400)
        or notice.actor_id::text is distinct from current_setting('cpi.mod_admin') then
        raise exception 'Config moderation notice did not retain the title or normalized reason: %', notice;
    end if;
    perform public.cpi_read_notifications(notice.id);
    if public.cpi_unread_notification_count_v2() <> 2 then
        raise exception 'Legacy single-read modified a moderation notice';
    end if;
    perform public.cpi_read_notifications(null);
    if public.cpi_unread_notification_count() <> 0 or public.cpi_unread_notification_count_v2() <> 1 then
        raise exception 'Legacy mark-all read a hidden moderation notice';
    end if;
    perform public.cpi_read_notifications_v2(notice.id);
    if public.cpi_unread_notification_count_v2() <> 0 then
        raise exception 'Reading the config moderation notice did not persist';
    end if;
end;
$$;

select set_config('request.jwt.claim.sub', '60000000-0000-4000-8000-000000000003', true);
do $$
declare
    notice record;
begin
    select * into strict notice from public.cpi_find_notifications_v2(null, null);
    if notice.kind <> 'moderate_comment' or notice.config_title <> 'Moderated config fixture'
        or notice.moderation_reason <> 'Comment reason' or notice.config_id is not null or notice.comment_id is not null
        or public.cpi_unread_notification_count() <> 0 or public.cpi_unread_notification_count_v2() <> 1 then
        raise exception 'Comment moderation notice was lost, misrouted, or exposed through the legacy inbox';
    end if;
    perform public.cpi_read_notifications_v2(null);
    if public.cpi_unread_notification_count_v2() <> 0 then
        raise exception 'Marking all notifications read left the comment moderation unread';
    end if;
end;
$$;

set local role anon;
select set_config('request.jwt.claim.sub', '', true);
do $$
begin
    if has_function_privilege(current_user, 'public.cpi_moderate_catalog_config(uuid,text)', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_moderate_config_comment(uuid,uuid,text)', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_find_notifications_v2(timestamptz,uuid)', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_unread_notification_count_v2()', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_read_notifications_v2(uuid)', 'EXECUTE') then
        raise exception 'Anonymous callers received moderation or inbox permissions';
    end if;
end;
$$;

rollback;
