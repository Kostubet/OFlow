-- Run against an isolated development database with all catalog migrations applied.
begin;

insert into auth.users (id, email) values
    ('10000000-0000-4000-8000-000000000001', 'social-owner@example.test'),
    ('10000000-0000-4000-8000-000000000002', 'social-reader@example.test'),
    ('10000000-0000-4000-8000-000000000003', 'social-mentioned@example.test'),
    ('10000000-0000-4000-8000-000000000004', 'social-other@example.test');

set local role authenticated;
select set_config('request.jwt.claim.sub', '10000000-0000-4000-8000-000000000001', true);
select public.cpi_set_profile_name('test_soc_owner');
select set_config('cpi.test_social_owner', public.cpi_get_own_profile() ->> 'id', true);
select set_config('cpi.test_social_config', public.cpi_publish_config('Social fixture', '',
    '{"format":"cherrypick-icons-settings","version":1,"settings":{"color_mode":0}}')::text, true);
select set_config('cpi.test_social_other_config', public.cpi_publish_config('Social pagination fixture', '',
    '{"format":"cherrypick-icons-settings","version":1,"settings":{"color_mode":0}}')::text, true);

select set_config('request.jwt.claim.sub', '10000000-0000-4000-8000-000000000003', true);
select public.cpi_set_profile_name('test_soc_mentioned');
select set_config('cpi.test_social_mentioned', public.cpi_get_own_profile() ->> 'id', true);
select set_config('cpi.test_social_avatar', public.cpi_set_profile_avatar('/9j/2Q==')::text, true);

select set_config('request.jwt.claim.sub', '10000000-0000-4000-8000-000000000004', true);
select public.cpi_set_profile_name('test_soc_other');

select set_config('request.jwt.claim.sub', '10000000-0000-4000-8000-000000000002', true);
select public.cpi_set_profile_name('test_soc_reader');
select set_config('cpi.test_social_reader', public.cpi_get_own_profile() ->> 'id', true);
do $$
declare
    owner_profile uuid := current_setting('cpi.test_social_owner')::uuid;
    reader_profile uuid := current_setting('cpi.test_social_reader')::uuid;
    config uuid := current_setting('cpi.test_social_config')::uuid;
    owner_state jsonb;
begin
    if reader_profile = auth.uid() then
        raise exception 'Public profile exposed the auth user ID';
    end if;
    owner_state := public.cpi_set_profile_follow(owner_profile, true);
    if (owner_state ->> 'following')::boolean is distinct from true
        or (owner_state ->> 'followed_by')::boolean is distinct from false
        or (owner_state ->> 'followers')::int is distinct from 1 then
        raise exception 'Following did not update public profile state: %', owner_state;
    end if;
    perform public.cpi_set_profile_follow(owner_profile, true);
    owner_state := public.cpi_set_profile_follow(owner_profile, false);
    if (owner_state ->> 'following')::boolean is distinct from false then
        raise exception 'Unfollow did not clear the relationship';
    end if;
    perform public.cpi_set_profile_follow(owner_profile, true);
    begin
        perform public.cpi_set_profile_follow(reader_profile, true);
        raise exception 'Self follow was accepted';
    exception when invalid_parameter_value then null;
    end;
    begin
        perform public.cpi_add_config_comment(config, null, E' \t\n');
        raise exception 'Whitespace-only comment was accepted';
    exception when invalid_parameter_value then null;
    end;
    perform public.cpi_set_config_reaction(config, 'like', true);
end;
$$;

select set_config('cpi.test_social_parent', public.cpi_add_config_comment(
    current_setting('cpi.test_social_config')::uuid, null,
    ' Hi @TEST_SOC_MENTIONED and @test_soc_mentioned; mail@test_soc_other @@test_soc_other @unknown. ')::text, true);
do $$
declare
    config uuid := current_setting('cpi.test_social_config')::uuid;
    pinned_entry record;
    comment record;
begin
    begin
        perform public.cpi_add_config_comment(current_setting('cpi.test_social_other_config')::uuid,
            current_setting('cpi.test_social_parent')::uuid, 'Wrong config');
        raise exception 'A reply targeted a comment in a different config';
    exception when sqlstate 'PT404' then null;
    end;
    select * into strict pinned_entry from public.cpi_get_catalog_entry(config);
    if pinned_entry.comments <> 1 or pinned_entry.likes <> 1 or not pinned_entry.liked then
        raise exception 'Direct lookup lost comment counts or reactions';
    end if;
    select * into strict comment from public.cpi_find_config_comments(config, null, null);
    if not comment.can_delete or comment.body <> 'Hi @TEST_SOC_MENTIONED and @test_soc_mentioned; mail@test_soc_other @@test_soc_other @unknown.'
        or comment.mentions is distinct from jsonb_build_object('test_soc_mentioned', current_setting('cpi.test_social_mentioned')) then
        raise exception 'Comment normalization or mention parsing is wrong: %', comment;
    end if;
    if public.cpi_unread_notification_count() <> 0 then
        raise exception 'Posting an action notified its actor';
    end if;
