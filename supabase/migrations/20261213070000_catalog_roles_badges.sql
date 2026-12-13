begin;

create table cpi_community.profile_administration (
    user_id uuid primary key references cpi_community.profiles(user_id) on delete cascade,
    moderate_configs boolean not null default false,
    moderate_comments boolean not null default false,
    badge_kind text check (badge_kind in ('standard', 'custom')),
    badge_key uuid unique,
    badge_png bytea,
    prefix text check (char_length(prefix) between 1 and 20),
    prefix_color integer check (prefix_color between 0 and 16777215),
    check ((prefix is null) = (prefix_color is null)),
    check ((badge_kind is not distinct from 'custom') = (badge_key is not null and badge_png is not null)),
    check ((badge_key is null) = (badge_png is null)),
    check (badge_png is null or (
        octet_length(badge_png) between 45 and 32768
        and substring(badge_png, 1, 8) = decode('89504e470d0a1a0a', 'hex')
        and substring(badge_png, 9, 8) = decode('0000000d49484452', 'hex')
        and substring(badge_png, 17, 3) = decode('000000', 'hex')
        and substring(badge_png, 21, 3) = decode('000000', 'hex')
        and get_byte(badge_png, 19) between 1 and 72
        and get_byte(badge_png, 23) between 1 and 72
        and substring(badge_png, octet_length(badge_png) - 7) = decode('49454e44ae426082', 'hex')
    ))
);
alter table cpi_community.profile_administration enable row level security;
revoke all on cpi_community.profile_administration from public, anon, authenticated;

create function cpi_community.is_catalog_developer(account uuid)
returns boolean language sql stable set search_path = ''
as $$
    select exists (
        select 1 from auth.identities i where i.user_id = account
          and i.provider = 'github' and i.provider_id = '336900904'
    );
$$;

create or replace function public.cpi_can_pin_configs()
returns boolean language sql stable security definer set search_path = ''
as $$
    select cpi_community.is_catalog_developer((select auth.uid()));
$$;

create or replace function cpi_community.can_moderate_catalog(action text)
returns boolean language sql stable set search_path = ''
as $$
    select action in ('config', 'comment') and (
        public.cpi_can_pin_configs()
        or exists (select 1 from cpi_community.profile_administration p
            where p.user_id = (select auth.uid())
              and case action when 'config' then p.moderate_configs else p.moderate_comments end)
    );
$$;

create function public.cpi_get_catalog_permissions()
returns jsonb language sql stable security definer set search_path = ''
as $$
    select jsonb_build_object(
        'developer', public.cpi_can_pin_configs(),
        'moderate_configs', cpi_community.can_moderate_catalog('config'),
        'moderate_comments', cpi_community.can_moderate_catalog('comment')
    );
$$;

create function cpi_community.managed_catalog_account(profile_id uuid)
returns uuid language plpgsql stable set search_path = ''
as $$
declare
    target uuid;
begin
    if not public.cpi_can_pin_configs() then
        raise exception using errcode = '42501', message = 'Developer access required';
    end if;
    select p.user_id into target from cpi_community.profiles p where p.public_id = $1;
    if not found then
        raise exception using errcode = 'PT404', message = 'Profile not found';
    end if;
    return target;
end;
$$;

create function public.cpi_get_profile_administration(profile_id uuid)
returns jsonb language sql stable security definer set search_path = ''
as $$
    select jsonb_build_object(
        'moderate_configs', coalesce(a.moderate_configs, false),
        'moderate_comments', coalesce(a.moderate_comments, false),
        'badge_kind', a.badge_kind, 'badge_key', a.badge_key,
        'prefix', a.prefix, 'prefix_color', a.prefix_color)
    from (select cpi_community.managed_catalog_account($1) as user_id) owner
    left join cpi_community.profile_administration a on a.user_id = owner.user_id;
$$;

create function public.cpi_set_profile_admin_permissions(profile_id uuid, moderate_configs boolean, moderate_comments boolean)
returns void language plpgsql security definer set search_path = ''
as $$
declare
    target uuid := cpi_community.managed_catalog_account($1);
begin
    if cpi_community.is_catalog_developer(target) then
        raise exception using errcode = '42501', message = 'Developer permissions are fixed';
    end if;
    insert into cpi_community.profile_administration (user_id, moderate_configs, moderate_comments)
    values (target, $2, $3)
    on conflict (user_id) do update set
        moderate_configs = excluded.moderate_configs, moderate_comments = excluded.moderate_comments;
end;
$$;

create function public.cpi_set_profile_verification(profile_id uuid, badge_kind text, badge_png text)
returns void language plpgsql security definer set search_path = ''
as $$
declare
    target uuid := cpi_community.managed_catalog_account($1);
    png bytea;
    picture_key uuid;
