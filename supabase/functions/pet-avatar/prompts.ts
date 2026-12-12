// Prompts copied word for word from opaw-avatar-service src/lib/petmodel.ts. Keep the two in step.
import { FEATURE_KEYS, NOT_VISIBLE, describeFeatures, type PetFeatures } from "./features.ts";

export type Species = "dog" | "cat";
export type DrawingView = "side" | "front";

const LOW_POLY = "LOW-POLY STYLE: the body built from large, smooth, simple planes; colours painted as broad soft areas with smooth gradients and soft shading. NO individual hairs, no fur strokes, no hatching, no texture lines and no ink lines inside the body. A SMOOTH, CLEAN, ROUNDED OUTLINE all round, not spiky or jagged: long or fluffy fur is shown by a fuller, rounder body, neck and tail, with at most two or three small soft tufts (on the chest and the tail tip). Smooth edges on the back, legs, belly, cheeks and ears: no zigzags, no saw-tooth fringes, no spikes anywhere. Where two colours meet, the edge is a soft smooth blend, never a jagged or zigzag line. A thin dark outline at the silhouette only.";

const MOUTH = "Mouth open in a relaxed happy smile: the dark inside of the mouth and the tongue clearly visible between the jaws, tongue resting over the lower lip";
const ONE = (species: Species) => `Exactly one ${species}: one head, one tail, four legs. Full body in frame with margin, nothing cropped. Plain pure white background, no shadow, no ground, no text.`;

export function drawingPrompt(species: Species, features: Partial<PetFeatures> | null, view: DrawingView, opts: { withStyleRef?: boolean; fixes?: string[] } = {}) {
  const look = `THIS ${species.toUpperCase()}, as read from the photo. Follow every line exactly, it overrides anything else:
${describeFeatures(features)}
Match the coat colours' exact hue and lightness: do not make them paler, darker, redder, browner or more saturated than the photo. Show the fur length through the shape, never through painted hairs or spikes: a fluffy coat gets a fuller, rounder body, neck and tail, a smooth coat a slimmer one; the outline stays smooth either way.
Both eyes are exactly the same colour unless the Eyes line says they differ.`;
  const fixes = opts.fixes?.length ? `\nThe last drawing got these wrong; fix them: ${opts.fixes.join("; ")}.` : "";
  if (view === "side") {
    return `Redraw the ${species} from the FIRST image as a low-poly 3D character from a stylised anime open-world game${opts.withStyleRef ? ", rendered exactly in the style of the SECOND image" : ""}: a clean game-model render with real ${species} proportions true to this breed (adult, not chibi, not a baby, normal-sized head), calm anime eyes. Not a sketch, not an illustration, no pencil lines.
${LOW_POLY}
${opts.withStyleRef ? `The SECOND image is only a style reference: never copy its animal, breed, colours, markings, fur or pose.\n` : ""}${look}${fixes}
POSE for building a 3D model: standing on all four legs in a STRICT SIDE PROFILE facing left, the head in profile IN LINE WITH THE BODY: the nose points left exactly like the body, only one eye visible, never turned toward the viewer. ${MOUTH}, tail held out clearly behind the body, all four legs straight, visible and separated, paws flat on the ground.
${ONE(species)}`;
  }
  return `The FIRST image is a photo of a real ${species}. The SECOND image is the finished painted 3D character of it, seen from the side. Paint the SAME character in the SAME style, with exactly the same colours, markings, fur and proportions as the SECOND image, now seen from the FRONT. Use the FIRST image for how the face, chest and front legs look from the front.
${LOW_POLY}
${look}${fixes}
POSE for building a 3D model: standing on all four legs in a STRICT FRONT VIEW, the body and head pointing straight at the viewer, the face symmetrical with both eyes and both ears fully visible, front legs straight and apart, paws flat on the ground, the same size as in the SECOND image. ${MOUTH}. The tail is hidden straight behind the body: no tail showing beside the legs or body.
${ONE(species)}`;
}

/** Feature Read: the system prompt and the prompt, for the photo. */
export function featureReadPrompt(species: Species) {
  return {
    system: `You describe a real ${species} from a photo so an artist can paint it exactly. Answer with one JSON object only, no other text.`,
    prompt: `Describe the ${species} in this photo. Keys, each a short concrete phrase (under 60 words):
"coat": the coat colours on each part of the body (head, face, back, sides, chest, belly, legs, tail), with precise colour words for hue and lightness (e.g. "deep red-copper", "pale cream", "blue-grey", "jet black"), as they look in good light;
"markings": masks, blazes, patches, spots, brindle or ticking, and where; "none" if solid;
"fur": length and texture (e.g. "short and smooth", "medium", "long, thick and fluffy double coat with a big neck ruff", "wiry", "curly");
"ears": shape and carriage, and colour if different;
"tail": shape and carriage (e.g. "curled up over the back", "straight, hanging", "long and feathery");
"eyes": the eye colour. Shadow, glare, a reflection or the camera's colour cast often make one eye look darker, greyer or a different shade from the other: that is the light, not the eyes. Shadow hides colour, so read it from the eye in the better light. Give one colour for both eyes unless they are unmistakably different colours (e.g. one bright blue and one brown in the same light); only then name each;
"nose": colour;
"tongue": colour and any dark spots or patches;
"build": body shape and leg length (e.g. "stocky and square, short legs", "lean and athletic, long legs").
Write "${NOT_VISIBLE}" for anything the photo doesn't show clearly (e.g. a closed mouth hides the tongue). Never guess from the breed what the photo doesn't show.`,
  };
}

/** Likeness Check: for the photo, the side drawing and the front drawing, in that order. */
export function likenessPrompt(features: Partial<PetFeatures> | null) {
  return {
    system: "You check painted character drawings of a real pet against its photo. You are strict about likeness and ignore style. Answer with one JSON object only, no other text.",
    prompt: `The FIRST image is a photo of a real pet. The SECOND is a painted side view of it and the THIRD a painted front view, both drawn for a 3D game.
Ignore the painted anime style, the pose, the open mouth, the lighting and the white background: those are meant to differ. In the photo, shadow or glare can make one eye look darker or a different shade: judge the eye colour from the better-lit eye, and never ask for two eye colours unless they are unmistakably different.
Compare the drawings to the photo on: ${FEATURE_KEYS.join(", ")}.${features ? `\nThe owner's description, which wins over the photo where they differ:\n${describeFeatures(features)}` : ""}
Flag only clear mistakes a pet owner would notice: a coat that is a different colour or clearly paler, darker or redder; missing or invented markings; fur clearly shorter or longer (judge it by the outline and volume: the drawings are meant to be low-poly, with smooth surfaces and no painted hairs, so never ask for more fur detail); wrong ear or tail shape; wrong eye, nose or tongue colour (e.g. spots that aren't there); a clearly different build. Also flag the two drawings disagreeing with each other, as feature "views".
Return {"problems": [{"feature": "<one of: ${FEATURE_KEYS.join(", ")}, views>", "note": "<what is wrong, short>"}]}, or {"problems": []} if it looks like the same pet.`,
  };
}
