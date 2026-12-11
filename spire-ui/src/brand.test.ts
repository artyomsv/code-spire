import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';

describe('the product name', () => {
  it('is the browser tab title', () => {
    const page = readFileSync(join(process.cwd(), 'index.html'), 'utf8');
    expect(new DOMParser().parseFromString(page, 'text/html').title).toBe('spired');
  });
});
