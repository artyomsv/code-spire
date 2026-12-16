import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { compareVersions, type ChangelogFile } from './whatsNew';

// Read with node:fs, not an import: the test must see the bytes the release step wrote.
const TEXT = readFileSync(join(process.cwd(), 'src', 'changelog', 'releases.json'), 'utf8');

const TYPES = ['added', 'changed', 'deprecated', 'removed', 'fixed', 'security'];

describe('releases.json', () => {
  it('the real releases.json parses and is newest first', () => {
    expect(TEXT.length).toBeGreaterThan(0);
    const file = JSON.parse(TEXT) as ChangelogFile;
    expect(Array.isArray(file.releases)).toBe(true);
    for (const release of file.releases) {
      expect(compareVersions(release.version, release.version)).toBe(0);
      expect(release.date).toMatch(/^\d{4}-\d{2}-\d{2}$/);
      for (const entry of release.entries) {
        expect(TYPES).toContain(entry.type);
        expect(entry.headline.length).toBeGreaterThan(0);
        expect(Array.isArray(entry.refs)).toBe(true);
      }
    }
    for (let i = 0; i + 1 < file.releases.length; i++) {
      expect(compareVersions(file.releases[i].version, file.releases[i + 1].version)).toBeGreaterThan(0);
    }
  });
});
