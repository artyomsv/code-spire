import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from './api';
import * as auth from './auth';
import { useRunsPage } from './useRunsPage';
import { RunSocket, runPage, runRow } from './test/liveRuns';
import { queryWrapper } from './test/queryWrapper';

const onPage = runRow({ runId: 'run::github:TEST-WS/app:a:1' });
const elsewhere = runRow({ runId: 'run::github:TEST-WS/app:b:1' });
const FIRST = { status: '', kind: '', offset: 0 };

beforeEach(() => {
  RunSocket.sockets = [];
  vi.stubGlobal('WebSocket', RunSocket);
  vi.spyOn(api, 'getRuns').mockResolvedValue(runPage([onPage]));
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(null);
  vi.spyOn(auth, 'isLeavingForAuth').mockReturnValue(false);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('a page of runs', () => {
  it('asks the server for the page and its filters, and opens the runs feed', async () => {
    const { result } = renderHook(() => useRunsPage({ status: 'failed', kind: 'FIX', offset: 50 }), { wrapper: queryWrapper() });

    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(api.getRuns).toHaveBeenCalledExactlyOnceWith({ status: 'failed', kind: 'FIX', offset: 50, limit: 50 });
    expect(result.current.page?.items).toEqual([onPage]);
    expect(new URL(RunSocket.latest.url).pathname).toBe('/api/ws/runs');
  });

  // The server decides which page a changed run lands on, so a row for a run not on this page still re-reads it.
  it('re-reads the page on a row for a run it does not hold', async () => {
    const { result } = renderHook(() => useRunsPage(FIRST), { wrapper: queryWrapper() });
    await waitFor(() => expect(result.current.loading).toBe(false));
    vi.mocked(api.getRuns).mockResolvedValue(runPage([elsewhere, onPage]));

    RunSocket.push(elsewhere);

    await waitFor(() => expect(result.current.page?.items).toEqual([elsewhere, onPage]));
    expect(api.getRuns).toHaveBeenCalledTimes(2);
  });

  // The server sends nothing on open, and a socket that was down missed its rows.
  it('re-reads the page on every open', async () => {
    const { result } = renderHook(() => useRunsPage(FIRST), { wrapper: queryWrapper() });
    await waitFor(() => expect(result.current.loading).toBe(false));

    RunSocket.open();

    await waitFor(() => expect(api.getRuns).toHaveBeenCalledTimes(2));
  });

  it('keeps the previous page on screen while the next one is read, with no total for it yet', async () => {
    const { result, rerender } = renderHook((params) => useRunsPage(params), { wrapper: queryWrapper(), initialProps: FIRST });
    await waitFor(() => expect(result.current.settledTotal).toBe(1));
    vi.mocked(api.getRuns).mockReturnValue(new Promise(() => {}));

    rerender({ ...FIRST, offset: 50 });

    expect(result.current.page?.items).toEqual([onPage]);
    expect(result.current.settledTotal).toBeUndefined();
  });

  it('reports a failed read', async () => {
    vi.mocked(api.getRuns).mockRejectedValue(new Error('TEST-unavailable'));
    const { result } = renderHook(() => useRunsPage(FIRST), { wrapper: queryWrapper() });

    await waitFor(() => expect(result.current.error).toBe('TEST-unavailable'));
    expect(result.current.loading).toBe(false);
  });

  it('says nothing of a failed read while logging out', async () => {
    vi.mocked(auth.isLeavingForAuth).mockReturnValue(true);
    vi.mocked(api.getRuns).mockRejectedValue(new Error('TEST-logout'));
    const { result } = renderHook(() => useRunsPage(FIRST), { wrapper: queryWrapper() });

    await act(async () => {});
    expect(result.current.error).toBeNull();
  });
});
