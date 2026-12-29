import { vi } from 'vitest';
import { renderWithQuery } from '../../test/queryWrapper';
import { effects, keep, reviewPreview } from '../../test/resumeTestData';
import * as auth from '../../auth';
import ResumeDialog from './ResumeDialog';

export function open(revision = 1, preview = reviewPreview(revision)) {
  const cancel = vi.fn(), done = vi.fn();
  const fetch = vi.spyOn(auth, 'apiFetch').mockResolvedValueOnce(Response.json(preview));
  const { unmount } = renderWithQuery(<ResumeDialog id="TEST/item" revision={1} started={() => 2} done={done} cancel={cancel} />);
  return { cancel, done, fetch, unmount };
}

export function buildPreview() {
  const preview = reviewPreview();
  preview.phase = 'build';
  preview.targets.pullRequest = null;
  preview.targets.recordedHead = null;
  preview.targets.workBranch = { name: 'TEST-unpublished', head: null };
  preview.runs = { spent: 2, maxRunsPerItem: 5, remaining: 3 };
  preview.retry = { step: 2, total: 4, checkpointRun: 'TEST-first', head: '1'.repeat(40), refusal: null };
  preview.choices[0] = { ...preview.choices[0], startHead: preview.retry.head,
    consequence: 'Retry only the interrupted build.',
    effects: effects({ plan: keep('Stay approved'), steps: keep('Stay finished'), pull: keep('None yet'), next: 'Only the interrupted build runs again' }), builds: { immediate: 1, minimum: 3, shortfall: false } };
  return preview;
}
