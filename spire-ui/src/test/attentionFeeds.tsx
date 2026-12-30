import { render, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, vi } from 'vitest';
import AttentionBell from '../components/AttentionBell';
import type { AttentionItem } from '../api';
import { queryWrapper } from './queryWrapper';

export const warning: AttentionItem = {
  code: 'DLQ_PENDING',
  severity: 'WARNING',
  subject: null,
  message: '2 message(s) failed processing and are waiting in the dead-letter queue.',
  action: '/settings/dlq',
  dismiss: null,
};

/**
 * A stand-in for the browser's WebSocket, keyed by the path it was opened on, so a test can push a
 * frame down one feed and leave the other alone — the merge behaviour depends on the two being
 * independent.
 */
export class FakeSocket {
  static open = new Map<string, FakeSocket>();

  onopen: (() => void) | null = null;
  onmessage: ((ev: { data: string }) => void) | null = null;
  /** A browser always passes the close event; the shared socket hook reads its code. */
  onclose: ((ev: { code: number; reason: string }) => void) | null = null;
  onerror: (() => void) | null = null;
  closed = false;

  constructor(public url: string) {
    FakeSocket.open.set(FakeSocket.pathOf(url), this);
  }

  close() {
    this.closed = true;
    this.onclose?.({ code: 1005, reason: '' });
  }

  static pathOf(url: string): string {
    return new URL(url).pathname;
  }

  /** Deliver a condition list, as the server does on connect and on every change. */
  static push(path: string, rows: AttentionItem[]) {
    FakeSocket.open.get(path)?.onmessage?.({ data: JSON.stringify(rows) });
  }

  static drop(path: string) {
    FakeSocket.open.get(path)?.onclose?.({ code: 1006, reason: '' });
  }
}

export const ORCHESTRATOR = '/api/ws/attention';
export const GATEWAY = '/gw/ws/webhook-attention';

export const renderBell = () =>
  render(
    <MemoryRouter>
      <AttentionBell />
    </MemoryRouter>,
    { wrapper: queryWrapper() },
  );

/** Both feeds connected and reporting, which is the precondition for most assertions below. */
export async function renderWithFeeds(orchestrator: AttentionItem[], gateway: AttentionItem[]) {
  const rendered = renderBell();
  await waitFor(() => expect(FakeSocket.open.size).toBe(2));
  FakeSocket.push(ORCHESTRATOR, orchestrator);
  FakeSocket.push(GATEWAY, gateway);
  return rendered;
}

export function setupFeeds() {
  beforeEach(() => {
    FakeSocket.open.clear();
    vi.stubGlobal('WebSocket', FakeSocket);
    vi.stubGlobal('fetch', vi.fn(() => Promise.resolve({ ok: true } as Response)));
  });
  afterEach(() => vi.unstubAllGlobals());
}
