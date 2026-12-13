-- Run against an isolated development database with all catalog migrations applied.
begin;

insert into auth.users (id, email) values
    ('70000000-0000-4000-8000-000000000001', 'roles-root@example.test'),
    ('70000000-0000-4000-8000-000000000002', 'roles-delegate@example.test'),
    ('70000000-0000-4000-8000-000000000003', 'roles-author@example.test');
insert into auth.identities (provider, provider_id, user_id, identity_data) values
    ('github', '336900904', '70000000-0000-4000-8000-000000000001', '{"sub":"336900904"}'),
    ('google', '336900904', '70000000-0000-4000-8000-000000000002', '{"sub":"336900904"}');

set local role authenticated;
select set_config('request.jwt.claim.sub', '70000000-0000-4000-8000-000000000001', true);
select public.cpi_set_profile_name('test_roles_root');
select set_config('cpi.roles_root', public.cpi_get_own_profile() ->> 'id', true);

select set_config('request.jwt.claim.sub', '70000000-0000-4000-8000-000000000003', true);
select public.cpi_set_profile_name('test_roles_author');
select set_config('cpi.roles_author', public.cpi_get_own_profile() ->> 'id', true);
select set_config('cpi.roles_config', public.cpi_publish_config('Delegated config fixture', '',
    '{"format":"cherrypick-icons-settings","version":1,"settings":{"color_mode":0}}')::text, true);
select set_config('cpi.roles_second_config', public.cpi_publish_config('Delegated comment fixture', '',
    '{"format":"cherrypick-icons-settings","version":1,"settings":{"color_mode":0}}')::text, true);
select set_config('cpi.roles_comment', public.cpi_add_config_comment(current_setting('cpi.roles_second_config')::uuid,
    null, 'Delegated comment')::text, true);
select set_config('cpi.roles_second_comment', public.cpi_add_config_comment(current_setting('cpi.roles_second_config')::uuid,
    null, 'Second delegated comment')::text, true);

select set_config('request.jwt.claim.sub', '70000000-0000-4000-8000-000000000002', true);
select public.cpi_set_profile_name('Kostubet');
select set_config('cpi.roles_delegate', public.cpi_get_own_profile() ->> 'id', true);
do $$
begin
    if public.cpi_get_catalog_permissions() is distinct from
        '{"developer":false,"moderate_configs":false,"moderate_comments":false}'::jsonb then
        raise exception 'Matching an external ID on another provider or the developer nickname granted permissions';
    end if;
end;
$$;

select set_config('request.jwt.claim.sub', '70000000-0000-4000-8000-000000000001', true);
select public.cpi_set_profile_admin_permissions(current_setting('cpi.roles_delegate')::uuid, true, false);
do $$
declare
    root_id uuid := current_setting('cpi.roles_root')::uuid;
    delegate_id uuid := current_setting('cpi.roles_delegate')::uuid;
    state jsonb := public.cpi_get_profile_administration(delegate_id);
begin
    if public.cpi_get_catalog_permissions() is distinct from
        '{"developer":true,"moderate_configs":true,"moderate_comments":true}'::jsonb
        or (state ->> 'moderate_configs')::boolean is distinct from true
        or (state ->> 'moderate_comments')::boolean is distinct from false
        or (public.cpi_get_public_profile(delegate_id) ->> 'viewer_is_dev')::boolean is distinct from true then
        raise exception 'Trusted GitHub account did not receive developer access and delegation controls';
    end if;
    begin
        perform public.cpi_set_profile_admin_permissions(root_id, false, false);
        raise exception 'The developer account roles were mutable';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.cpi_set_profile_verification(root_id, 'standard', null);
        raise exception 'The developer account badge was mutable';
    exception when insufficient_privilege then null;
    end;
end;
$$;

select set_config('request.jwt.claim.sub', '70000000-0000-4000-8000-000000000002', true);
do $$
declare
    author_id uuid := current_setting('cpi.roles_author')::uuid;
    other_config uuid := current_setting('cpi.roles_second_config')::uuid;
