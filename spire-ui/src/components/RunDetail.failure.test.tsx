import { cleanup, render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as api from '../api';
import * as auth from '../auth';
import { RunSocket, runPage, runView } from '../test/liveRuns';
import { queryWrapper } from '../test/queryWrapper';
import RunDetail from './RunDetail';

beforeEach(() => {
  RunSocket.sockets = [];
  vi.stubGlobal('WebSocket', RunSocket);
  vi.spyOn(api, 'getRuns').mockResolvedValue(runPage([]));
  vi.spyOn(api, 'getRunTranscript').mockResolvedValue([]);
  vi.spyOn(auth, 'isLeavingForAuth').mockReturnValue(false);
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(null);
});

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

it('shows a failure in the words the server sends', async () => {
  const run = runView({ status: 'failed', failureCause: 'AGENT_FAILED', failureDetail: 'TEST-detail', failure: {
    code: 'AGENT_FAILED', title: 'TEST title', reportedCode: null, message: 'TEST see https://vendor.example.invalid/help.',
    sessionId: 'TEST-session', requestId: null, pushed: null, agentMayHaveSpent: true } });
  vi.spyOn(api, 'getRun').mockResolvedValue(run);

  render(<MemoryRouter initialEntries={[`/runs/${encodeURIComponent(run.runId)}`]}>
    <Routes><Route path="/runs/*" element={<RunDetail />} /></Routes>
  </MemoryRouter>, { wrapper: queryWrapper() });

  const region = within(await screen.findByRole('region', { name: 'Failure' }));
  expect(region.getByText('TEST title')).toBeInTheDocument();
  expect(region.getByRole('link', { name: 'https://vendor.example.invalid/help' })).toBeInTheDocument();
  expect(region.getByRole('button', { name: 'Copy the session id' })).toBeInTheDocument();
});
