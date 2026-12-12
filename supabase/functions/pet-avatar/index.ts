// pet-avatar: turns a photo of a dog into a rigged, low-poly 3D pet, all on fal.
//
//   detect     is there a dog in the photo (SAM 3)
//   features   Feature Read: coat, markings, eyes... written down from the photo (vision model)
//   drawing    a low-poly side view in the style of STYLE_REF, then a front view painted from it
//   likeness   Likeness Check against the photo; one redraw by itself if it finds a mistake
//   check      Drawing Check: waits for the owner to confirm, correct or redraw (twice at most)
//   model      Tripo H3.5 multi-view model from the front and side drawings
//   skeleton   the model turned to face +Z, then fitted to a four-legged skeleton (Hyper3D)
//
// Ported from opaw-avatar-service (src/lib/pets.ts and petmodel.ts), which stays the reference.
// Edge Functions can't run for minutes, so the slow steps go through fal's queue and each status
// call (the app polls every few seconds) moves the build on as far as it can in about 20 seconds.
//
// Routes, all with the signed-in (non-anonymous) user's token:
//   PUT    /pets/{dog}?name=...   raw PNG or JPEG photo: starts a build (or returns the one there is)
//   GET    /pets/{dog}            status; advances the build
//   GET    /pets/{dog}/drawing    the side drawing (PNG)        GET /pets/{dog}/front   the front one
//   POST   /pets/{dog}/drawing    {"action":"confirm"} or {"action":"redraw","features":{...}}
//   GET    /pets/{dog}/model      the rigged GLB, once ready
//   DELETE /pets/{dog}            removes the pet and its files (not while it's being built)
//
// Secrets: FAL_KEY. SUPABASE_URL and SUPABASE_SERVICE_ROLE_KEY are provided by Supabase.

import { createClient } from "jsr:@supabase/supabase-js@2.49.4";
import { FEATURE_KEYS, FEATURE_LABELS, NOT_VISIBLE, cleanFeatures, type LikenessProblem, type PetFeatures } from "./features.ts";
import { drawingPrompt, featureReadPrompt, likenessPrompt } from "./prompts.ts";
import { faceForward } from "./glb.ts";
import { STYLE_REF } from "./style-ref.ts";

const FAL_KEY = Deno.env.get("FAL_KEY") ?? "";
const BUCKET = "pet-avatars";
const MAX_PETS = 3;
/** Redraws the owner can ask for at the Drawing Check, about $0.16 each (two views). */
const MAX_REDRAWS = 2;
/** Redraws the build makes by itself when the Likeness Check finds a mistake. */
const MAX_AUTO_REDRAWS = 1;
/** How long one call keeps advancing a build before answering. */
const BUDGET_MS = 20_000;

const STEPS = {
  segment: "fal-ai/sam-3/image",
  vision: "openrouter/router/vision",
  drawing: "fal-ai/nano-banana-2/edit",
  model: "tripo3d/h3.5/multiview-to-3d",
  rig: "hyper3d/rigging",
} as const;
const VISION_MODEL = "anthropic/claude-haiku-5.5";
/** A queued step that takes longer than this is tried once more, then fails the build. */
const TIMEOUT_MS = { side: 3 * 60_000, front: 3 * 60_000, model: 5 * 60_000, rig: 8 * 60_000 };

const STAGES = ["detect", "features", "drawing", "likeness", "check", "model", "skeleton", "size"] as const;
type Stage = (typeof STAGES)[number];
type Step = keyof typeof TIMEOUT_MS;

interface Files {
  photo: string;
  photo_type: string;
  /** Every drawing round so far, oldest first. */
  rounds: { side: string; front: string }[];
  /** The round in progress: its side view, once drawn. */
  draft?: { side: string };
  drawing?: string;
  front?: string;
  mesh_url?: string;
  model?: string;
}
interface Build { check: boolean; redraws: number; auto?: number; problems?: LikenessProblem[]; fixes?: string[]; tries?: Partial<Record<Step, number>> }
interface Pending { step: Step; status_url: string; response_url: string; at: number }
interface Row {
  id: string;
  owner_id: string;
  dog_id: string;
  name: string;
  status: "processing" | "drawing_check" | "ready" | "failed";
  stages: Record<Stage, string>;
  error: { code: string; message: string } | null;
  features: Partial<PetFeatures> | null;
  build: Build;
  files: Files;
  pending: Pending | null;
  metrics: unknown;
}

