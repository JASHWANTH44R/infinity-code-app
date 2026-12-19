-- OpenCode's own free models visibility allowlist (separate from admin-provided paid models).
--
-- Default behavior is EXPLICIT: a model is visible to app users only when it has a row in
-- this table with enabled = true. Missing rows and enabled = false rows are hidden.
-- This is a pure curation/visibility gate: no API key, no proxy, no server-side validation
-- against OpenCode's catalog. The app cross-references this list with OpenCode's live catalog.

create table if not exists public."openCodeModelAllowlist" (
  "modelId" text primary key
    check (char_length(btrim("modelId")) between 1 and 200),
  "displayNameOverride" text
    check (
      "displayNameOverride" is null
      or char_length(btrim("displayNameOverride")) between 1 and 120
    ),
  enabled boolean not null default true,
  "createdAt" timestamptz not null default now(),
  "updatedAt" timestamptz not null default now()
);

alter table public."openCodeModelAllowlist" enable row level security;

-- Clients may only read the allowlist; writes happen only via the admin-models Edge Function
-- using the service-role key after Firebase admin token verification.
revoke all on table public."openCodeModelAllowlist" from anon, authenticated;
grant select on table public."openCodeModelAllowlist" to authenticated;

drop policy if exists "openCodeModelAllowlist readable by authenticated users"
  on public."openCodeModelAllowlist";
create policy "openCodeModelAllowlist readable by authenticated users"
  on public."openCodeModelAllowlist"
  for select
  to authenticated
  using (true);

-- Realtime Postgres Changes.
alter table public."openCodeModelAllowlist" replica identity full;

do $$
begin
  if exists (select 1 from pg_publication where pubname = 'supabase_realtime') then
    if not exists (
      select 1
      from pg_publication_tables
      where pubname = 'supabase_realtime'
        and schemaname = 'public'
        and tablename = 'openCodeModelAllowlist'
    ) then
      alter publication supabase_realtime add table public."openCodeModelAllowlist";
    end if;
  end if;
end
$$;
