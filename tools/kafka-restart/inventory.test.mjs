import assert from 'node:assert/strict';
import { basename } from 'node:path';
import { readFileSync, readdirSync } from 'node:fs';
import { test } from 'node:test';

const root = new URL('../../', import.meta.url);
const read = path => readFileSync(new URL(path, root), 'utf8');
const runbook = read('docs/factory/KAFKA-RESTART-ACCEPTANCE.md');

// Read the block mappings used by the four production mp.messaging sections.
// Profile overrides and nested dead-letter topics are not channel declarations.
function declarations(service) {
  const base = `spire-${service}/src/main/`;
  const yaml = read(base + 'resources/application.yml');
  const channels = new Map();
  const parents = [];
  for (const line of yaml.split(/\r?\n/)) {
    if (/^\s*(#|$)/.test(line)) continue;
    const [, spaces, key, value] = line.match(/^( *)([^:]+):\s*(.*?)\s*(?:#.*)?$/) ?? [];
    if (!key) continue;
    while (parents.length && parents.at(-1).indent >= spaces.length) parents.pop();
    parents.push({ indent: spaces.length, key });
    const [mp, messaging, direction, channel, field] = parents.map(p => p.key);
    if (mp !== 'mp' || messaging !== 'messaging' || !['incoming', 'outgoing'].includes(direction)) continue;
    const id = [service, direction, channel].join(' ');
    if (parents.length === 4) {
      assert(!channels.has(id), `duplicate declaration ${id}`);
      channels.set(id, { bindings: [] });
    }
    if (parents.length === 5 && ['topic', 'enabled', 'connector'].includes(field)) channels.get(id)[field] = value;
  }
  assert(channels.size, `no declarations in ${base}`);
  const java = base + 'java/';
  for (const file of readdirSync(new URL(java, root), { recursive: true })) {
    if (!file.endsWith('.java')) continue;
    const annotations = read(java + file).matchAll(/@(Incoming|Channel)\("([^"]+)"\)/g);
    for (const [, annotation, channel] of annotations) {
      const direction = annotation === 'Incoming' ? 'incoming' : 'outgoing';
      const id = [service, direction, channel].join(' ');
      assert(channels.has(id), `undeclared binding ${id}`);
      channels.get(id).bindings.push(basename(file, '.java'));
    }
  }
  return Array.from(channels, ([id, { topic, connector, enabled, bindings }]) => {
    assert.equal(connector, 'smallrye-kafka', id);
    assert(topic && bindings.length, `missing topic or binding for ${id}`);
    return [id, topic, enabled ?? 'true', bindings.sort().join(', ')].join(' / ');
  });
}

const expected = ['gateway', 'orchestrator', 'review-worker', 'run-worker'].flatMap(declarations).sort();

function inventory(markdown) {
  const table = markdown.split('<!-- channels -->')[1].split('<!-- end channels -->')[0];
  return table.trim().split(/\r?\n/).slice(2).map(line => {
    const cells = line.split('|').slice(1, -1).map(cell => cell.trim());
    assert.equal(cells.length, 9, line);
    assert(cells.every(Boolean), line);
    const [service, direction, channel, topic, enabled, bindings] = cells;
    return [[service, direction, channel].join(' '), topic, enabled, bindings].join(' / ');
  }).sort();
}

test('each Kafka declaration has exactly one live acceptance row with its Java bindings', () => {
  assert.deepEqual(inventory(runbook), expected);
});

test('removing a gateway row or adding a stale row breaks coverage', () => {
  const row = runbook.match(/^\| gateway \| outgoing .*\n/m)[0];
  for (const replacement of ['', row + row.replace('gateway', 'retired')]) {
    assert.notDeepEqual(inventory(runbook.replace(row, replacement)), expected);
  }
});