const admin = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!);

class BuildError extends Error {
  constructor(public code: string, message: string) { super(message); }
}

// ---- HTTP ---------------------------------------------------------------------------------------

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } });
const fail = (status: number, code: string, message: string) => json({ error: { code, message } }, status);
const missing = () => fail(404, "missing", "Pet unavailable.");

function view(r: Row) {
  return {
    id: r.id, status: r.status, error: r.error, stages: r.stages, features: r.features,
    likeness: r.build.problems ?? [],
    redraws_left: r.build.check ? Math.max(0, MAX_REDRAWS - r.build.redraws) : 0,
    metrics: r.metrics,
  };
}

async function ownerOf(req: Request): Promise<string | null> {
  const token = req.headers.get("authorization")?.replace(/^Bearer\s+/i, "");
  if (!token) return null;
  const { data, error } = await admin.auth.getUser(token);
  return !error && data.user && !data.user.is_anonymous ? data.user.id : null;
}

Deno.serve(async (req) => {
  try {
    const match = /\/pets\/([A-Za-z0-9_-]{1,100})(?:\/(drawing|front|model))?\/?$/.exec(new URL(req.url).pathname);
    if (!match) return fail(404, "not_found", "Not found.");
    const owner = await ownerOf(req);
    if (!owner) return fail(401, "sign_in", "Sign in to Opaw first.");
    const [, dog, part] = match;
    let row = await find(owner, dog);

    if (req.method === "PUT" && !part) {
      if (!row) {
        const created = await create(owner, dog, new URL(req.url).searchParams.get("name"), req);
        if (created instanceof Response) return created;
        row = created;
      }
      return json(view(await step(row)));
    }
    if (!row) return missing();
    if (req.method === "GET" && !part) return json(view(await step(row)));
    if (req.method === "GET" && (part === "drawing" || part === "front")) {
      const path = part === "drawing" ? row.files.drawing : row.files.front;
      return path ? file(path, "image/png") : missing();
    }
    if (req.method === "GET" && part === "model") {
      return row.status === "ready" && row.files.model ? file(row.files.model, "model/gltf-binary") : missing();
    }
    if (req.method === "POST" && part === "drawing") return answer(row, await req.json().catch(() => null));
    if (req.method === "DELETE" && !part) return remove(row);
    return fail(405, "method", "Not allowed.");
  } catch (e) {
    console.error("pet-avatar:", e);
    return fail(500, "server_error", "Something went wrong. Try again.");
  }
});

// ---- Rows and files -------------------------------------------------------------------------------

async function find(owner: string, dog: string): Promise<Row | null> {
  const { data, error } = await admin.from("pet_avatars").select("*").eq("owner_id", owner).eq("dog_id", dog).maybeSingle();
  if (error) throw error;
  return data as Row | null;
}

async function save(r: Row, release = false) {
  const { error } = await admin.from("pet_avatars").update({
    status: r.status, stages: r.stages, error: r.error, features: r.features, build: r.build,
    files: r.files, pending: r.pending, metrics: r.metrics, updated_at: new Date().toISOString(),
    ...(release ? { lock_until: null } : {}),
  }).eq("id", r.id);
  if (error) throw error;
}

const store = async (path: string, bytes: Uint8Array, contentType: string) => {
  const { error } = await admin.storage.from(BUCKET).upload(path, bytes, { contentType, upsert: true });
  if (error) throw error;
};

async function signed(path: string): Promise<string> {
  const { data, error } = await admin.storage.from(BUCKET).createSignedUrl(path, 3600);
  if (error || !data) throw error ?? new Error("No signed URL.");
  return data.signedUrl;
}

async function file(path: string, type: string) {
  const { data, error } = await admin.storage.from(BUCKET).download(path);
  if (error || !data) return missing();
  return new Response(data, { headers: { "Content-Type": type, "Cache-Control": "private, no-store" } });
}