begin
    if public.cpi_get_catalog_permissions() is distinct from
        '{"developer":false,"moderate_configs":true,"moderate_comments":false}'::jsonb then
        raise exception 'Granting config moderation also granted unrelated rights';
    end if;
    if public.cpi_moderate_catalog_config(current_setting('cpi.roles_config')::uuid, 'Delegated config moderation')
        is distinct from true then
        raise exception 'Config moderation did not honor its delegated permission';
    end if;
    begin
        perform public.cpi_moderate_config_comment(other_config, current_setting('cpi.roles_comment')::uuid, 'Missing role');
        raise exception 'Config permission also let the delegate remove comments';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.cpi_set_config_pin(other_config, true);
        raise exception 'Config permission gave a delegate the developer pin control';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.cpi_get_profile_administration(author_id);
        raise exception 'Delegate could inspect another profile private administration state';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.cpi_set_profile_admin_permissions(author_id, true, true);
        raise exception 'Delegate could grant another user permissions';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.cpi_set_profile_verification(author_id, 'standard', null);
        raise exception 'Delegate could verify another profile';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.cpi_set_profile_prefix(author_id, 'Managed', 0);
        raise exception 'Delegate could tag another profile';
    exception when insufficient_privilege then null;
    end;
end;
$$;

select set_config('request.jwt.claim.sub', '70000000-0000-4000-8000-000000000001', true);
select public.cpi_set_profile_admin_permissions(current_setting('cpi.roles_delegate')::uuid, false, true);
select set_config('request.jwt.claim.sub', '70000000-0000-4000-8000-000000000002', true);
do $$
declare
    other_config uuid := current_setting('cpi.roles_second_config')::uuid;
begin
    if public.cpi_get_catalog_permissions() is distinct from
        '{"developer":false,"moderate_configs":false,"moderate_comments":true}'::jsonb then
        raise exception 'Config revocation and comment grant were not applied independently';
    end if;
    begin
        perform public.cpi_moderate_catalog_config(other_config, 'Revoked role');
        raise exception 'Config moderation continued to work after revocation';
    exception when insufficient_privilege then null;
    end;
    if public.cpi_moderate_config_comment(other_config, current_setting('cpi.roles_comment')::uuid,
        'Delegated comment moderation') is distinct from true then
        raise exception 'Comment moderation did not honor its delegated permission';
    end if;
end;
$$;

select set_config('request.jwt.claim.sub', '70000000-0000-4000-8000-000000000001', true);
select public.cpi_set_profile_admin_permissions(current_setting('cpi.roles_delegate')::uuid, false, false);
select public.cpi_set_profile_verification(current_setting('cpi.roles_author')::uuid, 'standard', null);
select public.cpi_set_profile_prefix(current_setting('cpi.roles_delegate')::uuid, '  Moderator  ', 16777215);
select public.cpi_set_profile_verification(current_setting('cpi.roles_delegate')::uuid, 'custom',
    'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aS40AAAAASUVORK5CYII=');
select set_config('cpi.roles_badge', public.cpi_get_public_profile(current_setting('cpi.roles_delegate')::uuid) ->> 'badge_key', true);
do $$
declare
    delegate_id uuid := current_setting('cpi.roles_delegate')::uuid;
    bad_badge text;
begin
    for bad_badge in select unnest(array[null::text, 'YWJjZA==', repeat('a', 43693)]) loop
        begin
            perform public.cpi_set_profile_verification(delegate_id, 'custom', bad_badge);
            raise exception 'A missing, non-PNG, or oversized image was accepted as a custom badge';
        exception when invalid_parameter_value or check_violation then null;
        end;
    end loop;
    begin
        perform public.cpi_set_profile_prefix(delegate_id, repeat('x', 21), 0);
        raise exception 'A prefix longer than 20 characters was accepted';
    exception when invalid_parameter_value then null;
    end;
    begin
        perform public.cpi_set_profile_prefix(delegate_id, E'invalid\nname', 0);
        raise exception 'A prefix with control characters was accepted';
    exception when invalid_parameter_value then null;
    end;
    begin
        perform public.cpi_set_profile_prefix(delegate_id, 'Invalid color', 16777216);
        raise exception 'An out-of-range color was accepted';
    exception when invalid_parameter_value then null;
    end;
    begin
        perform public.cpi_set_profile_prefix(delegate_id, 'Missing color', null);
        raise exception 'A tag without a color was accepted';
    exception when invalid_parameter_value then null;
    end;
