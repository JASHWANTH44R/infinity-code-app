-- Infinity Code: admin-provided models backend (Supabase)
--
-- Tables:
--   public."adminModels"        public catalog metadata (read by authenticated app users)
--   public."adminModelSecrets"  provider keys (deny-all for clients; Edge Function service role only)
--   public.usage                per-user/day/model token counters (owner read; Edge Function writes only)
--   public.request_rate_limits  per-user / per-IP fixed-window limiter (deny-all for clients)
--
-- Write access to adminModels/adminModelSecrets happens only in the admin-models Edge Function
-- using the service-role key after verifying the caller's Firebase ID token and admin claim.

-- ---------------------------------------------------------------------------
-- Tables
-- ---------------------------------------------------------------------------

create table if not exists public."adminModels" (
  id uuid primary key default gen_random_uuid(),
  "displayName" text not null
    check (char_length(btrim("displayName")) between 1 and 120),
  enabled boolean not null default false,
  "dailyTokenQuotaPerUser" bigint not null
    check ("dailyTokenQuotaPerUser" > 0),
  "createdAt" timestamptz not null default now(),
  "updatedAt" timestamptz not null default now()
);

create table if not exists public."adminModelSecrets" (
  "modelId" uuid primary key references public."adminModels"(id) on delete cascade,
  "realProvider" text not null
    check (char_length(btrim("realProvider")) between 1 and 64),
  "realModelId" text not null
    check (char_length(btrim("realModelId")) between 1 and 200),
  "realApiKey" text not null
    check (char_length("realApiKey") > 0),
  -- Public HTTPS base URL used only when realProvider = 'custom' (OpenAI-compatible endpoint).
  "realBaseUrl" text,
  "updatedAt" timestamptz not null default now()
);

create table if not exists public.usage (
  uid text not null
    check (char_length(uid) between 1 and 128),
  date date not null default ((now() at time zone 'utc')::date),
  "modelId" uuid not null references public."adminModels"(id) on delete cascade,
  "tokensUsed" bigint not null default 0
    check ("tokensUsed" >= 0),
  "updatedAt" timestamptz not null default now(),
  primary key (uid, date, "modelId")
);

create index if not exists usage_model_date_idx
  on public.usage ("modelId", date);

create table if not exists public.request_rate_limits (
  key text not null,
  window_start timestamptz not null,
  count integer not null default 0
    check (count >= 0),
  primary key (key, window_start)
);

-- ---------------------------------------------------------------------------
-- Row Level Security
-- ---------------------------------------------------------------------------

alter table public."adminModels" enable row level security;
alter table public."adminModelSecrets" enable row level security;
alter table public.usage enable row level security;
alter table public.request_rate_limits enable row level security;

-- Default deny: remove any client privileges first, then grant only what is needed.
revoke all on table public."adminModels" from anon, authenticated;
revoke all on table public."adminModelSecrets" from anon, authenticated;
revoke all on table public.usage from anon, authenticated;
revoke all on table public.request_rate_limits from anon, authenticated;

-- App users (including Supabase anonymous sign-ins, which carry the authenticated role) may
-- read the public catalog. There are deliberately NO insert/update/delete grants or policies
-- for anon/authenticated on adminModels.
grant select on table public."adminModels" to authenticated;

-- App users may read only their own usage rows (if the app later shows personal usage).
grant select on table public.usage to authenticated;

-- adminModelSecrets: no grants and no policies for anon/authenticated -> every client
-- read/write is denied by RLS. Only the service role (Edge Functions) can access it.

drop policy if exists "adminModels readable by authenticated users" on public."adminModels";
create policy "adminModels readable by authenticated users"
  on public."adminModels"
  for select
  to authenticated
  using (true);

drop policy if exists "usage readable by owner" on public.usage;
create policy "usage readable by owner"
  on public.usage
  for select
  to authenticated
  using (uid = (select auth.uid())::text);

-- ---------------------------------------------------------------------------
-- Realtime publication (Postgres Changes)
-- ---------------------------------------------------------------------------

alter table public."adminModels" replica identity full;

do $$
begin
  if exists (select 1 from pg_publication where pubname = 'supabase_realtime') then
    if not exists (
      select 1
      from pg_publication_tables
      where pubname = 'supabase_realtime'
        and schemaname = 'public'
        and tablename = 'adminModels'
    ) then
      alter publication supabase_realtime add table public."adminModels";
    end if;
  end if;
end
$$;

-- ---------------------------------------------------------------------------
-- Atomic quota reservation / reconciliation (Edge Function service role only)
-- ---------------------------------------------------------------------------

