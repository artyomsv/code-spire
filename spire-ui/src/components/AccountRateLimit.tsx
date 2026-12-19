import { useQuery } from '@tanstack/react-query';
import type { ProviderView } from '../api';
import { fetchForgeApiUsage, forgeApiUsageKeys, wholeNumber } from '../forgeApiUsageApi';

/** The bucket GitHub counts ordinary API requests against. */
const REST_BUCKET = 'core';
/** The read the dashboard's shortest period makes, so the two screens share one cache entry. */
const PERIOD = '24h';

const time = (value: string): string => new Date(value).toLocaleTimeString(undefined, { timeStyle: 'short' });

/**
 * How many GitHub API requests an account has left, in GitHub's own numbers. Every row reads one shared cache entry.
 * "—" when GitHub has reported nothing for the account or the read failed: never a number that was not reported.
 * Nothing for another forge.
 */
export default function AccountRateLimit({ provider }: { provider: ProviderView }) {
  const read = useQuery({ queryKey: forgeApiUsageKeys.read(PERIOD), queryFn: () => fetchForgeApiUsage(PERIOD) });
  if (provider.type !== 'github') return null;
  const account = read.data?.accounts.find(a => a.accountIds.includes(provider.id));
  const bucket = account?.buckets.find(b => b.resource === REST_BUCKET);
  if (!bucket) return <span className="prov-sub">—</span>;
  const limit = wholeNumber(bucket.limit);
  if (bucket.stale || bucket.remaining === null) {
    return <span className="prov-sub" title="No request since the last reset">{limit} of {limit} left</span>;
  }
  return (
    <span className="prov-sub" title={`Reported ${new Date(bucket.observedAt).toLocaleString()}`}>
      {wholeNumber(bucket.remaining)} of {limit} left, resets {time(bucket.resetAt)}
    </span>
  );
}
