import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { webhookPath, webhookUrl } from './webhookUrls';

describe('webhookPath', () => {
  it('routes by provider type and key', () => {
    expect(webhookPath({ providerType: 'github', webhookKey: 'abc123' })).toBe('/webhooks/github/abc123');
  });

  it('keeps the key verbatim (URL-safe by construction)', () => {
    expect(webhookPath({ providerType: 'github', webhookKey: 'aB_9-xY' })).toBe('/webhooks/github/aB_9-xY');
  });
});

describe('webhookUrl', () => {
  it('puts the dashboard origin in front of the path', () => {
    expect(webhookUrl({ providerType: 'github', webhookKey: 'TEST-key' }, 'https://spire.example.test')).toBe(
      'https://spire.example.test/webhooks/github/TEST-key',
    );
  });

  it('does not double the slash when the origin ends with one', () => {
    expect(webhookUrl({ providerType: 'gitlab', webhookKey: 'TEST-key' }, 'https://spire.example.test/')).toBe(
      'https://spire.example.test/webhooks/gitlab/TEST-key',
    );
  });

  it('defaults to the address the dashboard is served on', () => {
    expect(webhookUrl({ providerType: 'github', webhookKey: 'TEST-key' })).toBe(`${window.location.origin}/webhooks/github/TEST-key`);
  });
});

describe('the webhook route on the dashboard origin', () => {
  // webhookUrl offers the dashboard's own address, so every server that serves the dashboard must pass
  // /webhooks to the gateway: Vite in development, nginx when packaged.
  // Read as text: vite.config.ts belongs to the node project, which the src project cannot import.
  it('is proxied to the gateway by the Vite dev server', () => {
    const vite = readFileSync(join(process.cwd(), 'vite.config.ts'), 'utf8');
    expect(vite).toContain("'/webhooks': { target: gateway }");
  });

  it('is proxied to the gateway by the packaged nginx', () => {
    const nginx = readFileSync(join(process.cwd(), 'nginx/default.conf.template'), 'utf8');
    expect(nginx).toMatch(/location \/webhooks \{\s*proxy_pass \$spire_gateway;/);
  });
});
