-- 3D pet avatars made by the pet-avatar Edge Function: photo → Feature Read → low-poly side and
-- front drawings → Likeness Check → Drawing Check (the owner confirms or redraws) → 3D model from
-- both views → four-legged skeleton. The function holds FAL_KEY and is the only writer; the app
-- talks to the function, never to these rows or files directly.

create table public.pet_avatars (
    id uuid primary key default gen_random_uuid(),
    owner_id uuid not null references auth.users (id) on delete cascade,
    -- The dog's id in the app.
    dog_id text not null check (dog_id ~ '^[A-Za-z0-9_-]{1,100}$'),
    name text not null default 'Dog',
    status text not null default 'processing' check (status in ('processing', 'drawing_check', 'ready', 'failed')),
    -- detect, features, drawing, likeness, check, model, skeleton, size: pending, running, waiting, done or failed.
    stages jsonb not null default '{}'::jsonb,
    error jsonb,
    -- Pet Features read from the photo, as corrected by the owner at the Drawing Check.
    features jsonb,
    -- Drawing Check state: redraws asked for, the build's own redraws, what the Likeness Check found.
    build jsonb not null default '{"check": true, "redraws": 0}'::jsonb,
    -- Storage paths in the pet-avatars bucket: photo, every drawing round, the chosen drawings, the model.
    files jsonb not null default '{}'::jsonb,
    -- The fal queue request the build is waiting on, if any.
    pending jsonb,
    metrics jsonb,
    -- Each status call advances the build one step; this stops two calls doing the same step.
    lock_until timestamptz,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    unique (owner_id, dog_id)
);

alter table public.pet_avatars enable row level security;
create policy "pet avatars: read own" on public.pet_avatars for select to authenticated using (owner_id = auth.uid());

-- Claims a build for one step, or returns nothing if another call is working on it.
create function public.claim_pet_avatar(p_id uuid) returns setof public.pet_avatars
language sql security definer set search_path = public as $$
    update public.pet_avatars set lock_until = now() + interval '90 seconds', updated_at = now()
    where id = p_id and (lock_until is null or lock_until < now())
    returning *;
$$;
revoke execute on function public.claim_pet_avatar(uuid) from public, anon, authenticated;
grant execute on function public.claim_pet_avatar(uuid) to service_role;

insert into storage.buckets (id, name, public) values ('pet-avatars', 'pet-avatars', false)
on conflict (id) do nothing;
