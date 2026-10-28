// Three-way comparison of JSON values for the conflict view.
// Objects are compared field by field; arrays and primitives are compared as a whole, so a
// merge never splices two people's edits into the same array.

/** @typedef {{path: string, segments: string[]}} FieldPath */

const MISSING = undefined;

/** Flattens to Map<pathKey, {segments, json}> where json is the leaf serialised (undefined when absent). */
function flatten(value, segments = [], out = new Map()) {
  if (value !== null && typeof value === 'object' && !Array.isArray(value) && Object.keys(value).length > 0) {
    for (const [k, v] of Object.entries(value)) flatten(v, [...segments, k], out);
  } else {
    out.set(JSON.stringify(segments), { segments, json: JSON.stringify(value) });
  }
  return out;
}

const label = (segments) => (segments.length ? segments.join('.') : '(whole document)');

/**
 * @returns {{conflicts: FieldPath[], theirsOnly: FieldPath[], mineOnly: FieldPath[]}}
 *   conflicts: both sides changed the field differently since base
 */
export function threeWay(base, theirs, mine) {
  const b = flatten(base), t = flatten(theirs), m = flatten(mine);
  const keys = new Set([...b.keys(), ...t.keys(), ...m.keys()]);
  const result = { conflicts: [], theirsOnly: [], mineOnly: [] };
  for (const key of [...keys].sort()) {
    const segments = (b.get(key) || t.get(key) || m.get(key)).segments;
    const bv = b.get(key)?.json, tv = t.get(key)?.json, mv = m.get(key)?.json;
    const theyChanged = tv !== bv, iChanged = mv !== bv;
    const entry = { path: label(segments), segments };
    if (theyChanged && iChanged && tv !== mv) result.conflicts.push(entry);
    else if (theyChanged && !iChanged) result.theirsOnly.push(entry);
    else if (iChanged && !theyChanged) result.mineOnly.push(entry);
  }
  return result;
}

/** Theirs plus every field only I changed. Conflicting fields keep their value for the user to decide. */
export function autoMerge(base, theirs, mine) {
  const { mineOnly } = threeWay(base, theirs, mine);
  const merged = structuredClone(theirs);
  const m = flatten(mine);
  // Removals first, then sets (shallow paths before deep ones), so replacing an object with a value works.
  const ordered = [...mineOnly].sort((x, y) => {
    const xr = m.get(JSON.stringify(x.segments))?.json === MISSING ? 0 : 1;
    const yr = m.get(JSON.stringify(y.segments))?.json === MISSING ? 0 : 1;
    return xr - yr || x.segments.length - y.segments.length;
  });
  let root = merged;
  for (const { segments } of ordered) {
    const leaf = m.get(JSON.stringify(segments));
    const value = leaf?.json === MISSING ? MISSING : JSON.parse(leaf.json);
    if (segments.length === 0) {
      root = value;
      continue;
    }
    let node = root;
    for (const s of segments.slice(0, -1)) {
      if (node[s] === null || typeof node[s] !== 'object' || Array.isArray(node[s])) node[s] = {};
      node = node[s];
    }
    const last = segments[segments.length - 1];
    if (value === MISSING) delete node[last];
    else node[last] = value;
  }
  return root;
}
