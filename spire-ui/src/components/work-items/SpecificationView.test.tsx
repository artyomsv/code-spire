import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import SpecificationView from './SpecificationView';
import type { WrittenArtifact } from './workDraftApi';
import { LOSSY_TEXTS } from '../../test/lossyTexts';

const DIGEST = 'a'.repeat(64);
const TICKET = 'https://tracker.example.test/TEST-owner/TEST-repo/issues/42';
const written = (comment: WrittenArtifact['comment']): WrittenArtifact => ({
  text: '## Outcome\nTEST-outcome <b>TEST-bold</b>\n\n## Acceptance criteria\n- TEST-criterion', sha256: DIGEST, comment,
});

afterEach(cleanup);

// A specification is model output from a ticket anyone could write: its HTML is shown as text, never as markup.
it('draws the text as a document and its HTML as text', () => {
  const { container } = render(<SpecificationView specification={written(null)} ticketLink={TICKET} />);
  const text = screen.getByLabelText('Specification text');
  expect(text).toHaveTextContent('TEST-outcome <b>TEST-bold</b>');
  expect(within(text).getByText('TEST-criterion').closest('li')).not.toBeNull();
  expect(container.querySelector('b')).toBeNull();
  // A box that scrolls inside the page hid most of the text.
  expect(container.querySelector('.decision-quote')).toBeNull();
});

const whole = (text: string): WrittenArtifact => ({ text, sha256: DIGEST, comment: null });
const SECTIONS = 'TEST-intro\n## Context\nTEST-context\n## outcome\nTEST-result\n## Open questions\nTEST-question\n## Acceptance criteria\n- TEST-1\n  - TEST-1a\n- TEST-2';

it('shows the outcome and the open question first, then the criteria, and folds the rest', () => {
  const { container } = render(<SpecificationView specification={whole(SECTIONS)} ticketLink={TICKET} />);
  expect(screen.getByRole('region', { name: 'Outcome' })).toHaveTextContent('TEST-result');
  expect(screen.getByText('Open question').closest('.question-box')).toHaveTextContent('TEST-question');
  const folded = [...container.querySelectorAll('details')];
  expect(folded.map(section => [section.querySelector('.fold-title')?.textContent, section.querySelector('.fold-end')?.textContent, section.open]))
    .toEqual([['Acceptance criteria', '2 criteria', true], ['Context', 'Why this change is necessary', false]]);
  expect(folded[1]).toHaveTextContent('TEST-context');
  expect(screen.getByText('TEST-intro')).toBeVisible();
});

it('leaves a text without an outcome whole and open', () => {
  const { container } = render(<SpecificationView specification={whole('## Context\nTEST-context\n## Plan\nTEST-other')} ticketLink={TICKET} />);
  expect(container.querySelector('details')).toBeNull();
  expect(screen.getAllByRole('heading').map(heading => heading.textContent)).toEqual(['Context', 'Plan']);
});

it('folds nothing in a decision and keeps the order of the text', () => {
  const { container } = render(<SpecificationView specification={whole(SECTIONS)} ticketLink={TICKET} isDecision />);
  expect(screen.getByLabelText('Specification text').textContent).toBe(SECTIONS);
  fireEvent.click(screen.getByRole('button', { name: 'Show formatted' }));
  expect(container.querySelector('details')).toBeNull();
  expect(screen.getAllByRole('heading').map(heading => heading.textContent)).toEqual(['Context', 'outcome', 'Open questions', 'Acceptance criteria']);
});

it.each(LOSSY_TEXTS)('opens a decision on each character of the text: %s', text => {
  render(<SpecificationView specification={whole(text)} ticketLink={TICKET} isDecision />);
  expect(screen.getByLabelText('Specification text').textContent).toBe(text);
});

it('says in a decision that the formatted text can leave marks out', () => {
  const { rerender } = render(<SpecificationView specification={whole('TEST')} ticketLink={TICKET} isDecision />);
  expect(screen.queryByText(/can leave out marks/)).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: 'Show formatted' }));
  expect(screen.getByText(/can leave out marks/)).toBeInTheDocument();
  rerender(<SpecificationView specification={whole('TEST')} ticketLink={TICKET} />);
  expect(screen.queryByText(/can leave out marks/)).toBeNull();
});

it('shows the digest and the comment link, or the ticket link while the comment is pending', () => {
  const posted = 'https://tracker.example.test/TEST-owner/TEST-repo/issues/42#issuecomment-70001';
  render(<SpecificationView specification={written({ state: 'sent', ref: posted })} ticketLink={TICKET} />);
  expect(screen.getByText(DIGEST.slice(0, 12), { exact: false })).toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'Posted to the ticket' })).toHaveAttribute('href', posted);
  cleanup();

  render(<SpecificationView specification={written({ state: 'pending', ref: null })} ticketLink={TICKET} />);
  expect(screen.getByRole('link', { name: 'Being posted to the ticket' })).toHaveAttribute('href', TICKET);
  cleanup();

  // A tracker that answers with a bare id has no address to open, so the ticket is linked instead.
  render(<SpecificationView specification={written({ state: 'sent', ref: '70001' })} ticketLink={TICKET} />);
  expect(screen.getByRole('link', { name: 'Posted to the ticket' })).toHaveAttribute('href', TICKET);
});

it('says plainly when the comment was not posted', () => {
  render(<SpecificationView specification={written({ state: 'refused', ref: null })} ticketLink={TICKET} />);
  expect(screen.getByText(/was not posted to the ticket/)).toBeInTheDocument();
});

it('counts the items of the list, not lines of code or nested items', () => {
  const list = '  - TEST-1\n    - TEST-1a\n\n```yaml\n- a\n- b\n- c\n```\n  - TEST-2';
  const { container } = render(<SpecificationView specification={whole(`## Outcome\nTEST\n## Acceptance criteria\n${list}`)} ticketLink={TICKET} />);
  expect(container.querySelector('summary')).toHaveTextContent('Acceptance criteria2 criteria');
});

const specified = (rest: string) => <SpecificationView specification={whole(`## Outcome\nTEST\n${rest}`)} ticketLink={TICKET} />;

it('shows the first sentence of a criterion and keeps the others one click away', () => {
  const { container } = render(specified('## Acceptance criteria\n1. TEST first. TEST second. TEST third.\n2. TEST alone.'));
  const [folded, whole] = within(container.querySelector<HTMLElement>('.criteria')!).getAllByRole('listitem');
  expect(folded.querySelector('summary')).toHaveTextContent('TEST first. +2 more');
  expect(within(folded).getByText('TEST second. TEST third.')).not.toBeVisible();
  expect(whole.querySelector('details')).toBeNull();
});

it('keeps what the writer put after the criteria, under its own title', () => {
  const { container } = render(specified('## Acceptance criteria\n- TEST-1\n\n**TEST-title**\n\nTEST-after'));
  const last = [...container.querySelectorAll('details')].pop()!;
  expect(last.querySelector('.fold-title')).toHaveTextContent('TEST-title');
  expect(last).toHaveTextContent('TEST-after');
});

it('gives each open question a box, and none to a part that says there is none', () => {
  const { container, rerender } = render(specified('## Open questions\n- TEST-a\n- TEST-b'));
  expect(container.querySelectorAll('.question-box')).toHaveLength(2);
  rerender(specified('## Open questions\nNone.'));
  expect(container.querySelector('.question-box')).toBeNull();
  expect(screen.getByText('No open questions.')).toBeInTheDocument();
});
