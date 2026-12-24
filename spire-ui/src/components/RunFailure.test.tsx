import { cleanup, fireEvent, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { RunFailure, RunView } from '../api';
import { runView } from '../test/liveRuns';
import { renderWithQuery } from '../test/queryWrapper';
import RunFailureBody from './RunFailureBody';
import VendorMessage, { messageParts } from './VendorMessage';

afterEach(cleanup);

const BILLING = 'https://platform.example.invalid/settings/billing/overview';
const MESSAGE = `TEST organization cannot be used. An owner must cancel the benefit on ${BILLING}.`;

const failure = (overrides: Partial<RunFailure> = {}): RunFailure => ({
  code: 'MODEL_UNAVAILABLE', title: 'The model provider returned an error or no answer',
  reportedCode: 'TEST_restricted', message: MESSAGE, sessionId: 'TEST-session-1', requestId: 'TEST-request-1',
  pushed: false, agentMayHaveSpent: true, ...overrides,
});

const failedRun = (overrides: Partial<RunView> = {}) => runView({
  status: 'failed', failureCause: 'MODEL_UNAVAILABLE', failureDetail: 'TEST-joined line', failure: failure(), ...overrides,
});

function show(run: RunView) {
  return renderWithQuery(<MemoryRouter><RunFailureBody run={run} /></MemoryRouter>).container;
}

describe('a failure recorded in parts', () => {
  it('shows the title, the code as a small label, and the vendor’s code and message', () => {
    const body = show(failedRun());

    expect(screen.getByText('The model provider returned an error or no answer').tagName).toBe('STRONG');
    expect(screen.getByText('MODEL_UNAVAILABLE').tagName).toBe('CODE');
    expect(screen.getByText('TEST_restricted').tagName).toBe('CODE');
    expect(body).toHaveTextContent(MESSAGE);
  });

  it('makes the vendor’s address a link that opens safely, without the full stop after it', () => {
    show(failedRun());

    const link = screen.getByRole('link', { name: BILLING });
    expect(link).toHaveAttribute('href', BILLING);
    expect(link).toHaveAttribute('target', '_blank');
    expect(link.getAttribute('rel')).toContain('noopener');
    expect(link.getAttribute('rel')).toContain('noreferrer');
  });

  it('copies the session and the request', () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.assign(navigator, { clipboard: { writeText } });
    show(failedRun());

    fireEvent.click(screen.getByRole('button', { name: 'Copy the session id' }));
    fireEvent.click(screen.getByRole('button', { name: 'Copy the request id' }));

    expect(writeText.mock.calls).toEqual([['TEST-session-1'], ['TEST-request-1']]);
  });

  it('keeps the joined line behind a closed control', () => {
    const body = show(failedRun());

    expect(body.querySelector('details')).not.toHaveAttribute('open');
    expect(body.querySelector('details')).toHaveTextContent('TEST-joined line');
  });
});

describe('a failure with parts missing', () => {
  it('opens the joined line when the harness reported nothing', () => {
    const body = show(failedRun({
      failure: failure({ reportedCode: null, message: null, sessionId: null, requestId: null, pushed: null }) }));

    expect(body.querySelector('details')).toHaveAttribute('open');
    expect(screen.queryByText(/reported/)).toBeNull();
    expect(screen.queryByText('Session')).toBeNull();
    expect(body).toHaveTextContent('It is not known whether anything was pushed.');
  });

  it('shows what an older server sends', () => {
    const body = show(failedRun({ failure: undefined, failureCause: 'TEST-cause' }));

    expect(body).toHaveTextContent('TEST-cause');
    expect(body).toHaveTextContent('TEST-joined line');
  });
});

describe('the consequence', () => {
  const none = { priced: 0, unpricedLines: 0, tokensByType: {} };
  it.each<[string, Partial<RunView>, string]>([
    ['a known cost', { cost: { millicents: 7000 } }, 'Nothing was pushed. $0.070 was charged.'],
    ['a review run', { kind: 'REVIEW', cost: { millicents: 7000 } }, '$0.070 was charged under its review.'],
    ['a seat', { cost: { millicents: 0 }, spend: { ...none, listCost: { millicents: 5 } } }, 'A subscription paid for this run, so no tokens were billed.'],
    ['a seat with no known API price', { credentialAuthMode: 'SUBSCRIPTION', cost: { millicents: 0 } }, 'A subscription paid for this run'],
    ['a seat with no record', { credentialAuthMode: 'SUBSCRIPTION' }, 'What was charged is not known.'],
    ['a seat beside a line with no amount', { credentialAuthMode: 'SUBSCRIPTION', spend: { ...none, unpricedLines: 1, listCost: { millicents: 5 } } }, 'What was charged is not known.'],
    ['a line with no amount', { spend: { ...none, priced: 7000, unpricedLines: 1 } }, 'What was charged is not known.'],
    ['no record', {}, 'What was charged is not known.'],
    ['a cause before the agent', { failure: failure({ agentMayHaveSpent: false }) }, 'Nothing was charged, because the agent did not start.'],
    ['a push', { failure: failure({ pushed: true }) }, 'A commit of this run was pushed to its branch.'],
  ])('says it from the record: %s', (_name, overrides, words) => {
    expect(show(failedRun(overrides))).toHaveTextContent(words);
  });
});

