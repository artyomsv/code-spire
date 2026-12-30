import { act, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import AttentionBell from './AttentionBell';
import type { AttentionItem } from '../api';
import { queryWrapper } from '../test/queryWrapper';

const blocking: AttentionItem = {
  code: 'LLM_DEFAULT_MISSING',
  severity: 'BLOCKING',
  subject: null,
  message: 'No enabled LLM provider is marked as the default, so no review can run.',
  action: '/settings/ai-providers',
  dismiss: null,
};

const warning: AttentionItem = {
  code: 'DLQ_PENDING',
  severity: 'WARNING',
  subject: null,
  message: '2 message(s) failed processing and are waiting in the dead-letter queue.',
  action: '/settings/dlq',
  dismiss: null,
};

const failed: AttentionItem = {
  code: 'REVIEW_FAILED',
  severity: 'WARNING',
  subject: 'TEST-WS/TEST-REPO#1',
  message: 'This review failed.',
  action: '/r/TEST-WS/TEST-REPO/1',
  dismiss: '/api/reviews/TEST-WS/TEST-REPO/1/attention-ack',
};

/**
 * A stand-in for the browser's WebSocket, keyed by the path it was opened on, so a test can push a
 * frame down one feed and leave the other alone — the merge behaviour depends on the two being
 * independent.
 */
class FakeSocket {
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

/** What a test reads from a `setInterval` or `clearInterval` spy: the arguments and the returned timer id. */
interface TimerSpy {
  mock: { calls: unknown[][]; results: { value: unknown }[] };
}

const ORCHESTRATOR = '/api/ws/attention';
const GATEWAY = '/gw/ws/webhook-attention';

const renderBell = () =>
  render(
    <MemoryRouter>
      <AttentionBell />
    </MemoryRouter>,
    { wrapper: queryWrapper() },
  );

/** Both feeds connected and reporting, which is the precondition for most assertions below. */
async function renderWithFeeds(orchestrator: AttentionItem[], gateway: AttentionItem[]) {
  const rendered = renderBell();
  await waitFor(() => expect(FakeSocket.open.size).toBe(2));
  FakeSocket.push(ORCHESTRATOR, orchestrator);
  FakeSocket.push(GATEWAY, gateway);
  return rendered;
}

describe('AttentionBell', () => {
  beforeEach(() => {
    FakeSocket.open.clear();
    vi.stubGlobal('WebSocket', FakeSocket);
    vi.stubGlobal('fetch', vi.fn(() => Promise.resolve({ ok: true } as Response)));
  });
  afterEach(() => vi.unstubAllGlobals());

  it('drops open and expired workflow alerts on the next attention frame after closure', async () => {
    await renderWithFeeds([
      { ...warning, code: 'WORK_APPROVAL_OPEN', subject: 'TEST-41', action: '/approvals' },
      { ...warning, code: 'WORK_APPROVAL_EXPIRED', subject: 'TEST-42', action: '/work-items/TEST-item' },
    ], []);
    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('2'));
    FakeSocket.push(ORCHESTRATOR, []);
    await waitFor(() => expect(screen.queryByTestId('attention-count')).toBeNull());
  });

  /**
   * A socket that has not answered yet is not a socket that has failed. Treating the two alike made
   * every page load flash "2" in blocking red — one synthesized row per feed — until the sockets
   * opened, and would have shown it indefinitely had a service been slow to accept. Nothing has been
   * established before the first frame, so the panel must claim nothing.
   */
  it('shows no badge while the sockets are still connecting', async () => {
    renderBell();
    await waitFor(() => expect(FakeSocket.open.size).toBe(2));

    // Both sockets open, neither has delivered a frame — the exact moment that used to show a
    // false blocking alarm.
    expect(screen.queryByTestId('attention-count')).toBeNull();
    expect(screen.getByTestId('attention-toggle')).toHaveAttribute(
      'aria-label',
      'Nothing needs attention',
    );
  });

  /** But a socket that genuinely fails before ever delivering must still raise its row. */
  it('reports a feed that fails before its first frame', async () => {
    renderBell();
    await waitFor(() => expect(FakeSocket.open.size).toBe(2));
    FakeSocket.push(ORCHESTRATOR, []);

    FakeSocket.drop(GATEWAY);

    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('1'));
    expect(screen.getByTestId('attention-count').className).toContain('blocking');
  });

  /** Pushed, not polled: no request is made to read conditions. */
  it('opens a socket per service and fetches nothing to read them', async () => {
    await renderWithFeeds([blocking], [warning]);
    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('2'));
    expect(FakeSocket.open.has(ORCHESTRATOR)).toBe(true);
    expect(FakeSocket.open.has(GATEWAY)).toBe(true);
    expect(globalThis.fetch).not.toHaveBeenCalled();
  });

  /** A later frame replaces that feed's rows, which is how a fixed condition disappears. */
  it('replaces a feed’s rows when a new list arrives', async () => {
    await renderWithFeeds([blocking], []);
    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('1'));

    FakeSocket.push(ORCHESTRATOR, []);

    await waitFor(() => expect(screen.queryByTestId('attention-count')).toBeNull());
  });

  /** A green tick would be a claim the panel cannot make: it only knows what it checks. */
  it('renders no badge when nothing needs attention', async () => {
    await renderWithFeeds([], []);
    await waitFor(() => expect(screen.queryByTestId('attention-count')).toBeNull());
  });

  it('gives the toggle button an accessible name that reflects the count', async () => {
    await renderWithFeeds([], []);
    await waitFor(() =>
      expect(screen.getByTestId('attention-toggle')).toHaveAttribute(
        'aria-label',
        'Nothing needs attention',
      ),
    );

    FakeSocket.push(ORCHESTRATOR, [blocking, warning]);

    await waitFor(() =>
      expect(screen.getByTestId('attention-toggle')).toHaveAttribute(
        'aria-label',
        '2 conditions need attention',
      ),
    );
  });

  it('takes its colour from the most severe condition present', async () => {
    await renderWithFeeds([blocking], [warning]);
    await waitFor(() =>
      expect(screen.getByTestId('attention-count').className).toContain('blocking'),
    );
  });

  it('is a warning when no blocker is present', async () => {
    await renderWithFeeds([warning], []);
    await waitFor(() =>
      expect(screen.getByTestId('attention-count').className).toContain('warning'),
    );
  });

  /**
   * A dropped socket is not silence. Contributing nothing would render an empty panel — a claim of
   * "all clear" about conditions nobody evaluated — so the feed's absence becomes its own row while
   * the other feed keeps reporting.
   */
  it('reports a dropped gateway socket without losing the other feed', async () => {
    await renderWithFeeds([warning], []);
    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('1'));

    FakeSocket.drop(GATEWAY);

    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('2'));
    expect(screen.getByTestId('attention-count').className).toContain('blocking');
  });

  /** The mirror case, which is the one an earlier version of this panel got wrong. */
  it('reports a dropped orchestrator socket without losing the gateway rows', async () => {
    await renderWithFeeds([], [warning]);
    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('1'));

    FakeSocket.drop(ORCHESTRATOR);

    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('2'));
    expect(screen.getByTestId('attention-count').className).toContain('blocking');
  });

  /**
   * Why a socket closed is asked before anything changes (an expired session is not an outage), and that question can
   * take a while. Until it is answered the feed's last list is still the best knowledge; blanking it read as
   * "Nothing needs attention" with a blocking condition open.
   */
  it('keeps a feed\'s rows while it asks why the socket closed', async () => {
    await renderWithFeeds([], [blocking]);
    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('1'));
    vi.stubGlobal('fetch', vi.fn(() => new Promise(() => {}))); // the session check never answers

    await act(async () => FakeSocket.drop(GATEWAY));

    expect(screen.getByTestId('attention-count')).toHaveTextContent('1');
    expect(screen.getByTestId('attention-count').className).toContain('blocking');
  });

  /** An open socket that has said nothing yet is not a recovered feed: only a fresh list replaces the outage row. */
  it('keeps the unavailable row after a reconnect until a fresh list arrives', async () => {
    await renderWithFeeds([warning], []);
    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('1'));
    const dropped = FakeSocket.open.get(GATEWAY);

    await act(async () => FakeSocket.drop(GATEWAY));
    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('2'));
    await waitFor(() => expect(FakeSocket.open.get(GATEWAY)).not.toBe(dropped), { timeout: 3000 });
    await act(async () => FakeSocket.open.get(GATEWAY)?.onopen?.());

    expect(screen.getByTestId('attention-count')).toHaveTextContent('2');
    await act(async () => FakeSocket.push(GATEWAY, []));
    expect(screen.getByTestId('attention-count')).toHaveTextContent('1');
  });

  /** A malformed frame must not blank a feed that was working. */
  it('ignores an unparseable frame', async () => {
    await renderWithFeeds([blocking], []);
    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('1'));

    FakeSocket.open.get(ORCHESTRATOR)?.onmessage?.({ data: 'not json' });

    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('1'));
  });

  it('names each link by where it goes, so two rows are distinguishable', async () => {
    const webhook: AttentionItem = {
      code: 'WEBHOOK_DELIVERIES_REJECTED',
      severity: 'WARNING',
      subject: 'stub · TEST-OWNER/TEST-REPO',
      message: '1 webhook delivery was refused.',
      action: '/settings/webhooks?edit=TEST-id-1',
      dismiss: null,
    };
    await renderWithFeeds([blocking], [webhook]);
    await waitFor(() => screen.getByTestId('attention-count'));
    screen.getByTestId('attention-toggle').click();
    await waitFor(() => expect(screen.getByText(webhook.message)).toBeInTheDocument());

    // The label map is keyed on the path alone, so `?edit=` must not push the row onto "Open".
    expect(screen.getByRole('link', { name: 'Settings · Repositories' })).toHaveAttribute(
      'href',
      '/settings/webhooks?edit=TEST-id-1',
    );
    expect(screen.getByRole('link', { name: 'Settings · AI providers' })).toHaveAttribute(
      'href',
      '/settings/ai-providers',
    );
  });

  /**
   * The renamed screens label their rows by the new path, and a row still carrying the old path —
   * emitted by a service not yet upgraded — labels the same way rather than falling to "Open".
   */
  it('labels the rows of a renamed screen, old path or new', async () => {
    const renamed: AttentionItem = {
      code: 'WEBHOOK_DELIVERIES_REJECTED',
      severity: 'WARNING',
      subject: 'stub · TEST-OWNER/TEST-REPO',
      message: '1 webhook delivery was refused.',
      action: '/settings/repositories?edit=TEST-id-1',
      dismiss: null,
    };
    const legacy: AttentionItem = { ...renamed, message: 'Legacy row.', action: '/settings/webhooks?edit=TEST-id-9' };
    const accounts: AttentionItem = {
      code: 'SCM_PROVIDER_MISSING',
      severity: 'BLOCKING',
      subject: null,
      message: 'No enabled source-control provider is configured.',
      action: '/settings/accounts',
      dismiss: null,
    };
    const models: AttentionItem = {
      ...accounts, code: 'MODEL_NOT_PRICEABLE', message: 'No price.', action: '/settings/ai-providers?tab=models',
    };
    const oldModels: AttentionItem = { ...models, message: 'Old model row.', action: '/settings/llm' };
    await renderWithFeeds([accounts, models, oldModels], [renamed, legacy]);
    await waitFor(() => screen.getByTestId('attention-count'));
    screen.getByTestId('attention-toggle').click();
    await waitFor(() => expect(screen.getByText(renamed.message)).toBeInTheDocument());

    expect(screen.getAllByRole('link', { name: 'Settings · Repositories' })).toHaveLength(2);
    expect(screen.getByRole('link', { name: 'Settings · Accounts' })).toHaveAttribute('href', '/settings/accounts');
    expect(screen.getAllByRole('link', { name: 'Settings · AI providers' })).toHaveLength(2);
  });

  /** CREDENTIAL_REJECTED subjects are provider names with no cross-registry uniqueness, so two rows
   *  can share a code and subject and differ only by action. A key ignoring action dropped one. */
  it('renders every condition even when two share a code and subject', async () => {
    const scm: AttentionItem = {
      code: 'CREDENTIAL_REJECTED',
      severity: 'WARNING',
      subject: 'prod',
      message: "The source-control provider's credential was rejected.",
      action: '/settings/providers',
      dismiss: null,
    };
    const llm: AttentionItem = { ...scm, message: 'The API key was rejected.', action: '/settings/ai-providers' };
    await renderWithFeeds([scm, llm], []);
    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent('2'));
  });

  /**
   * Only a row describing a past event no fix can clear carries a dismiss. The absence of the control
   * on a repairable condition is the behaviour under test, not an omission.
   */
  it('offers dismiss only on rows that carry one', async () => {
    await renderWithFeeds([blocking, failed], []);
    await waitFor(() => screen.getByTestId('attention-count'));
    screen.getByTestId('attention-toggle').click();
    await waitFor(() => expect(screen.getByText(failed.message)).toBeInTheDocument());

    const buttons = screen.getAllByRole('button', { name: /^Dismiss:/ });
    expect(buttons).toHaveLength(1);
    expect(buttons[0]).toHaveAccessibleName('Dismiss: TEST-WS/TEST-REPO#1');
  });

  /**
   * Posts where the server told it to, and does NOT remove the row locally — the server pushes the
   * new list, so what is on screen stays what the server believes.
   */
  it('posts the dismiss path and leaves the row for the server to clear', async () => {
    await renderWithFeeds([failed], []);
    await waitFor(() => screen.getByTestId('attention-count'));
    screen.getByTestId('attention-toggle').click();
    await waitFor(() => expect(screen.getByText(failed.message)).toBeInTheDocument());

    screen.getByRole('button', { name: /^Dismiss:/ }).click();

    // The script marker rides along because the call goes through `apiFetch`: an expired session must
    // answer with a status the app can act on, not a redirect the browser turns into "failed to fetch".
    await waitFor(() =>
      expect(globalThis.fetch).toHaveBeenCalledWith(failed.dismiss, {
        method: 'POST',
        headers: { 'X-Requested-With': 'JavaScript' },
      }),
    );
    // Still shown: the row goes when the server says so, not because the UI edited its own list.
    expect(screen.getByText(failed.message)).toBeInTheDocument();

    FakeSocket.push(ORCHESTRATOR, []);
    await waitFor(() => expect(screen.queryByTestId('attention-count')).toBeNull());
  });

  /**
   * A dismissable row with NO subject — the ledger-wide cost conditions, which describe calls already
   * made rather than one record. Every dismissable row used to name a review, so the control's
   * accessible name fell back to a value nothing had exercised.
   */
  it('dismisses a system-wide row, naming it by its code', async () => {
    const unpriced: AttentionItem = {
      code: 'LLM_COST_UNPRICED',
      severity: 'WARNING',
      subject: null,
      message: '3 LLM call(s) could not be priced, so the reported cost is lower than the real spend.',
      action: '/settings/ai-providers?tab=models',
      dismiss: '/api/attention/ack/LLM_COST_UNPRICED',
    };
    await renderWithFeeds([unpriced], []);
    await waitFor(() => screen.getByTestId('attention-count'));
    screen.getByTestId('attention-toggle').click();
    await waitFor(() => expect(screen.getByText(unpriced.message)).toBeInTheDocument());

    const button = screen.getByRole('button', { name: /^Dismiss:/ });
    expect(button).toHaveAccessibleName('Dismiss: LLM_COST_UNPRICED');
    button.click();

    await waitFor(() =>
      expect(globalThis.fetch).toHaveBeenCalledWith(unpriced.dismiss, {
        method: 'POST',
        headers: { 'X-Requested-With': 'JavaScript' },
      }),
    );
  });

  /** The messages in the order the panel shows them. */
  async function openedMessages(count: string): Promise<string[]> {
    await waitFor(() => expect(screen.getByTestId('attention-count')).toHaveTextContent(count));
    screen.getByTestId('attention-toggle').click();
    await waitFor(() => screen.getByRole('dialog', { name: 'Needs attention' }));
    return Array.from(document.querySelectorAll('.attention-message')).map((node) => node.textContent ?? '');
  }

  /**
   * The order is applied after the two feeds merge, not only by each service. The review row arrives on the feed
   * merged second and its code sorts after the other row's, so only the merged order puts it on top — a just-refused
   * review once sat at the bottom of 23 rows.
   */
  it('shows a newer review row from one feed above an older row from the other', async () => {
    const olderDeadLetter: AttentionItem = { ...warning, since: '2026-11-01T10:00:00Z' };
    const newerRefusal: AttentionItem = {
      code: 'REVIEW_HARNESS_REFUSED',
      severity: 'WARNING',
      subject: 'TEST-WS/TEST-REPO#95',
      message: 'Harness review refused: TEST',
      action: '/r/TEST-WS/TEST-REPO/95',
      dismiss: null,
      since: '2026-11-02T10:00:00Z',
    };
    await renderWithFeeds([olderDeadLetter], [newerRefusal]);

    expect(await openedMessages('2')).toEqual([newerRefusal.message, olderDeadLetter.message]);
  });

  /** Outside the review group, the newer warning comes first across feeds, whatever its code. */
  it('shows a newer gateway warning above an older orchestrator warning', async () => {
    const olderDeadLetter: AttentionItem = { ...warning, since: '2026-11-01T10:00:00Z' };
    const newerRejection: AttentionItem = {
      code: 'WEBHOOK_DELIVERIES_REJECTED',
      severity: 'WARNING',
      subject: 'stub · TEST-OWNER/TEST-REPO',
      message: '1 webhook delivery was refused: refused.',
      action: '/settings/repositories?edit=TEST-1',
      dismiss: null,
      since: '2026-11-02T10:00:00Z',
    };
    await renderWithFeeds([olderDeadLetter], [newerRejection]);

    expect(await openedMessages('2')).toEqual([newerRejection.message, olderDeadLetter.message]);
  });

  it('shows how long ago a timed condition began', async () => {
    const twoMinutesAgo = new Date(Date.now() - 120_000).toISOString();
    await renderWithFeeds([{ ...failed, since: twoMinutesAgo }], []);

    await openedMessages('1');

    expect(screen.getByText('2m ago')).toBeInTheDocument();
  });

  /**
   * The feeds push only when the condition list changes, so an idle dashboard sends no frame to re-render a row. The
   * age must still move on while the panel is open, from the clock alone.
   */
  it("moves a row's age on while the panel stays open, with no new frame", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      vi.setSystemTime(new Date('2026-11-02T10:02:00Z'));
      await renderWithFeeds([{ ...failed, since: '2026-11-02T10:00:00Z' }], []);
      await openedMessages('1');
      expect(screen.getByText('2m ago')).toBeInTheDocument();

      act(() => {
        vi.advanceTimersByTime(60_000);
      });

      expect(screen.getByText('3m ago')).toBeInTheDocument();
    } finally {
      vi.useRealTimers();
    }
  });

  /** The minute intervals started for the panel's clock, each with whether it was cleared since. */
  function minuteClocks(started: TimerSpy, cleared: TimerSpy): boolean[] {
    const clearedIds = cleared.mock.calls.map((call) => call[0]);
    return started.mock.calls
      .map((call, index) => ({ delay: call[1], id: started.mock.results[index]?.value }))
      .filter((timer) => timer.delay === 60_000)
      .map((timer) => clearedIds.includes(timer.id));
  }

  it("stops the panel's clock when the panel closes", async () => {
    const started = vi.spyOn(globalThis, 'setInterval');
    const cleared = vi.spyOn(globalThis, 'clearInterval');
    await renderWithFeeds([{ ...failed, since: new Date().toISOString() }], []);
    expect(minuteClocks(started, cleared)).toEqual([]);

    await openedMessages('1');
    expect(minuteClocks(started, cleared)).toEqual([false]);

    act(() => screen.getByTestId('attention-toggle').click());

    expect(minuteClocks(started, cleared)).toEqual([true]);
  });

  it("stops the panel's clock when the bell unmounts", async () => {
    const started = vi.spyOn(globalThis, 'setInterval');
    const cleared = vi.spyOn(globalThis, 'clearInterval');
    const { unmount } = await renderWithFeeds([{ ...failed, since: new Date().toISOString() }], []);
    await openedMessages('1');
    expect(minuteClocks(started, cleared)).toEqual([false]);

    unmount();

    expect(minuteClocks(started, cleared)).toEqual([true]);
  });
});
