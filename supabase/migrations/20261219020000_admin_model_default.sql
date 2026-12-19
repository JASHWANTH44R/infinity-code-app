-- Explicit admin-chosen default model for the admin-provided models catalog.
-- At most one admin model can be marked default; enabling a model never changes it.

alter table public."adminModels"
  add column if not exists "isDefault" boolean not null default false;

create unique index if not exists "adminModels_single_default_idx"
  on public."adminModels" ((true))
  where "isDefault" = true;

create or replace function public.set_admin_model_default(p_model_id uuid)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_row public."adminModels"%rowtype;
begin
  if p_model_id is null or not exists (
    select 1 from public."adminModels" where id = p_model_id
  ) then
    raise exception 'model not found';
  end if;

  update public."adminModels"
    set "isDefault" = false,
        "updatedAt" = now()
    where "isDefault" = true and id <> p_model_id;

  update public."adminModels"
    set "isDefault" = true,
        "updatedAt" = now()
    where id = p_model_id
    returning * into v_row;

  return to_jsonb(v_row);
end;
$$;

revoke all on function public.set_admin_model_default(uuid) from public;
revoke all on function public.set_admin_model_default(uuid) from anon, authenticated;

do $$
begin
  if exists (select 1 from pg_roles where rolname = 'service_role') then
    grant execute on function public.set_admin_model_default(uuid) to service_role;
  end if;
end
$$;