end;
$$;

select set_config('request.jwt.claim.sub', '10000000-0000-4000-8000-000000000001', true);
do $$
declare
    reader_state jsonb := public.cpi_get_public_profile(current_setting('cpi.test_social_reader')::uuid);
begin
    if (reader_state ->> 'following')::boolean is distinct from false
        or (reader_state ->> 'followed_by')::boolean is distinct from true then
        raise exception 'Incoming following state is incorrect: %', reader_state;
    end if;
    if (select count(*) from public.cpi_find_notifications(null, null) where kind = 'follow') <> 1
        or (select count(*) from public.cpi_find_notifications(null, null) where kind = 'comment') <> 1
        or public.cpi_unread_notification_count() <> 2 then
        raise exception 'Config owner missed notifications or received duplicate follow notifications';
    end if;
    if public.cpi_remove_config_comment(current_setting('cpi.test_social_parent')::uuid) then
        raise exception 'Config owner deleted another account''s comment';
    end if;
end;
$$;
select set_config('cpi.test_social_follow_notice', id::text, true)
    from public.cpi_find_notifications(null, null) where kind = 'follow';
select set_config('cpi.test_social_reply', public.cpi_add_config_comment(
    current_setting('cpi.test_social_config')::uuid, current_setting('cpi.test_social_parent')::uuid,
    'Thanks, @test_soc_reader and @test_soc_mentioned.')::text, true);

select set_config('request.jwt.claim.sub', '10000000-0000-4000-8000-000000000002', true);
do $$
declare
    notice record;
begin
    select * into strict notice from public.cpi_find_notifications(null, null);
    if notice.kind <> 'reply' or notice.actor_id::text <> current_setting('cpi.test_social_owner')
        or notice.comment_id::text <> current_setting('cpi.test_social_reply')
        or notice.config_id::text <> current_setting('cpi.test_social_config') or notice.config_title <> 'Social fixture' then
        raise exception 'Reply should take precedence over a mention and link to its config: %', notice;
    end if;
    perform public.cpi_read_notifications(current_setting('cpi.test_social_follow_notice')::uuid);
    if public.cpi_unread_notification_count() <> 1 then
        raise exception 'Reading another account''s notification altered current inbox';
    end if;
    perform public.cpi_read_notifications(notice.id);
    if public.cpi_unread_notification_count() <> 0
        or not exists (select 1 from public.cpi_find_notifications(null, null) where read_at is not null) then
        raise exception 'Reading a notification did not persist its read state';
    end if;
end;
$$;

select set_config('request.jwt.claim.sub', '10000000-0000-4000-8000-000000000003', true);
do $$
declare
    newest record;
begin
    select * into newest from public.cpi_find_notifications(null, null) limit 1;
    if public.cpi_unread_notification_count() <> 2
        or (select count(*) from public.cpi_find_notifications(newest.created_at, newest.id) where kind = 'mention') <> 1 then
        raise exception 'Mention recipients, notification deduplication or cursor are wrong';
    end if;
    perform public.cpi_read_notifications(null);
    if public.cpi_unread_notification_count() <> 0 then
        raise exception 'Mark all read did not persist';
    end if;
end;
$$;
select public.cpi_set_profile_name('test_soc_renamed');

select set_config('request.jwt.claim.sub', '10000000-0000-4000-8000-000000000004', true);
do $$
begin
    if public.cpi_unread_notification_count() <> 0 then
        raise exception 'Email-like or escaped mentions should not create notifications';
    end if;
end;
$$;
select public.cpi_set_profile_name('test_soc_mentioned');

reset role;
insert into cpi_community.config_comments (config_id, author_id, body, mentions, created_at)
select current_setting('cpi.test_social_other_config')::uuid,
    '10000000-0000-4000-8000-000000000004', 'Page fixture ' || fixture_no, '{}'::jsonb, now() - interval '1 day'
from generate_series(1, 25) fixture_no;

set local role anon;
select set_config('request.jwt.claim.sub', '', true);
do $$
declare
    config uuid := current_setting('cpi.test_social_config')::uuid;
    other_config uuid := current_setting('cpi.test_social_other_config')::uuid;
    parent uuid := current_setting('cpi.test_social_parent')::uuid;
    owner_profile uuid := current_setting('cpi.test_social_owner')::uuid;
    mentioned_profile uuid := current_setting('cpi.test_social_mentioned')::uuid;
    cursor_row record;
    reply_row record;