begin
    if cpi_community.is_catalog_developer(target) then
        raise exception using errcode = '42501', message = 'Developer badge is fixed';
    end if;
    if $2 = 'custom' then
        if $3 is null or length($3) > 43692 or $3 !~ '^[A-Za-z0-9+/]+={0,2}$' then
            raise exception using errcode = '22023', message = 'Invalid PNG';
        end if;
        png := decode($3, 'base64');
        picture_key := gen_random_uuid();
    elsif $3 is not null or ($2 is not null and $2 <> 'standard') then
        raise exception using errcode = '22023', message = 'Invalid badge';
    end if;
    insert into cpi_community.profile_administration (user_id, badge_kind, badge_key, badge_png)
    values (target, $2, picture_key, png)
    on conflict (user_id) do update set
        badge_kind = excluded.badge_kind, badge_key = excluded.badge_key, badge_png = excluded.badge_png;
end;
$$;

create function public.cpi_set_profile_prefix(profile_id uuid, prefix text, prefix_color integer)
returns void language plpgsql security definer set search_path = ''
as $$
declare
    target uuid := cpi_community.managed_catalog_account($1);
    cleaned text := nullif(btrim(coalesce($2, '')), '');
begin
    if cleaned is not null and (char_length(cleaned) > 20 or cleaned ~ '[[:cntrl:]]'
        or $3 is null or $3 not between 0 and 16777215) then
        raise exception using errcode = '22023', message = 'Invalid prefix or color';
    end if;
    insert into cpi_community.profile_administration (user_id, prefix, prefix_color)
    values (target, cleaned, case when cleaned is not null then $3 end)
    on conflict (user_id) do update set
        prefix = excluded.prefix, prefix_color = excluded.prefix_color;
end;
$$;

create function public.cpi_get_profile_badge(picture_key uuid)
returns text language sql stable security definer set search_path = ''
as $$
    select replace(encode(a.badge_png, 'base64'), chr(10), '')
    from cpi_community.profile_administration a where a.badge_key = picture_key;
$$;

create function public.cpi_get_profile_labels(profile_ids uuid[])
returns table (id uuid, prefix text, prefix_color integer)
language sql stable security definer set search_path = ''
as $$
    select p.public_id, a.prefix, a.prefix_color
    from cpi_community.profiles p
    join cpi_community.profile_administration a on a.user_id = p.user_id
    where p.public_id = any (profile_ids) and a.prefix is not null
      and cardinality(profile_ids) <= 24;
$$;

create or replace function public.cpi_get_public_profile(profile_id uuid default null, profile_nickname text default null)
returns jsonb
language sql stable security definer set search_path = ''
as $$
    select jsonb_build_object(
        'id', p.public_id,
        'nickname', p.nickname,
        'avatar_key', p.avatar_key,
        'bio', p.bio,
        'is_dev', cpi_community.is_catalog_developer(p.user_id),
        'viewer_is_dev', public.cpi_can_pin_configs(),
        'badge_kind', administration.badge_kind, 'badge_key', administration.badge_key,
        'prefix', administration.prefix, 'prefix_color', administration.prefix_color,
        'is_self', coalesce(p.user_id = (select auth.uid()), false),
        'following', exists (select 1 from cpi_community.profile_follows f
            where f.follower_id = (select auth.uid()) and f.followed_id = p.user_id),
        'followed_by', exists (select 1 from cpi_community.profile_follows f
            where f.follower_id = p.user_id and f.followed_id = (select auth.uid())),
        'followers', (select count(*) from cpi_community.profile_follows f where f.followed_id = p.user_id),
        'following_count', (select count(*) from cpi_community.profile_follows f where f.follower_id = p.user_id),
        'config_count', (select count(*) from cpi_community.configs c where c.author_id = p.user_id),
        'received_likes', (select count(*) from cpi_community.configs c
            join cpi_community.reactions r on r.config_id = c.id and r.kind = 'like'
            where c.author_id = p.user_id and r.user_id <> p.user_id)
    )
    from cpi_community.profiles p
    left join cpi_community.profile_administration administration on administration.user_id = p.user_id
    where (profile_nickname is null and p.public_id = profile_id)
       or (profile_id is null and profile_nickname ~ '^[A-Za-z0-9_]{3,24}$'
           and lower(p.nickname) = lower(profile_nickname));
$$;

revoke all on function cpi_community.is_catalog_developer(uuid), cpi_community.managed_catalog_account(uuid),
    public.cpi_get_catalog_permissions(), public.cpi_get_profile_administration(uuid),
    public.cpi_set_profile_admin_permissions(uuid, boolean, boolean), public.cpi_set_profile_verification(uuid, text, text),
    public.cpi_set_profile_prefix(uuid, text, integer), public.cpi_get_profile_labels(uuid[]), public.cpi_get_profile_badge(uuid)
    from public, anon, authenticated;
grant execute on function public.cpi_get_catalog_permissions(), public.cpi_get_profile_administration(uuid),
    public.cpi_set_profile_admin_permissions(uuid, boolean, boolean), public.cpi_set_profile_verification(uuid, text, text),
    public.cpi_set_profile_prefix(uuid, text, integer) to authenticated;
grant execute on function public.cpi_get_profile_labels(uuid[]), public.cpi_get_profile_badge(uuid) to anon, authenticated;

notify pgrst, 'reload schema';
commit;
