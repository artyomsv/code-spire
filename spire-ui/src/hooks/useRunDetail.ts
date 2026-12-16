import { useQuery, useQueryClient } from '@tanstack/react-query';
import { getRun } from '../api';
import { isLeavingForAuth } from '../auth';
import { invalidateLive } from '../liveCache';
import { isRunEntry } from '../useRunsPage';
import { useLiveSocket } from './useLiveSocket';

/** One run's detail, keyed on its id so a read for another run can never land here. */
export const runKey = (runId: string) => ['run', runId] as const;

/**
 * One run, read over REST and read again whenever the runs feed mentions it. A feed row is a list row and lacks the
 * detail's fields, so it is a notice to re-read rather than data to show. The feed sends nothing on open and a socket
 * that was down missed its rows, so every open re-reads the run.
 */
export function useRunDetail(runId: string) {
  const client = useQueryClient();
  const query = useQuery({ queryKey: runKey(runId), queryFn: () => getRun(runId) });

  useLiveSocket({
    path: '/api/ws/runs',
    onOpen: () => void invalidateLive(client, runKey(runId)),
    onFrame: (frame) => {
      if (isRunEntry(frame) && frame.runId === runId) void invalidateLive(client, runKey(runId));
    },
  });

  const error = query.error && !isLeavingForAuth() ? query.error.message || 'Failed to load run' : null;
  return { run: query.data ?? null, loading: query.data === undefined && error === null, error };
}
