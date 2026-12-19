-- Optional real model metadata for admin-provided models.
-- Populated only from real provider /models data (or left null / omitted).
-- Never stores fabricated limits or capabilities.

alter table public."adminModels"
  add column if not exists "contextWindow" bigint,
  add column if not exists "maxOutputTokens" bigint,
  add column if not exists "supportsTools" boolean,
  add column if not exists "supportsVision" boolean,
  add column if not exists "supportsReasoning" boolean,
  add column if not exists "status" text;

do $$
begin
  if not exists (
    select 1 from pg_constraint where conname = 'adminModels_contextWindow_positive'
  ) then
    alter table public."adminModels"
      add constraint "adminModels_contextWindow_positive"
      check ("contextWindow" is null or "contextWindow" > 0);
  end if;
  if not exists (
    select 1 from pg_constraint where conname = 'adminModels_maxOutputTokens_positive'
  ) then
    alter table public."adminModels"
      add constraint "adminModels_maxOutputTokens_positive"
      check ("maxOutputTokens" is null or "maxOutputTokens" > 0);
  end if;
  if not exists (
    select 1 from pg_constraint where conname = 'adminModels_status_length'
  ) then
    alter table public."adminModels"
      add constraint "adminModels_status_length"
      check ("status" is null or char_length("status") <= 64);
  end if;
end
$$;
