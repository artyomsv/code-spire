import { describe, expect, it } from 'vitest';
import { webhookPath, webhookUrl } from './SettingsWebhookRepos';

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