describe('the way to the credential', () => {
  const settings = () => screen.queryByRole('link', { name: /Settings → AI providers/ });

  it.each([
    ['CREDENTIAL_REJECTED', 'API_KEY', '/settings/ai-providers?tab=keys'],
    ['CREDENTIAL_RATE_LIMITED', 'SUBSCRIPTION', '/settings/ai-providers?tab=harnesses'],
    ['ALL_CREDENTIALS_EXHAUSTED', 'API_KEY', '/settings/ai-providers?tab=keys'],
  ])('is shown for %s paid with %s', (code, credentialAuthMode, path) => {
    show(failedRun({ credentialAuthMode, failure: failure({ code, message: null, reportedCode: null }) }));

    expect(settings()).toHaveAttribute('href', path);
  });

  it('is shown when the vendor answered with an error of the account', () => {
    show(failedRun());

    expect(settings()).toBeInTheDocument();
  });

  it.each([
    ['the vendor refused after the agent had spoken', 'TEST_restricted'],
    ['the harness could not sign in', 'codex_login_failed'],
    ['the vendor answered with a status of a refused credential', '403'],
  ])('is shown when %s', (_name, reportedCode) => {
    show(failedRun({ failure: failure({ code: 'AGENT_FAILED', reportedCode }) }));

    expect(settings()).toBeInTheDocument();
  });

  it.each([
    ['a model that only gave no answer', failure({ message: null, reportedCode: null })],
    ['a message with no code', failure({ message: 'TEST billing account is restricted', reportedCode: null })],
    ['a connection that failed', failure({ reportedCode: 'connection_failed' })],
    ['a code that only holds the letters of one', failure({ reportedCode: 'TEST_accounting' })],
    ['an agent whose connection failed', failure({ code: 'AGENT_FAILED', reportedCode: 'connection_failed' })],
    ['an agent that stopped with no code', failure({ code: 'AGENT_FAILED', reportedCode: null })],
    ['another cause', failure({ code: 'SANDBOX_LOST' })],
  ])('is left out for %s', (_name, value) => {
    show(failedRun({ failure: value }));

    expect(settings()).toBeNull();
  });
});

describe('a vendor message', () => {
  const links = (text: string) => messageParts(text).filter(part => part.href).map(part => part.href);

  it('never becomes HTML', () => {
    const { container } = renderWithQuery(<VendorMessage text={'TEST <img src=x onerror=alert(1)> <a href="https://a.example.invalid/">b</a>'} />);

    expect(container.querySelector('img')).toBeNull();
    expect(container).toHaveTextContent('<img src=x onerror=alert(1)>');
    expect(within(container).getAllByRole('link')).toHaveLength(1);
    expect(within(container).getByRole('link')).toHaveTextContent('https://a.example.invalid/');
  });

  it.each([
    ['http', 'http://a.example.invalid/x'],
    ['a script', 'javascript:alert(1)'],
    ['a user name', 'https://platform.example.invalid@other.example.invalid/x'],
    ['another host than the one it reads as', 'https://exаmple.invalid/x'],
    ['an address the cut went through', 'https://a.example.invalid/settin…'],
    ['no host', 'https://'],
    ['a redacted part', 'https://a.example.invalid/[redacted]/settings'],
    ['a redacted part with a space in it', 'https://a.example.invalid/[redacted email]'],
    ['a zero-width space', 'https://a.example.invalid/x\u200b.other'],
    ['a byte order mark', 'https://a.example.invalid/x\ufeffy'],
    ['a text direction mark', 'https://a.example.invalid/\u202egnp.x'],
    ['a soft hyphen', 'https://a.example.invalid/x\u00ady'],
    ['a filler nobody sees', 'https://a.example.invalid/x\u3164y'],
    ['a control character', 'https://a.example.invalid/x\u0007y'],
  ])('leaves %s as text', (_name, text) => {
    expect(links(`TEST see ${text} now`)).toEqual([]);
  });

  it.each([
    ['(see https://a.example.invalid/x).', 'https://a.example.invalid/x'],
    ['"https://a.example.invalid/x"', 'https://a.example.invalid/x'],
    ['https://a.example.invalid/x_(y)', 'https://a.example.invalid/x_(y)'],
    ['(see https://a.example.invalid/x_(y)).', 'https://a.example.invalid/x_(y)'],
    ['https://a.example.invalid/x?y=1&z=2, then', 'https://a.example.invalid/x?y=1&z=2'],
  ])('finds the address in %s', (text, href) => {
    expect(links(text)).toEqual([href]);
    expect(messageParts(text).map(part => part.text).join('')).toBe(text);
  });
});
