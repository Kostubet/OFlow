-- Run against an isolated development database with all catalog migrations applied.
begin;

insert into auth.users (id, email) values
    ('20000000-0000-4000-8000-000000000001', 'stats-owner@example.test'),
    ('20000000-0000-4000-8000-000000000002', 'stats-follower@example.test'),
    ('20000000-0000-4000-8000-000000000003', 'stats-following@example.test');

set local role authenticated;
select set_config('request.jwt.claim.sub', '20000000-0000-4000-8000-000000000001', true);
select public.cpi_set_profile_name('test_stats_owner');
select set_config('cpi.test_stats_owner', public.cpi_get_own_profile() ->> 'id', true);
select set_config('cpi.test_stats_config', public.cpi_publish_config('Profile stats first fixture', '',
    '{"format":"cherrypick-icons-settings","version":1,"settings":{"color_mode":0}}')::text, true);
select set_config('cpi.test_stats_second_config', public.cpi_publish_config('Profile stats second fixture', '',
    '{"format":"cherrypick-icons-settings","version":1,"settings":{"color_mode":0}}')::text, true);
select public.cpi_set_config_reaction(current_setting('cpi.test_stats_config')::uuid, 'like', true);

select set_config('request.jwt.claim.sub', '20000000-0000-4000-8000-000000000002', true);
select public.cpi_set_profile_name('Test_Stats_Follower');
select set_config('cpi.test_stats_follower', public.cpi_get_own_profile() ->> 'id', true);
select set_config('cpi.test_stats_avatar', public.cpi_set_profile_avatar('/9j/2Q==')::text, true);
select public.cpi_set_profile_follow(current_setting('cpi.test_stats_owner')::uuid, true);
select public.cpi_set_config_reaction(current_setting('cpi.test_stats_config')::uuid, 'like', true);
select public.cpi_set_config_reaction(current_setting('cpi.test_stats_config')::uuid, 'like', true);
select public.cpi_set_config_reaction(current_setting('cpi.test_stats_config')::uuid, 'favorite', true);
select public.cpi_set_config_reaction(current_setting('cpi.test_stats_second_config')::uuid, 'like', true);

select set_config('request.jwt.claim.sub', '20000000-0000-4000-8000-000000000003', true);
select public.cpi_set_profile_name('test_stats_following');
select set_config('cpi.test_stats_following', public.cpi_get_own_profile() ->> 'id', true);
select public.cpi_set_config_reaction(current_setting('cpi.test_stats_config')::uuid, 'favorite', true);

select set_config('request.jwt.claim.sub', '20000000-0000-4000-8000-000000000001', true);
select public.cpi_set_profile_follow(current_setting('cpi.test_stats_following')::uuid, true);

-- Give the owner 26 followers so the page boundary is exercised independently of RPC rate limits.
reset role;
with fixtures as (
    insert into auth.users (id, email)
    select gen_random_uuid(), 'stats-page-' || item || '@example.test'
    from (select lpad(n::text, 2, '0') as item from generate_series(1, 25) n) numbered
    returning id, email
), profiles as (
    insert into cpi_community.profiles (user_id, nickname)
    select id, 'test_stats_page_' || substring(email from 12 for 2)
    from fixtures
    returning user_id
)
insert into cpi_community.profile_follows (follower_id, followed_id)
select user_id, '20000000-0000-4000-8000-000000000001' from profiles;

set local role anon;
select set_config('request.jwt.claim.sub', '', true);
do $$
declare
    owner_profile uuid := current_setting('cpi.test_stats_owner')::uuid;
    follower_profile uuid := current_setting('cpi.test_stats_follower')::uuid;
    following_profile uuid := current_setting('cpi.test_stats_following')::uuid;
    stats jsonb := public.cpi_get_public_profile(owner_profile);
    follower record;
    following record;
    cursor_row record;
    first_page text[];
    second_page text[];
begin
    if stats is null or (stats ->> 'received_likes')::int is distinct from 2
        or (stats ->> 'config_count')::int is distinct from 2
        or (stats ->> 'followers')::int is distinct from 26
        or (stats ->> 'following_count')::int is distinct from 1 then
        raise exception 'Profile counts lost received likes or included favorites/self-likes: %', stats;
    end if;
    if (stats - array['id', 'nickname', 'avatar_key', 'bio', 'is_dev', 'viewer_is_dev', 'badge_kind', 'badge_key',
        'prefix', 'prefix_color', 'is_self', 'following', 'followed_by', 'followers', 'following_count', 'config_count',
        'received_likes']) <> '{}'::jsonb
        or (stats ->> 'is_self')::boolean is distinct from false
        or (stats ->> 'following')::boolean is distinct from false
        or (stats ->> 'followed_by')::boolean is distinct from false
        or (public.cpi_get_public_profile(follower_profile) ->> 'received_likes')::int is distinct from 0 then
        raise exception 'Profile stats exposed fields or personalized state to an anonymous caller: %', stats;
    end if;

    select * into strict following from public.cpi_find_profile_connections(owner_profile, true, null, null);
    select * into strict follower from public.cpi_find_profile_connections(owner_profile, false, null, null)
        where id = follower_profile;
    if following.id is distinct from following_profile or following.nickname <> 'test_stats_following'
        or follower.nickname <> 'Test_Stats_Follower'
        or follower.avatar_key::text is distinct from current_setting('cpi.test_stats_avatar')
        or (to_jsonb(follower) - array['id', 'nickname', 'avatar_key']) <> '{}'::jsonb
        or exists (select 1 from public.cpi_find_profile_connections(owner_profile, false, null, null)
            where id = following_profile)
        or exists (select 1 from public.cpi_find_profile_connections(
            '20000000-0000-4000-8000-000000000001', false, null, null)) then
        raise exception 'Connection direction or public profile projection is wrong';
    end if;

    select array_agg(nickname order by ordinal) into first_page
    from public.cpi_find_profile_connections(owner_profile, false, null, null) with ordinality
        as listed(id, nickname, avatar_key, ordinal);
    select * into strict cursor_row
    from public.cpi_find_profile_connections(owner_profile, false, null, null) offset 23;
    select array_agg(nickname order by ordinal) into second_page
    from public.cpi_find_profile_connections(owner_profile, false, upper(cursor_row.nickname), cursor_row.id)
        with ordinality as listed(id, nickname, avatar_key, ordinal);
    if cardinality(first_page) is distinct from 24
        or first_page[1] <> 'Test_Stats_Follower' or first_page[24] <> 'test_stats_page_23'
        or second_page is distinct from array['test_stats_page_24', 'test_stats_page_25'] then
        raise exception 'Connection pagination lost, repeated, or reordered profiles: % / %', first_page, second_page;
    end if;
end;
$$;

set local role authenticated;
select set_config('request.jwt.claim.sub', '20000000-0000-4000-8000-000000000002', true);
select public.cpi_set_config_reaction(current_setting('cpi.test_stats_config')::uuid, 'like', false);
do $$
declare
    owner_profile uuid := current_setting('cpi.test_stats_owner')::uuid;
    stats jsonb := public.cpi_set_profile_follow(owner_profile, false);
begin
    if (stats ->> 'received_likes')::int is distinct from 1
        or (stats ->> 'followers')::int is distinct from 25
        or exists (select 1 from public.cpi_find_profile_connections(owner_profile, false, null, null)
            where id = current_setting('cpi.test_stats_follower')::uuid) then
        raise exception 'Removing a like or follow left stale profile counts/lists: %', stats;
    end if;
end;
$$;

rollback;
