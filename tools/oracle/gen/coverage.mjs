// Counts what the goldens contain: values per event type and item type, where an item type was seen, and which fields of
// the view never have a value.
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { ITEMS, SPEC } from '../lib/view.mjs';
import { read } from './recorded.mjs';

function* generatedValues(dir) {
  for (const name of readdirSync(dir)) {
    for (const line of readFileSync(join(dir, name), 'utf8').split('\n')) {
      if (/^[VL] /.test(line)) yield JSON.parse(line.slice(2));
      if (line.startsWith('H ')) yield JSON.parse(line.slice(2));
    }
  }
}

function* recordedValues(fixtures, dir) {
  const done = new Set();
  for (const name of readdirSync(dir)) {
    for (const line of readFileSync(join(dir, name), 'utf8').split('\n')) {
      if (!line.startsWith('S ')) continue;
      const { recording, socket, request } = JSON.parse(line.slice(2));
      if (done.has(`${recording}/${socket}/${request}`)) continue;
      done.add(`${recording}/${socket}/${request}`);
      yield* read(join(fixtures, recording)).subscriptions.find((s) => s.socket === socket && s.request === request).values;
    }
  }
}

export function coverage(fixtures, out) {
  const events = {}, items = {}, itemsInSnapshots = {}, itemsInPages = {}, shell = {};
  let unknownEvents = 0, unknownItems = 0;
  const add = (into, key) => { into[key] = (into[key] ?? 0) + 1; };
  const count = (value) => {
    if (value.kind === 'event') {
      add(events, value.event.type);
      if (value.event.type === 'turn-item.updated') add(items, value.event.payload.type);
    } else if (value.kind === 'snapshot' && value.projection !== undefined) {
      const seen = new Map([...value.projection.turnItems, ...value.projection.visibleTurnItems.map((r) => r.item)].map((i) => [i.id, i.type]));
      for (const type of seen.values()) add(itemsInSnapshots, type);
    } else if (Array.isArray(value.items)) for (const r of value.items) add(itemsInPages, r.item.type);
    else if (value.kind !== undefined) add(shell, value.resolvedRepositoryIdentityRoots === undefined ? value.kind : 'snapshot (enrichment)');
  };
  for (const value of generatedValues(join(out, 'thread'))) count(value);
  for (const value of generatedValues(join(out, 'shell'))) count(value);
  for (const value of recordedValues(fixtures, join(out, 'recorded'))) count(value);
  for (const key of Object.keys(events)) if (key === 'thread.levitated' || key === 'cosmic.ray') { unknownEvents += events[key]; delete events[key]; }
  for (const key of Object.keys(items)) if (ITEMS[key] === undefined) { unknownItems += items[key]; delete items[key]; }
  return { events, items, itemsInSnapshots, itemsInPages, shellAndMarkers: shell, unknownEvents, unknownItems, viewFieldsWithoutValue: emptyFields(out) };
}

/** A field of the view that no golden ever fills is a field no golden checks. */
function emptyFields(out) {
  const seen = new Set();
  const walk = (name, entity) => { for (const key of Object.keys(entity ?? {})) seen.add(`${name}.${key}`); };
  const visit = (dir, shell) => {
    for (const name of readdirSync(join(out, dir))) {
      for (const line of readFileSync(join(out, dir, name), 'utf8').split('\n')) {
        if (!line.startsWith('C ')) continue;
        const { view } = JSON.parse(line.slice(2));
        for (const [key, value] of Object.entries(view)) {
          if (key === 'thread') walk('thread', value);
          else if (Array.isArray(value)) for (const e of value) if (typeof e === 'object') walk(key === 'items' ? `item ${e.type}` : shell && key === 'threads' ? 'shellThread' : shell && key === 'projects' ? 'shellProject' : key, e);
        }
      }
    }
  };
  visit('thread', false);
  visit('shell', true);
  const names = (spec) => spec.map((entry) => (typeof entry === 'string' ? entry : entry[0]));
  const wanted = Object.entries(SPEC).filter(([key]) => !['item', 'items', 'row'].includes(key)).flatMap(([key, spec]) => names(spec).map((f) => `${key}.${f}`));
  for (const [type, spec] of Object.entries(ITEMS)) wanted.push(...names(spec).map((f) => `item ${type}.${f}`));
  return wanted.filter((field) => !seen.has(field));
}