async function download(url: string): Promise<Uint8Array> {
  const response = await fetch(url);
  if (!response.ok) throw new Error(`Couldn't download a result (${response.status}).`);
  return new Uint8Array(await response.arrayBuffer());
}

function photoType(bytes: Uint8Array): string | null {
  if (bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e && bytes[3] === 0x47) return "image/png";
  if (bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) return "image/jpeg";
  return null;
}

async function create(owner: string, dog: string, name: string | null, req: Request): Promise<Row | Response> {
  const photo = new Uint8Array(await req.arrayBuffer());
  if (photo.length > 20 * 1024 * 1024) return fail(413, "photo", "That photo is too large.");
  const type = photoType(photo);
  if (!type) return fail(400, "photo", "Choose a PNG or JPEG photo.");
  const { count, error: countError } = await admin.from("pet_avatars").select("id", { count: "exact", head: true }).eq("owner_id", owner);
  if (countError) throw countError;
  if ((count ?? 0) >= MAX_PETS) return fail(429, "pet_limit", "You already have three 3D pets.");
  const path = `${owner}/${dog}/photo.${type === "image/png" ? "png" : "jpg"}`;
  await store(path, photo, type);
  const { data, error } = await admin.from("pet_avatars").insert({
    owner_id: owner, dog_id: dog, name: name?.trim().slice(0, 40) || "Dog",
    stages: Object.fromEntries(STAGES.map((s) => [s, "pending"])),
    files: { photo: path, photo_type: type, rounds: [] } satisfies Files,
    build: { check: true, redraws: 0 } satisfies Build,
  }).select().single();
  if (error?.code === "23505") return (await find(owner, dog))!; // the same upload, twice
  if (error) throw error;
  return data as Row;
}

async function remove(r: Row) {
  if (r.status === "processing") return fail(409, "pet_busy", "This pet is still being built. Delete it once it's ready, failed or waiting for its drawing check.");
  const folder = `${r.owner_id}/${r.dog_id}`;
  const { data } = await admin.storage.from(BUCKET).list(folder, { limit: 100 });
  if (data?.length) await admin.storage.from(BUCKET).remove(data.map((f) => `${folder}/${f.name}`));
  const { error } = await admin.from("pet_avatars").delete().eq("id", r.id);
  if (error) throw error;
  return json({ deleted: true });
}

// ---- Drawing Check --------------------------------------------------------------------------------

async function answer(row: Row, body: { action?: string; features?: unknown; drawing?: number } | null) {
  if (row.status !== "drawing_check") return fail(409, "pet_not_in_check", `${row.name} isn't waiting for a drawing check.`);
  const claimed = await claim(row.id);
  if (!claimed || claimed.status !== "drawing_check") return fail(409, "pet_busy", "Try again in a moment.");
  const r = claimed;
  if (body?.action === "redraw") {
    if (r.build.redraws >= MAX_REDRAWS) {
      await save(r, true);
      return fail(429, "redraw_limit", `${r.name} has had ${MAX_REDRAWS} redraws already. Confirm a drawing, or start again with another photo.`);
    }
    let corrections: Partial<PetFeatures> | null = null;
    if (body.features !== undefined) {
      corrections = cleanFeatures(body.features);
      if (!corrections) { await save(r, true); return fail(400, "features", "Each correction needs a known feature and some text."); }
    }
    r.features = corrections ? { ...r.features, ...corrections } : r.features;
    r.build = { ...r.build, redraws: r.build.redraws + 1, problems: [], fixes: [], tries: {} };
    r.stages = { ...r.stages, drawing: "pending", likeness: "pending", check: "pending" };
  } else if (body?.action === "confirm") {
    if (body.drawing !== undefined) {
      const chosen = r.files.rounds[Number(body.drawing) - 1];
      if (!chosen) { await save(r, true); return fail(400, "invalid_drawing", `Pick a drawing from 1 to ${r.files.rounds.length}.`); }
      r.files = { ...r.files, drawing: chosen.side, front: chosen.front };
    }
    r.stages = { ...r.stages, check: "done" };
  } else {
    await save(r, true);
    return fail(400, "action", "Send \"confirm\" or \"redraw\".");
  }
  r.status = "processing";
  await run(r);
  return json(view(r));
}