create or replace function public.reserve_usage(
  p_uid text,
  p_date date,
  p_model_id uuid,
  p_quota bigint,
  p_reserve bigint
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_used bigint;
  v_reserve bigint;
begin
  if p_uid is null or char_length(p_uid) = 0 then
    raise exception 'uid is required';
  end if;
  if p_model_id is null or p_date is null then
    raise exception 'modelId and date are required';
  end if;
  if p_quota is null or p_quota <= 0 then
    return jsonb_build_object('allowed', false, 'tokensUsed', 0, 'quota', coalesce(p_quota, 0));
  end if;

  v_reserve := greatest(coalesce(p_reserve, 0), 0);

  -- Serialize all concurrent requests for the same (uid, date, modelId).
  perform pg_advisory_xact_lock(
    hashtextextended(p_uid || '|' || p_date::text || '|' || p_model_id::text, 0)
  );

  select "tokensUsed"
    into v_used
    from public.usage
    where uid = p_uid and date = p_date and "modelId" = p_model_id
    for update;

  if not found then
    v_used := 0;
    insert into public.usage (uid, date, "modelId", "tokensUsed", "updatedAt")
    values (p_uid, p_date, p_model_id, 0, now())
    on conflict (uid, date, "modelId") do nothing;
  end if;

  if v_used >= p_quota then
    return jsonb_build_object(
      'allowed', false,
      'tokensUsed', v_used,
      'quota', p_quota
    );
  end if;

  -- Never reserve more than the remaining quota: concurrent requests serialize on the
  -- advisory lock, so at most one request can claim the last remaining tokens.
  v_reserve := least(v_reserve, p_quota - v_used);
  if v_reserve <= 0 then
    return jsonb_build_object(
      'allowed', false,
      'tokensUsed', v_used,
      'quota', p_quota
    );
  end if;

  update public.usage
    set "tokensUsed" = "tokensUsed" + v_reserve,
        "updatedAt" = now()
    where uid = p_uid and date = p_date and "modelId" = p_model_id
    returning "tokensUsed" into v_used;

  return jsonb_build_object(
    'allowed', true,
    'tokensUsed', v_used,
    'quota', p_quota,
    'reserved', v_reserve
  );
end;
$$;

create or replace function public.adjust_usage(
  p_uid text,
  p_date date,
  p_model_id uuid,
  p_delta bigint
) returns bigint
language plpgsql
security definer
set search_path = public
as $$
declare
  v_used bigint;
begin
  if p_uid is null or p_model_id is null or p_date is null then
    return 0;
  end if;

  perform pg_advisory_xact_lock(
    hashtextextended(p_uid || '|' || p_date::text || '|' || p_model_id::text, 0)
  );

  update public.usage
    set "tokensUsed" = greatest(0, "tokensUsed" + coalesce(p_delta, 0)),
        "updatedAt" = now()
    where uid = p_uid and date = p_date and "modelId" = p_model_id
    returning "tokensUsed" into v_used;

  return coalesce(v_used, 0);
end;
$$;

-- ---------------------------------------------------------------------------
-- Per-user / per-IP fixed-window rate limiting (independent of token quota)
-- ---------------------------------------------------------------------------

create or replace function public.check_rate_limit(
  p_key text,
  p_limit integer,
  p_window_seconds integer
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_window_start timestamptz;
  v_count integer;
  v_retry_after integer;
begin
  if p_key is null or char_length(p_key) = 0 or p_limit is null or p_limit <= 0
     or p_window_seconds is null or p_window_seconds <= 0 then
    return jsonb_build_object('allowed', false, 'count', 0, 'limit', 0, 'retryAfterSeconds', 60);
  end if;

  v_window_start := to_timestamp(
    floor(extract(epoch from clock_timestamp()) / p_window_seconds) * p_window_seconds
  );

  insert into public.request_rate_limits (key, window_start, count)
  values (p_key, v_window_start, 1)
  on conflict (key, window_start)
  do update set count = public.request_rate_limits.count + 1
  returning count into v_count;

  -- Opportunistic cleanup of old buckets (small table; bounded by this delete).
  delete from public.request_rate_limits
    where window_start < clock_timestamp() - interval '1 hour';

  v_retry_after := greatest(
    1,
    ceil(extract(epoch from (v_window_start + make_interval(secs => p_window_seconds) - clock_timestamp())))::integer
  );

  return jsonb_build_object(
    'allowed', v_count <= p_limit,
    'count', v_count,
    'limit', p_limit,
    'retryAfterSeconds', v_retry_after
  );
end;
$$;

-- ---------------------------------------------------------------------------
-- Optional aggregate usage view for the admin panel (service role only)
-- ---------------------------------------------------------------------------

create or replace function public.admin_usage_summary()
returns table ("modelId" uuid, "displayName" text, "tokensUsed" bigint)
language sql
security definer
set search_path = public
as $$
  select
    m.id as "modelId",
    m."displayName",
    coalesce(sum(u."tokensUsed"), 0)::bigint as "tokensUsed"
  from public."adminModels" m
  left join public.usage u on u."modelId" = m.id
  group by m.id, m."displayName"
  order by coalesce(sum(u."tokensUsed"), 0) desc, m."displayName" asc;
$$;

-- ---------------------------------------------------------------------------
-- Function privileges: clients must never call the privileged RPCs directly.
-- ---------------------------------------------------------------------------

revoke all on function public.reserve_usage(text, date, uuid, bigint, bigint) from public;
revoke all on function public.adjust_usage(text, date, uuid, bigint) from public;
revoke all on function public.check_rate_limit(text, integer, integer) from public;
revoke all on function public.admin_usage_summary() from public;
revoke all on function public.reserve_usage(text, date, uuid, bigint, bigint) from anon, authenticated;
revoke all on function public.adjust_usage(text, date, uuid, bigint) from anon, authenticated;
revoke all on function public.check_rate_limit(text, integer, integer) from anon, authenticated;
revoke all on function public.admin_usage_summary() from anon, authenticated;

do $$
begin
  if exists (select 1 from pg_roles where rolname = 'service_role') then
    grant execute on function public.reserve_usage(text, date, uuid, bigint, bigint) to service_role;
    grant execute on function public.adjust_usage(text, date, uuid, bigint) to service_role;
    grant execute on function public.check_rate_limit(text, integer, integer) to service_role;
    grant execute on function public.admin_usage_summary() to service_role;
  end if;
end
$$;
