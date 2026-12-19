import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { useSearchParams } from 'react-router';
import {
  dashboardKeys, fetchDashboard, parseScope, PERIODS, scopeParam,
  type DashboardPeriod, type DashboardScope,
} from '../../dashboardApi';
import { fetchForgeApiUsage, forgeApiUsageKeys } from '../../forgeApiUsageApi';
import { invalidateLive } from '../../liveCache';
import { fetchUsage, usageKey } from '../../usageApi';

const DEFAULT_PERIOD: DashboardPeriod = '30d';

function isPeriod(value: string | null): value is DashboardPeriod {
  return value !== null && (PERIODS as readonly string[]).includes(value);
}

export interface DashboardChoice { period?: DashboardPeriod; scope?: DashboardScope | null }

/** Period and repository live in the address, so Back, a reload and a shared link all show the same view. */
export function useDashboardParams() {
  const [params, setParams] = useSearchParams();
  const raw = params.get('period');
  const period: DashboardPeriod = isPeriod(raw) ? raw : DEFAULT_PERIOD;
  const scope = parseScope(params.get('repo'));
  const update = (next: DashboardChoice) => {
    const out = new URLSearchParams(params);
    if (next.period) out.set('period', next.period);
    if (next.scope === null) out.delete('repo');
    if (next.scope) out.set('repo', scopeParam(next.scope));
    setParams(out);
  };
  return { period, scope, update };
}

/** Who asks: the read waits until the session is known, so it is never served under another person's key. */
export interface DashboardReader { user: string | null; known: boolean }

/**
 * The dashboard's reads and Refresh. The GitHub requests follow the period and never the repository: a rate limit
 * belongs to an account, not to a repository. Live without polling: `useReviewChanges` (mounted once in App) re-reads all three
 * when a review changes, which is when charges are written for reviews.
 */
export function useDashboardData(period: DashboardPeriod, scope: DashboardScope | null, reader: DashboardReader) {
  const client = useQueryClient();
  const usage = useQuery({ queryKey: usageKey, queryFn: fetchUsage });
  const read = useQuery({
    queryKey: dashboardKeys.read(period, scope, reader.user),
    queryFn: () => fetchDashboard(period, scope),
    // An admin's cached answer holds the author ranking; until the session says who this is, read nothing.
    enabled: reader.known,
    placeholderData: keepPreviousData,
  });
  const forgeRequests = useQuery({
    queryKey: forgeApiUsageKeys.read(period),
    queryFn: () => fetchForgeApiUsage(period),
    placeholderData: keepPreviousData,
  });
  const refresh = () => {
    void invalidateLive(client, usageKey);
    void client.invalidateQueries({ queryKey: forgeApiUsageKeys.all });
    // A prefix: every period and repository read so far, so switching back shows fresh numbers too.
    void client.invalidateQueries({ queryKey: dashboardKeys.all });
  };
  return { usage, read, forgeRequests, refresh,
    isFetching: read.isFetching || usage.isFetching || forgeRequests.isFetching };
}