// ---- The build ------------------------------------------------------------------------------------

async function claim(id: string): Promise<Row | null> {
  const { data, error } = await admin.rpc("claim_pet_avatar", { p_id: id });
  if (error) throw error;
  return (data as Row[])[0] ?? null;
}

/** Moves the build on if no other call is; returns the pet as it now stands. */
async function step(row: Row): Promise<Row> {
  if (row.status !== "processing") return row;
  const r = await claim(row.id);
  if (!r) return row;
  await run(r);
  return r;
}

/** Runs a claimed build as far as it goes in BUDGET_MS, then saves it and lets go of it. */
async function run(r: Row) {
  try {
    await advance(r);
  } catch (e) {
    const stage = STAGES.find((s) => r.stages[s] === "running");
    if (stage) r.stages[stage] = "failed";
    r.status = "failed";
    r.pending = null;
    r.error = e instanceof BuildError ? { code: e.code, message: e.message } : { code: "build_error", message: message(e) };
    console.error(`pet-avatar ${r.id}:`, e);
  }
  await save(r, true);
}

async function advance(r: Row) {
  const started = Date.now();
  const f = r.files, st = r.stages;
  const base = `${r.owner_id}/${r.dog_id}`;
  while (r.status === "processing" && Date.now() - started < BUDGET_MS) {
    if (st.detect !== "done") {
      st.detect = "running";
      const photo = await signed(f.photo);
      const [dog, cat] = await Promise.all(["dog", "cat"].map((prompt) => twice(() => falRun<{ scores?: number[] }>(STEPS.segment, {
        image_url: photo, prompt, include_scores: true, include_boxes: true, return_multiple_masks: false, max_masks: 1, apply_mask: false,
      }))));
      const ds = Math.max(0, ...(dog.scores ?? [])), cs = Math.max(0, ...(cat.scores ?? []));
      if (Math.max(ds, cs) < 0.35) throw new BuildError("no_pet_found", "No dog was found in the photo. Try a photo with the whole pet in view.");
      if (cs > ds) throw new BuildError("species_not_supported", "Cats are coming soon. For now Opaw builds dogs only.");
      st.detect = "done";
      await save(r);
      continue;
    }

    // Feature Read. A failed read doesn't stop the build: the drawing then copies the photo.
    if (st.features !== "done") {
      st.features = "running";
      const corrections = r.features;
      try {
        r.features = { ...(await twice(async () => readFeatures(await signed(f.photo)))), ...corrections };
      } catch (e) {
        console.error(`pet-avatar ${r.id}: Feature Read failed:`, message(e));
      }
      st.features = "done";
      await save(r);
      continue;
    }

    // The side view, then the front view painted from it.
    if (st.drawing !== "done") {
      st.drawing = "running";
      if (!r.pending) {
        const photo = await signed(f.photo);
        r.pending = f.draft
          ? await submit("front", STEPS.drawing, drawingInput([photo, await signed(f.draft.side)], drawingPrompt("dog", r.features, "front", { fixes: r.build.fixes })))
          : await submit("side", STEPS.drawing, drawingInput([photo, STYLE_REF], drawingPrompt("dog", r.features, "side", { withStyleRef: true, fixes: r.build.fixes })));
        await save(r);
        return;
      }
      const out = await poll<{ images?: { url: string }[] }>(r);
      if (!out) return;
      const url = out.images?.[0]?.url;
      if (!url) { await retry(r, new Error("The drawing model returned no image.")); return; }
      const n = f.rounds.length + 1;
      const done = r.pending!.step;
      r.pending = null;
      delete r.build.tries?.[done];
      if (done === "side") {
        const side = `${base}/side-${n}.png`;
        await store(side, await download(url), "image/png");
        f.draft = { side };
      } else {
        const front = `${base}/front-${n}.png`;
        await store(front, await download(url), "image/png");
        f.rounds.push({ side: f.draft!.side, front });
        f.drawing = f.draft!.side;
        f.front = front;
        delete f.draft;
        st.drawing = "done";
        st.likeness = "pending";
      }
      await save(r);
      continue;
    }

    // Likeness Check: one redraw by itself if it finds a mistake; the rest is shown to the owner.
    if (st.likeness !== "done") {
      st.likeness = "running";
      let problems: LikenessProblem[] = [];
      try {
        problems = await checkLikeness(await signed(f.photo), await signed(f.drawing!), await signed(f.front!), r.features);
      } catch (e) {
        console.error(`pet-avatar ${r.id}: Likeness Check failed:`, message(e)); // never blocks the build
      }
      r.build.problems = problems;
      st.likeness = "done";
      if (problems.length && (r.build.auto ?? 0) < MAX_AUTO_REDRAWS) {
        r.build.auto = (r.build.auto ?? 0) + 1;
        r.build.fixes = problems.map((p) => `${p.feature === "views" ? "the two views" : FEATURE_LABELS[p.feature].toLowerCase()}: ${p.note}`);
        st.drawing = "pending";
        st.likeness = "pending";
      }
      await save(r);
      continue;
    }

    if (st.check !== "done") {
      if (r.build.check) {
        st.check = "waiting";
        r.status = "drawing_check";
        return;
      }
      st.check = "done";
      continue;
    }

    // Low-poly textured model from both views (Tripo's order: front, then left side). The painted
    // texture carries the shading, so PBR is off.
    if (st.model !== "done") {
      st.model = "running";
      if (!r.pending) {
        r.pending = await submit("model", STEPS.model, {
          image_urls: [await signed(f.front!), await signed(f.drawing!)],
          face_limit: 12000, texture: true, pbr: false, texture_quality: "standard", texture_alignment: "original_image",
        });
        await save(r);
        return;
      }
      const out = await poll<{ model_mesh?: { url: string }; base_model?: { url: string } }>(r);
      if (!out) return;
      const mesh = out.model_mesh ?? out.base_model;
      if (!mesh) { await retry(r, new BuildError("model_failed", "The 3D model step returned no model.")); return; }
      f.mesh_url = mesh.url;
      r.pending = null;
      delete r.build.tries?.model;
      st.model = "done";
      await save(r);
      continue;
    }

    // The fitting expects the pet facing +Z; a multi-view model can come out sideways.
    if (st.skeleton !== "done") {
      st.skeleton = "running";
      if (!r.pending) {
        const raw = await download(f.mesh_url!);
        const unrigged = `${base}/unrigged.glb`;
        await store(unrigged, faceForward(raw) ?? raw, "model/gltf-binary");
        r.pending = await submit("rig", STEPS.rig, {
          model_url: await signed(unrigged), image_url: await signed(f.drawing!), bone_template: "quadruped", geometry_file_format: "glb",
        });
        await save(r);
        return;
      }
      const out = await poll<{ rigged_character_glb?: { url: string }; model_mesh?: { url: string } }>(r);
      if (!out) return;
      const rigged = out.rigged_character_glb ?? out.model_mesh;
      if (!rigged) { await retry(r, new BuildError("skeleton_failed", "Fitting the skeleton returned no model.")); return; }
      f.model = `${base}/model.glb`;
      await store(f.model, await download(rigged.url), "model/gltf-binary");
      r.pending = null;
      st.skeleton = "done";
      // The room scales the pet itself; the service's leg-measuring Pet Size step isn't needed here.
      st.size = "done";
      r.status = "ready";
      r.error = null;
      return;
    }
    return;
  }
}

