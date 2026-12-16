import { describe, expect, it } from 'vitest';
import { renderToStaticMarkup } from 'react-dom/server';
import type { ReviewDetail } from './api';
import { findingsCard } from './render';

const detail = (status: string): ReviewDetail =>
  ({
    status, note: 'TEST-note', findings: 0, findingsList: [], events: [],
    restart: { state: 'starting', number: 1, maximum: 3, dueAt: '1970-01-01T00:00:00Z', endReason: null },
  }) as unknown as ReviewDetail;

describe('findingsCard — automatic restart', () => {
  it('shows a failed review its restart under the note', () => {
    const html = renderToStaticMarkup(<>{findingsCard(detail('failed'))}</>);
    expect(html).toContain('TEST-note');
    expect(html).toContain('Restarting now (1 of 3).');
  });

  it('shows none on a review that was refused', () => {
    expect(renderToStaticMarkup(<>{findingsCard(detail('refused'))}</>)).not.toContain('Restarting now');
  });
});