begin
    if has_function_privilege(current_user, 'public.cpi_find_notifications(timestamptz, uuid)', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_read_notifications(uuid)', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_unread_notification_count()', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_set_profile_follow(uuid,boolean)', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_add_config_comment(uuid,uuid,text)', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_remove_config_comment(uuid)', 'EXECUTE') then
        raise exception 'Anonymous caller received a private RPC grant';
    end if;
    if public.cpi_get_public_profile('10000000-0000-4000-8000-000000000001') is not null
        or public.cpi_get_public_profile(owner_profile, 'test_soc_owner') is not null
        or (public.cpi_get_public_profile(null, 'TEST_SOC_OWNER') ->> 'id')::uuid is distinct from owner_profile
        or (public.cpi_get_public_profile(mentioned_profile) ->> 'nickname') is distinct from 'test_soc_renamed' then
        raise exception 'Public profile lookup leaked an auth ID or lost a stable identity';
    end if;
    if (select avatar_key::text from public.cpi_find_mention_profiles('TEST_SOC_RENA'))
        is distinct from current_setting('cpi.test_social_avatar') then
        raise exception 'Mention profile search did not return the avatar';
    end if;
    if (select count(*) from public.cpi_find_profile_configs(owner_profile, null, null, null)) <> 2
        or not exists (select 1 from public.cpi_find_configs_v4('Social fixture', false, false, null, null, null)
            where id = config and author_id = owner_profile and comments = 2 and likes = 1 and not liked) then
        raise exception 'Anonymous catalog/profile list lost counts or disclosed personal reactions';
    end if;
    if (select count(*) from public.cpi_find_config_comments(other_config, null, null)) <> 24 then
        raise exception 'Comment page size is wrong';
    end if;
    select * into strict cursor_row from public.cpi_find_config_comments(other_config, null, null) offset 23;
    if (select count(*) from public.cpi_find_config_comments(other_config, cursor_row.created_at, cursor_row.id)) <> 1 then
        raise exception 'Comment pagination lost rows sharing a timestamp';
    end if;
    if exists (select 1 from public.cpi_find_config_comments(other_config, null, null, parent))
        or not exists (select 1 from public.cpi_find_config_comments(config, null, null, parent)
            where not can_delete and (mentions ->> 'test_soc_mentioned')::uuid = mentioned_profile) then
        raise exception 'Comment focus escaped the config or its mention identity changed';
    end if;
    select * into strict reply_row from public.cpi_find_config_comments(config, null, null,
        current_setting('cpi.test_social_reply')::uuid);
    if reply_row.parent_id <> parent or reply_row.reply_to <> 'test_soc_reader'
        or reply_row.reply_to_id::text <> current_setting('cpi.test_social_reader') then
        raise exception 'Reply targeting was lost';
    end if;
end;
$$;

set local role authenticated;
select set_config('request.jwt.claim.sub', '10000000-0000-4000-8000-000000000002', true);
do $$
declare
    config uuid := current_setting('cpi.test_social_config')::uuid;
    parent uuid := current_setting('cpi.test_social_parent')::uuid;
begin
    begin
        perform 1 from cpi_community.notifications;
        raise exception 'Private notification table was exposed';
    exception when insufficient_privilege then null;
    end;
    if not public.cpi_remove_config_comment(parent) or public.cpi_remove_config_comment(parent) then
        raise exception 'Author deletion was not applied exactly once';
    end if;
    if not exists (select 1 from public.cpi_find_config_comments(config, null, null)
        where id = parent and body is null and mentions = '{}'::jsonb and not can_delete)
        or (select comments from public.cpi_get_catalog_entry(config)) <> 1 then
        raise exception 'Deletion failed to redact the body or keep the reply thread';
    end if;
    begin
        perform public.cpi_add_config_comment(config, parent, 'Reply to removed comment');
        raise exception 'A reply to a removed comment was accepted';
    exception when sqlstate 'PT404' then null;
    end;
end;
$$;

select set_config('request.jwt.claim.sub', '10000000-0000-4000-8000-000000000001', true);
do $$
begin
    if public.cpi_unread_notification_count() <> 1
        or exists (select 1 from public.cpi_find_notifications(null, null) where kind = 'comment') then
        raise exception 'Deleting a comment retained its notification or changed another owner''s read state';
    end if;
    if not public.cpi_remove_config(current_setting('cpi.test_social_config')::uuid) then
        raise exception 'Could not remove the test config';
    end if;
end;
$$;

select set_config('request.jwt.claim.sub', '10000000-0000-4000-8000-000000000002', true);
do $$
begin
    if exists (select 1 from public.cpi_find_notifications(null, null))
        or exists (select 1 from public.cpi_get_catalog_entry(current_setting('cpi.test_social_config')::uuid)) then
        raise exception 'Config deletion left stale comment notifications or catalog entries';
    end if;
end;
$$;

rollback;
