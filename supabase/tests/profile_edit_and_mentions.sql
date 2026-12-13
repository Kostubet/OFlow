begin;

insert into auth.users (id, email) values
    ('81000000-0000-4000-8000-000000000001', 'edit-owner@example.test'),
    ('81000000-0000-4000-8000-000000000002', 'edit-mutual@example.test'),
    ('81000000-0000-4000-8000-000000000003', 'edit-outgoing@example.test'),
    ('81000000-0000-4000-8000-000000000004', 'edit-incoming@example.test');

set local role authenticated;
select set_config('request.jwt.claim.sub', '81000000-0000-4000-8000-000000000001', true);
select public.cpi_save_profile('Edit_Owner', 'First bio', false, null);

do $$
begin
    begin
        perform public.cpi_save_profile('Edit_Owner_new', repeat('a', 281), false, null);
        raise exception 'An overlong bio was stored';
    exception when invalid_parameter_value then null;
    end;
    begin
        perform public.cpi_save_profile('Edit_Owner_new', 'New bio', true, 'not a JPEG');
        raise exception 'An invalid avatar was stored';
    exception when invalid_parameter_value then null;
    end;
    if public.cpi_get_own_profile() ->> 'nickname' <> 'Edit_Owner'
        or public.cpi_get_own_profile() ->> 'bio' <> 'First bio' then
        raise exception 'A rejected update changed a different profile field';
    end if;
end;
$$;

select set_config('request.jwt.claim.sub', '81000000-0000-4000-8000-000000000002', true);
select public.cpi_set_profile_name('Edit_Z_Mutual');
select public.cpi_set_profile_follow((public.cpi_get_public_profile(null, 'Edit_Owner')->>'id')::uuid, true);

select set_config('request.jwt.claim.sub', '81000000-0000-4000-8000-000000000003', true);
select public.cpi_set_profile_name('Edit_A_Outgoing');

select set_config('request.jwt.claim.sub', '81000000-0000-4000-8000-000000000004', true);
select public.cpi_set_profile_name('Edit_B_Incoming');
select public.cpi_set_profile_follow((public.cpi_get_public_profile(null, 'Edit_Owner')->>'id')::uuid, true);

select set_config('request.jwt.claim.sub', '81000000-0000-4000-8000-000000000001', true);
select public.cpi_set_profile_follow((public.cpi_get_public_profile(null, 'Edit_Z_Mutual')->>'id')::uuid, true);
select public.cpi_set_profile_follow((public.cpi_get_public_profile(null, 'Edit_A_Outgoing')->>'id')::uuid, true);

do $$
declare
    saved jsonb;
begin
    if (select array_agg(nickname) from public.cpi_find_comment_mentions('')) is distinct from array['Edit_Z_Mutual'] then
        raise exception 'Typing @ alone included someone without mutual follows';
    end if;
    if (select nickname from public.cpi_find_comment_mentions('edit_') limit 1) <> 'Edit_Z_Mutual'
        or not exists (select 1 from public.cpi_find_comment_mentions('Edit_B') where nickname = 'Edit_B_Incoming')
        or (select count(*) from public.cpi_find_comment_mentions('Edit_Z')) <> 1
        or exists (select 1 from public.cpi_find_comment_mentions('%')) then
        raise exception 'Mention ranking, deduplication, or prefix search failed';
    end if;
    begin
        perform public.cpi_save_profile('Edit_Z_Mutual', 'Invalid rename', true, null);
        raise exception 'An existing nickname was accepted';
    exception when unique_violation then null;
    end;
    saved := public.cpi_save_profile('Edit_Owner2', ' Updated bio ', true, null);
    if saved ->> 'bio' is distinct from 'Updated bio' or saved ->> 'nickname' is distinct from 'Edit_Owner2'
        or public.cpi_get_own_profile() ->> 'nickname' is distinct from 'Edit_Owner2' then
        raise exception 'The combined update did not persist: %', saved;
    end if;
    perform public.cpi_set_profile_follow((public.cpi_get_public_profile(null, 'Edit_Z_Mutual')->>'id')::uuid, false);
    if exists (select 1 from public.cpi_find_comment_mentions('')) then
        raise exception 'A revoked mutual follow still showed up';
    end if;
end;
$$;

set local role anon;
do $$
begin
    if has_function_privilege(current_user, 'public.cpi_find_comment_mentions(text)', 'EXECUTE')
        or has_function_privilege(current_user, 'public.cpi_save_profile(text,text,boolean,text)', 'EXECUTE') then
        raise exception 'An anonymous caller can reach private profile operations';
    end if;
end;
$$;

rollback;
