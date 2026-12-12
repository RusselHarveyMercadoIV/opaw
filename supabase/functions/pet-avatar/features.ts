// Copied from opaw-avatar-service src/lib/features.ts. Keep the two in step.
// Pet Features: what a Pet looks like, read from its photo (see GLOSSARY.md).
// Shared by the Model Build and the Drawing Check screen, so no server imports.

export const FEATURE_KEYS = ["coat", "markings", "fur", "ears", "tail", "eyes", "nose", "tongue", "build"] as const;
export type FeatureKey = (typeof FEATURE_KEYS)[number];
export type PetFeatures = Record<FeatureKey, string>;

/** Written for a feature the photo doesn't show; the drawing then uses a plain default. */
export const NOT_VISIBLE = "not visible";

export const FEATURE_LABELS: Record<FeatureKey, string> = {
  coat: "Coat colours",
  markings: "Markings",
  fur: "Fur",
  ears: "Ears",
  tail: "Tail",
  eyes: "Eyes",
  nose: "Nose",
  tongue: "Tongue",
  build: "Build",
};

/** Quick picks at the Drawing Check. Colours and markings are too varied for a list: free text. */
export const FEATURE_CHOICES: Partial<Record<FeatureKey, string[]>> = {
  fur: ["short and smooth", "medium length", "long", "long, thick and fluffy double coat", "wiry", "curly"],
  ears: ["pricked, standing up", "folded over at the tip", "floppy, hanging down", "small, folded back"],
  tail: ["curled up over the back", "straight, hanging down", "long and feathery", "curved up like a sickle", "short or docked"],
  tongue: ["plain pink", "blue-black", "pink with dark spots"],
};

/** What the drawing uses for a feature the photo doesn't show. */
const DEFAULTS: Partial<Record<FeatureKey, string>> = {
  tongue: "plain, solid pink with no spots or dark patches",
  tail: "the usual tail for this breed",
};

/** One line per feature for the drawing prompt; a missing or unseen feature gets its default. */
export function describeFeatures(f: Partial<PetFeatures> | null): string {
  return FEATURE_KEYS.map((k) => {
    const v = f?.[k]?.trim();
    const seen = v && v.toLowerCase() !== NOT_VISIBLE;
    const text = seen ? v : DEFAULTS[k] ?? (f ? "as usual for this breed" : "copy it exactly from the photo");
    return `- ${FEATURE_LABELS[k]}: ${text}`;
  }).join("\n");
}

/** Keeps only known features with short text: for corrections sent from the Drawing Check. */
export function cleanFeatures(input: unknown): Partial<PetFeatures> | null {
  if (!input || typeof input !== "object" || Array.isArray(input)) return null;
  const out: Partial<PetFeatures> = {};
  for (const [k, v] of Object.entries(input)) {
    if (!(FEATURE_KEYS as readonly string[]).includes(k) || typeof v !== "string") return null;
    const t = v.trim().slice(0, 400);
    if (!t) return null;
    out[k as FeatureKey] = t;
  }
  return Object.keys(out).length ? out : null;
}

/** A feature the Likeness Check found wrong in a drawing. */
export interface LikenessProblem { feature: FeatureKey | "views"; note: string }
