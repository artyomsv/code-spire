import { useQuery } from '@tanstack/react-query';
import type { ProviderView } from '../api';
import { fetchForgeApiUsage, forgeApiUsageKeys, isPastReset, wholeNumber } from '../forgeApiUsageApi';
import { useClockTick } from '../hooks/useClockTick';

/** The bucket GitHub counts ordinary API requests against. */
const REST_BUCKET = 'core';
/** The read the dashboard's shortest period makes, so the two screens share one cache entry. */
const PERIOD = '24h';

const time = (value: string): string => new Date(value).toLocaleTimeString(undefined, { timeStyle: 'short' });

/**
 * How many GitHub API requests an account has left, in GitHub's own numbers. Every row reads one shared cache entry.
 * "—" when GitHub has reported nothing for the account or the read failed: never a number that was not reported.
 * After the bucket's reset time the whole limit is left, also when that time passes while the row is on screen.
 * Nothing for another forge, and no read for one.
 */
export default function AccountRateLimit({ provider }: { provider: ProviderView }) {
  const isGitHub = provider.type === 'github';
  const read = useQuery({
    queryKey: forgeApiUsageKeys.read(PERIOD), queryFn: () => fetchForgeApiUsage(PERIOD), enabled: isGitHub,
  });
  const account = read.data?.accounts.find(a => a.accountIds.includes(provider.id));
  const bucket = account?.buckets.find(b => b.resource === REST_BUCKET);
  // Each minute, so a number from before the reset is not kept: nothing re-reads this row when an account is refused.
  useClockTick(isGitHub && bucket !== undefined);
  if (!isGitHub) return null;
  if (!bucket) return <span className="prov-sub">—</span>;
  const limit = wholeNumber(bucket.limit);
  if (isPastReset(bucket) || bucket.remaining === null) {
    return <span className="prov-sub" title="No request since the last reset">{limit} of {limit} left</span>;
  }
  return (
    <span className="prov-sub" title={`Reported ${new Date(bucket.observedAt).toLocaleString()}`}>
      {wholeNumber(bucket.remaining)} of {limit} left, resets {time(bucket.resetAt)}
    </span>
  );
}