end;
$$;

select set_config('request.jwt.claim.sub', '70000000-0000-4000-8000-000000000002', true);
do $$
begin
    begin
        perform public.cpi_moderate_config_comment(current_setting('cpi.roles_second_config')::uuid,
            current_setting('cpi.roles_second_comment')::uuid, 'Revoked role');
        raise exception 'Comment moderation continued to work after revocation';
    exception when insufficient_privilege then null;
    end;
end;
$$;

set local role anon;
select set_config('request.jwt.claim.sub', '', true);
do $$
declare
    delegate_id uuid := current_setting('cpi.roles_delegate')::uuid;
    root_id uuid := current_setting('cpi.roles_root')::uuid;
    author_id uuid := current_setting('cpi.roles_author')::uuid;
    picture uuid := current_setting('cpi.roles_badge')::uuid;
    delegate jsonb := public.cpi_get_public_profile(delegate_id);
    root jsonb := public.cpi_get_public_profile(root_id);
    author jsonb := public.cpi_get_public_profile(author_id);
    label record;
begin
    if (root ->> 'is_dev')::boolean is distinct from true
        or (delegate ->> 'is_dev')::boolean is distinct from false
        or (root ->> 'viewer_is_dev')::boolean is distinct from false
        or (delegate ->> 'viewer_is_dev')::boolean is distinct from false
        or (delegate ->> 'badge_kind') is distinct from 'custom'
        or (author ->> 'badge_kind') is distinct from 'standard' or (author ->> 'badge_key') is not null
        or (delegate ->> 'prefix') is distinct from 'Moderator' or (delegate ->> 'prefix_color')::int <> 16777215
        or delegate ?| array['user_id', 'email', 'moderate_configs', 'moderate_comments', 'badge_png']
        or public.cpi_get_public_profile('70000000-0000-4000-8000-000000000002') is not null then
        raise exception 'Public profile omitted display fields or exposed administration data: %', delegate;
    end if;
    if public.cpi_get_profile_badge(picture) is distinct from
        'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aS40AAAAASUVORK5CYII=' then
        raise exception 'The custom PNG could not be fetched through its opaque public key';
    end if;
    select * into strict label from public.cpi_get_profile_labels(array[delegate_id, author_id, delegate_id]);
    if label.id <> delegate_id or label.prefix <> 'Moderator' or label.prefix_color <> 16777215
        or (to_jsonb(label) - array['id', 'prefix', 'prefix_color']) <> '{}'::jsonb
        or exists (select 1 from public.cpi_get_profile_labels(array_fill(delegate_id, array[25]))) then
        raise exception 'The public label batch leaked fields, returned duplicates, or ignored its limit';
    end if;
    if has_function_privilege(current_user, 'public.cpi_get_catalog_permissions()', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_get_profile_administration(uuid)', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_set_profile_admin_permissions(uuid,boolean,boolean)', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_set_profile_verification(uuid,text,text)', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_set_profile_prefix(uuid,text,integer)', 'EXECUTE') then
        raise exception 'Anonymous clients received an administration grant';
    end if;
end;
$$;

set local role authenticated;
select set_config('request.jwt.claim.sub', '70000000-0000-4000-8000-000000000001', true);
select public.cpi_set_profile_prefix(current_setting('cpi.roles_delegate')::uuid, null, null);
select public.cpi_set_profile_verification(current_setting('cpi.roles_delegate')::uuid, null, null);
do $$
declare
    delegate_id uuid := current_setting('cpi.roles_delegate')::uuid;
    profile jsonb := public.cpi_get_public_profile(delegate_id);
begin
    if (profile ->> 'badge_kind') is not null or (profile ->> 'prefix') is not null
        or public.cpi_get_profile_badge(current_setting('cpi.roles_badge')::uuid) is not null
        or exists (select 1 from public.cpi_get_profile_labels(array[delegate_id])) then
        raise exception 'Clearing the badge or tag left its old public data reachable';
    end if;
end;
$$;

rollback;
