import type { WebhookRepoView } from '../api';
import CopyField from './CopyField';
import { webhookPath, webhookUrl } from './webhookUrls';

/**
 * The payload URL two ways: whole, on this dashboard's address, and as the path alone for a forge
 * that reaches the product on another address (a tunnel, a separate public host).
 */
export default function WebhookUrlFields({ repo }: { repo: Pick<WebhookRepoView, 'providerType' | 'webhookKey'> }) {
  return (
    <>
      <CopyField
        label="Payload URL"
        value={webhookUrl(repo)}
        hint="Built from this dashboard’s address. The forge must reach this address."
      />
      <CopyField
        label="Path only"
        value={webhookPath(repo)}
        hint="If the forge reaches this product on another address (e.g. a tunnel), put that address in front of this path."
      />
    </>
  );
}
