// Turns a Pet Model so it faces +Z, the way the Skeleton fitting expects a four-legged pet.
// Tripo's multi-view model can come out facing sideways (+X), and the fitting then takes the
// front legs for the left legs and the back legs for the right ones.
// Ported from opaw-avatar-service src/lib/glbface.ts (Node Buffer → DataView). Keep the two in step.

type Gltf = {
  nodes?: { mesh?: number; children?: number[]; matrix?: number[]; translation?: number[]; rotation?: number[]; scale?: number[] }[];
  meshes?: { primitives: { attributes: Record<string, number> }[] }[];
  accessors?: { bufferView?: number; byteOffset?: number; count: number; componentType: number; type: string; min?: number[]; max?: number[] }[];
  bufferViews?: { byteOffset?: number; byteStride?: number }[];
};

const FLOAT = 5126;
const MAGIC = 0x46546c67;

function chunks(glb: Uint8Array) {
  const view = new DataView(glb.buffer, glb.byteOffset, glb.byteLength);
  if (glb.byteLength < 20 || view.getUint32(0, true) !== MAGIC) throw new Error("Not a GLB file.");
  const jsonLen = view.getUint32(12, true);
  const json = JSON.parse(new TextDecoder().decode(glb.subarray(20, 20 + jsonLen))) as Gltf;
  const binStart = 20 + jsonLen + 8;
  const binLen = glb.byteLength > binStart ? view.getUint32(20 + jsonLen, true) : 0;
  return { json, bin: glb.slice(binStart, binStart + binLen) };
}

function pack(json: Gltf, bin: Uint8Array): Uint8Array {
  let text = new TextEncoder().encode(JSON.stringify(json));
  if (text.length % 4) {
    const padded = new Uint8Array(text.length + (4 - (text.length % 4))).fill(0x20);
    padded.set(text);
    text = padded;
  }
  const out = new Uint8Array(12 + 8 + text.length + 8 + bin.length);
  const view = new DataView(out.buffer);
  view.setUint32(0, MAGIC, true); view.setUint32(4, 2, true); view.setUint32(8, out.length, true);
  view.setUint32(12, text.length, true); view.setUint32(16, 0x4e4f534a, true);
  out.set(text, 20);
  view.setUint32(20 + text.length, bin.length, true); view.setUint32(24 + text.length, 0x004e4942, true);
  out.set(bin, 28 + text.length);
  return out;
}

/** Each float VEC3 accessor once, as offset, stride and count into the binary chunk. */
function vec3s(json: Gltf, attr: string) {
  const seen = new Set<number>(), out: { acc: number; off: number; stride: number; count: number }[] = [];
  for (const m of json.meshes ?? []) for (const p of m.primitives) {
    const a = p.attributes[attr];
    if (a === undefined || seen.has(a)) continue;
    seen.add(a);
    const acc = json.accessors![a];
    if (acc.componentType !== FLOAT || acc.type !== "VEC3" || acc.bufferView === undefined) continue;
    const bv = json.bufferViews![acc.bufferView];
    out.push({ acc: a, off: (bv.byteOffset ?? 0) + (acc.byteOffset ?? 0), stride: bv.byteStride ?? 12, count: acc.count });
  }
  return out;
}

/**
 * Which way the head points: along the longer of X and Z, the end whose top reaches higher
 * (the ears stand above the back and the tail). null when there's no clear answer.
 */
export function headDirection(points: Float32Array): "+x" | "-x" | "+z" | "-z" | null {
  let x0 = Infinity, x1 = -Infinity, z0 = Infinity, z1 = -Infinity;
  for (let i = 0; i < points.length; i += 3) {
    x0 = Math.min(x0, points[i]); x1 = Math.max(x1, points[i]);
    z0 = Math.min(z0, points[i + 2]); z1 = Math.max(z1, points[i + 2]);
  }
  const alongX = x1 - x0 >= z1 - z0;
  const [lo, hi] = alongX ? [x0, x1] : [z0, z1];
  const [w0, w1] = alongX ? [z0, z1] : [x0, x1];
  if (hi - lo < (w1 - w0) * 1.2) return null;
  const third = (hi - lo) / 3;
  let topLo = -Infinity, topHi = -Infinity;
  for (let i = 0; i < points.length; i += 3) {
    const v = alongX ? points[i] : points[i + 2], y = points[i + 1];
    if (v < lo + third) topLo = Math.max(topLo, y);
    else if (v > hi - third) topHi = Math.max(topHi, y);
  }
  if (topLo === topHi) return null;
  return `${topHi > topLo ? "+" : "-"}${alongX ? "x" : "z"}` as "+x";
}

/** The model turned about the up axis so the head points +Z, or null if it already does (or can't tell). */
export function faceForward(glb: Uint8Array): Uint8Array | null {
  let parsed: ReturnType<typeof chunks>;
  try { parsed = chunks(glb); } catch { return null; }
  const { json, bin } = parsed;
  if ((json.nodes ?? []).some((n) => n.matrix || n.rotation || n.translation || n.scale)) return null;
  const pos = vec3s(json, "POSITION");
  if (!pos.length) return null;
  const view = new DataView(bin.buffer, bin.byteOffset, bin.byteLength);
  const all: number[] = [];
  for (const p of pos) for (let i = 0; i < p.count; i++) {
    const o = p.off + i * p.stride;
    all.push(view.getFloat32(o, true), view.getFloat32(o + 4, true), view.getFloat32(o + 8, true));
  }
  const dir = headDirection(new Float32Array(all));
  if (!dir || dir === "+z") return null;
  // (x, z) → head along +Z: +x turns by -90°, -x by +90°, -z by 180°.
  const turn = dir === "+x" ? (x: number, z: number) => [-z, x] : dir === "-x" ? (x: number, z: number) => [z, -x] : (x: number, z: number) => [-x, -z];
  for (const list of [pos, vec3s(json, "NORMAL")]) for (const p of list) {
    const min = [Infinity, Infinity, Infinity], max = [-Infinity, -Infinity, -Infinity];
    for (let i = 0; i < p.count; i++) {
      const o = p.off + i * p.stride;
      const [x, z] = turn(view.getFloat32(o, true), view.getFloat32(o + 8, true));
      view.setFloat32(o, x, true); view.setFloat32(o + 8, z, true);
      const v = [x, view.getFloat32(o + 4, true), z];
      for (let k = 0; k < 3; k++) { min[k] = Math.min(min[k], v[k]); max[k] = Math.max(max[k], v[k]); }
    }
    const acc = json.accessors![p.acc];
    if (acc.min) acc.min = min;
    if (acc.max) acc.max = max;
  }
  return pack(json, bin);
}