// ---- fal ------------------------------------------------------------------------------------------

function message(e: unknown): string {
  const detail = (e as { detail?: unknown })?.detail;
  if (detail) return (typeof detail === "string" ? detail : JSON.stringify(detail)).slice(0, 300);
  return e instanceof Error ? e.message : String(e);
}

async function fal<T>(url: string, body?: unknown): Promise<T> {
  if (!FAL_KEY) throw new BuildError("not_configured", "3D pets aren't set up yet.");
  const response = await fetch(url, {
    method: body === undefined ? "GET" : "POST",
    headers: { Authorization: `Key ${FAL_KEY}`, "Content-Type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  let data: unknown = text;
  try { data = JSON.parse(text); } catch { /* not JSON */ }
  if (!response.ok) {
    const error = new Error(`fal ${response.status}`) as Error & { detail?: unknown };
    error.detail = (data as { detail?: unknown })?.detail ?? data;
    throw error;
  }
  return data as T;
}

const falRun = <T>(endpoint: string, input: Record<string, unknown>) => fal<T>(`https://fal.run/${endpoint}`, input);

async function submit(step: Step, endpoint: string, input: Record<string, unknown>): Promise<Pending> {
  const queued = await fal<{ status_url: string; response_url: string }>(`https://queue.fal.run/${endpoint}`, input);
  return { step, status_url: queued.status_url, response_url: queued.response_url, at: Date.now() };
}

/** The queued step's result, or null while it's still running (or was sent again). */
async function poll<T>(r: Row): Promise<T | null> {
  const p = r.pending!;
  try {
    const status = await fal<{ status: string }>(p.status_url);
    if (status.status === "COMPLETED") return await fal<T>(p.response_url);
    if (Date.now() - p.at > TIMEOUT_MS[p.step]) await retry(r, new Error("It took too long."));
    return null;
  } catch (e) {
    await retry(r, e);
    return null;
  }
}

/** A failed or stuck queued step is sent again once (fal doesn't charge for failures), then fails the build. */
async function retry(r: Row, e: unknown) {
  const step = r.pending!.step;
  const tries = r.build.tries ?? {};
  if ((tries[step] ?? 0) >= 1) throw e instanceof BuildError ? e : new BuildError(`${step}_failed`, message(e));
  console.error(`pet-avatar ${r.id}: ${step} failed, trying once more:`, message(e));
  r.build.tries = { ...tries, [step]: (tries[step] ?? 0) + 1 };
  r.pending = null;
  await save(r);
}

async function twice<T>(fn: () => Promise<T>): Promise<T> {
  try { return await fn(); } catch { return fn(); }
}

const drawingInput = (images: string[], prompt: string) =>
  ({ prompt, image_urls: images, aspect_ratio: "1:1", resolution: "1K", output_format: "png", num_images: 1 });

/** The first JSON object in a vision model's reply (it may wrap it in a code fence). */
function parse<T>(text: string): T {
  const a = text.indexOf("{"), b = text.lastIndexOf("}");
  if (a < 0 || b < a) throw new Error("The vision model didn't return JSON.");
  return JSON.parse(text.slice(a, b + 1)) as T;
}

async function ask(system: string, prompt: string, images: string[]): Promise<string> {
  const r = await falRun<{ output?: string }>(STEPS.vision, { model: VISION_MODEL, system_prompt: system, prompt, image_urls: images, temperature: 0, max_tokens: 1200 });
  return r.output ?? "";
}

async function readFeatures(photo: string): Promise<PetFeatures> {
  const { system, prompt } = featureReadPrompt("dog");
  const out = parse<Record<string, unknown>>(await ask(system, prompt, [photo]));
  return Object.fromEntries(FEATURE_KEYS.map((k) => [k, typeof out[k] === "string" && (out[k] as string).trim() ? (out[k] as string).trim().slice(0, 400) : NOT_VISIBLE])) as PetFeatures;
}

async function checkLikeness(photo: string, side: string, front: string, features: Partial<PetFeatures> | null): Promise<LikenessProblem[]> {
  const { system, prompt } = likenessPrompt(features);
  const out = parse<{ problems?: { feature?: string; note?: string }[] }>(await ask(system, prompt, [photo, side, front]));
  const keys: string[] = [...FEATURE_KEYS, "views"];
  return (out.problems ?? [])
    .filter((p) => p && typeof p.feature === "string" && keys.includes(p.feature) && typeof p.note === "string" && p.note.trim())
    .slice(0, 9)
    .map((p) => ({ feature: p.feature as LikenessProblem["feature"], note: p.note!.trim().slice(0, 200) }));
}
