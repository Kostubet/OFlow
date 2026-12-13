begin;

insert into auth.users (id, email) values
    ('60000000-0000-4000-8000-000000000001', 'like-owner@example.test'),
    ('60000000-0000-4000-8000-000000000002', 'like-reader@example.test');

set local role authenticated;
select set_config('request.jwt.claim.sub', '60000000-0000-4000-8000-000000000001', true);
select public.cpi_set_profile_name('test_like_author');
select set_config('cpi.like.config', public.cpi_publish_config('Comment reactions', '',
    '{"format":"cherrypick-icons-settings","version":1,"settings":{"color_mode":0}}')::text, true);
select set_config('cpi.like.root', public.cpi_add_config_comment(
    current_setting('cpi.like.config')::uuid, null, 'Original comment')::text, true);
select set_config('cpi.like.newer', public.cpi_add_config_comment(
    current_setting('cpi.like.config')::uuid, null, 'New comment')::text, true);
select set_config('cpi.like.reply', public.cpi_add_config_comment(
    current_setting('cpi.like.config')::uuid, current_setting('cpi.like.root')::uuid, 'Reply')::text, true);
select set_config('cpi.like.other_config', public.cpi_publish_config('Different config', '',
    '{"format":"cherrypick-icons-settings","version":1,"settings":{"color_mode":0}}')::text, true);

reset role;
update cpi_community.config_comments set created_at = created_at + interval '1 second'
    where id = current_setting('cpi.like.newer')::uuid;

set local role authenticated;
select set_config('request.jwt.claim.sub', '60000000-0000-4000-8000-000000000002', true);
select public.cpi_set_profile_name('test_like_reader');
do $$
declare
    config_id uuid := current_setting('cpi.like.config')::uuid;
    root_id uuid := current_setting('cpi.like.root')::uuid;
    newer_id uuid := current_setting('cpi.like.newer')::uuid;
    reply_id uuid := current_setting('cpi.like.reply')::uuid;
    reaction record;
    top_root record;
begin
    select * into strict reaction from public.cpi_set_config_comment_like(config_id, root_id, true);
    if reaction.likes <> 1 or reaction.liked is distinct from true then
        raise exception 'Initial like failed: %', reaction;
    end if;
    select * into strict reaction from public.cpi_set_config_comment_like(config_id, root_id, true);
    if reaction.likes <> 1 then raise exception 'Idempotent like increased count'; end if;
    perform public.cpi_set_config_comment_like(config_id, reply_id, true);
    begin
        perform public.cpi_set_config_comment_like(current_setting('cpi.like.other_config')::uuid, root_id, true);
        raise exception 'Liked a comment in the wrong config';
    exception when sqlstate 'PT404' then null;
    end;
    select * into strict top_root from public.cpi_find_config_comment_threads_v2(
        config_id, null, null, null, true, null) limit 1;
    if top_root.id <> root_id or top_root.likes <> 1 or not top_root.liked or top_root.reply_count <> 1 then
        raise exception 'Popular order or reaction state failed: %', top_root;
    end if;
    if (select id from public.cpi_find_config_comment_threads_v2(
        config_id, top_root.created_at, top_root.id, null, true, top_root.likes) limit 1) <> newer_id then
        raise exception 'Popularity cursor failed';
    end if;
    if (select id from public.cpi_find_config_comment_threads_v2(
        config_id, null, null, null, false, null) limit 1) <> newer_id then
        raise exception 'Recent order failed';
    end if;
    if (select id from public.cpi_find_config_comment_threads_v2(
        config_id, null, null, reply_id, true, null)) <> root_id then
        raise exception 'Focus no longer opens the right thread';
    end if;
    select * into strict reaction from public.cpi_find_config_comment_replies_v2(config_id, root_id, null, null, null);
    if reaction.id <> reply_id or reaction.likes <> 1 or not reaction.liked then
        raise exception 'Reply did not return its reactions: %', reaction;
    end if;
    select * into strict reaction from public.cpi_set_config_comment_like(config_id, reply_id, false);
    if reaction.likes <> 0 or reaction.liked then raise exception 'Unlike failed'; end if;
end;
$$;

set local role anon;
select set_config('request.jwt.claim.sub', '', true);
do $$
declare
    reaction record;
begin
    select * into strict reaction from public.cpi_find_config_comment_threads_v2(
        current_setting('cpi.like.config')::uuid, null, null, null, true, null) limit 1;
    if reaction.likes <> 1 or reaction.liked or reaction.can_delete then
        raise exception 'Guest reaction view failed';
    end if;
    if has_function_privilege('anon', 'public.cpi_set_config_comment_like(uuid,uuid,boolean)', 'EXECUTE')
        or has_schema_privilege('authenticated', 'cpi_community', 'USAGE') then
        raise exception 'Private actor identities or writes were granted';
    end if;
end;
$$;

set local role authenticated;
select set_config('request.jwt.claim.sub', '60000000-0000-4000-8000-000000000001', true);
select public.cpi_remove_config_comment(current_setting('cpi.like.root')::uuid);
do $$
declare
    reaction record;
begin
    select * into strict reaction from public.cpi_find_config_comment_threads_v2(
        current_setting('cpi.like.config')::uuid, null, null, current_setting('cpi.like.root')::uuid, false, null);
    if reaction.body is not null or reaction.likes <> 0 or reaction.liked or reaction.reply_count <> 1 then
        raise exception 'Deleted parent did not remain as a neutral placeholder';
    end if;
    begin
        perform public.cpi_set_config_comment_like(
            current_setting('cpi.like.config')::uuid, current_setting('cpi.like.root')::uuid, true);
        raise exception 'Liked a deleted comment';
    exception when sqlstate 'PT404' then null;
    end;
end;
$$;
rollback;
