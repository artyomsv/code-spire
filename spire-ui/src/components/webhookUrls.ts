import type { WebhookRepoView } from '../api';

// Kept apart from the screens that show them, so a shared field imports no screen.

/** The gateway path a delivery is routed on. Prefix with the public webhook base to build the payload URL. */
export function webhookPath(w: Pick<WebhookRepoView, 'providerType' | 'webhookKey'>): string {
  return `/webhooks/${w.providerType}/${w.webhookKey}`;
}

/**
 * The full payload URL on this dashboard's own address. The dashboard reverse-proxies /webhooks to
 * the gateway (deploy/README.md), so its origin is the webhook base unless forges reach the product
 * on another address, such as a tunnel; the path alone stays on offer for that case.
 */
export function webhookUrl(
  w: Pick<WebhookRepoView, 'providerType' | 'webhookKey'>,
  origin: string = window.location.origin,
): string {
  return `${origin.replace(/\/+$/, '')}${webhookPath(w)}`;
}
