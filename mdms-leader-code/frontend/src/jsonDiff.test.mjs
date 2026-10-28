import { test } from 'node:test';
import assert from 'node:assert/strict';
import { threeWay, autoMerge } from './jsonDiff.js';

const base = { code: 'CO', name: 'Old', validMaxAge: 1800, cycles: [{ id: 1 }], dash: { a: '/x', b: '/y' } };

test('classifies their changes, my changes and real conflicts', () => {
  const theirs = { ...base, name: 'Theirs', validMaxAge: 1700 };
  const mine = { ...base, name: 'Mine', cycles: [{ id: 1 }, { id: 2 }] };
  const r = threeWay(base, theirs, mine);
  assert.deepEqual(r.conflicts.map((p) => p.path), ['name']);
  assert.deepEqual(r.theirsOnly.map((p) => p.path), ['validMaxAge']);
  assert.deepEqual(r.mineOnly.map((p) => p.path), ['cycles']);
});

test('same change on both sides is not a conflict', () => {
  const both = { ...base, name: 'Same' };
  const r = threeWay(base, both, both);
  assert.equal(r.conflicts.length + r.theirsOnly.length + r.mineOnly.length, 0);
});

test('auto-merge keeps theirs, applies mine-only, leaves conflicts as theirs', () => {
  const theirs = { ...base, name: 'Theirs', validMaxAge: 1700, dash: { a: '/x', b: '/z' } };
  const mine = { ...base, name: 'Mine', cycles: [], dash: { a: '/new', b: '/y' } };
  const merged = autoMerge(base, theirs, mine);
  assert.deepEqual(merged, { code: 'CO', name: 'Theirs', validMaxAge: 1700, cycles: [], dash: { a: '/new', b: '/z' } });
});

test('auto-merge applies my removals and replacing an object with a value', () => {
  const theirs = { ...base, name: 'Theirs' };
  const mine = { code: 'CO', name: 'Old', validMaxAge: 1800, cycles: [{ id: 1 }], dash: 'none' };
  const merged = autoMerge(base, theirs, mine);
  assert.deepEqual(merged, { code: 'CO', name: 'Theirs', validMaxAge: 1800, cycles: [{ id: 1 }], dash: 'none' });
});
