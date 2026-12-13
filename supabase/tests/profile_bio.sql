-- Run with the other catalog checks against an isolated development database.
begin;
insert into auth.users (id, email) values
    ('50000000-0000-4000-8000-000000000001', 'bio-author@example.test'),
    ('50000000-0000-4000-8000-000000000002', 'bio-reader@example.test');
set local role authenticated;
select set_config('request.jwt.claim.sub', '50000000-0000-4000-8000-000000000001', true);
select public.cpi_set_profile_name('test_bio_author');
select public.cpi_set_profile_bio(E'  First line\nSecond line  ');
do $$
begin
    if public.cpi_get_own_profile() ->> 'bio' is distinct from E'First line\nSecond line' then
        raise exception 'Missing or malformed own bio';
    end if;
    begin
        perform public.cpi_set_profile_bio(repeat('b', 281));
        raise exception 'Overlong bio accepted';
    exception when invalid_parameter_value then null;
    end;
end;
$$;
select set_config('request.jwt.claim.sub', '50000000-0000-4000-8000-000000000002', true);
select public.cpi_set_profile_name('test_bio_reader');
select public.cpi_set_profile_bio('Other');
set local role anon;
select set_config('request.jwt.claim.sub', '', true);
do $$
begin
    if public.cpi_get_public_profile(null, 'test_bio_author') ->> 'bio' is distinct from E'First line\nSecond line' then
        raise exception 'The public bio changed after another user edited their profile';
    end if;
    begin
        perform public.cpi_set_profile_bio('Unauthenticated');
        raise exception 'Anonymous bio update';
    exception when insufficient_privilege then null;
    end;
end;
$$;
set local role authenticated;
select set_config('request.jwt.claim.sub', '50000000-0000-4000-8000-000000000001', true);
select public.cpi_set_profile_bio(E' \n\t ');
do $$
begin
    if public.cpi_get_public_profile(null, 'test_bio_author') ->> 'bio' is not null then
        raise exception 'Bio was not cleared';
    end if;
end;
$$;
rollback;
