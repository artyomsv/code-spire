import { render, screen, waitFor } from '@testing-library/react';
import { QueryClientProvider } from '@tanstack/react-query';
import { expect, it, vi } from 'vitest';
import * as auth from '../../auth';
import { createQueryClient } from '../../queryClient';
import { FIRST, FIRST_NAME, press, rowOf, SECOND } from '../../test/imageRegistries';
import ImageRegistries from './ImageRegistries';

const PILL = 'Saves images here';

/** A server that selects at once, and holds back the answer to the selection of SECOND. */
function serverWithASlowAnswer() {
  let selected = FIRST.id;
  let release = () => {};
  const held = new Promise<void>(resolve => { release = resolve; });
  const reads = vi.fn();
  const list = () => new Response(JSON.stringify([FIRST, SECOND].map(row => ({ ...row, selected: row.id === selected }))));
  vi.spyOn(auth, 'apiFetch').mockImplementation(async (path, init) => {
    if (init?.method !== 'PUT') {
      reads();
      return list();
    }
    const isSlow = String(path).includes(SECOND.id);
    selected = isSlow ? SECOND.id : FIRST.id;
    const answer = list();
    if (isSlow) await held;
    return answer;
  });
  return { reads, release: () => release() };
}

it('keeps the newer selection when the answer for a page that was left comes last', async () => {
  const { reads, release } = serverWithASlowAnswer();
  const client = createQueryClient();
  const show = () => render(<QueryClientProvider client={client}><ImageRegistries /></QueryClientProvider>);
  const left = show();
  await screen.findByText(FIRST.address);
  press('Save images here: other.example.com');
  left.unmount();
  show();
  await waitFor(() => expect(rowOf(SECOND.address).getByText(PILL)).toBeInTheDocument());
  press(`Save images here: ${FIRST_NAME}`);
  expect(await screen.findByText(`${FIRST_NAME} is selected.`)).toBeInTheDocument();
  expect(rowOf(FIRST.address).getByText(PILL)).toBeInTheDocument();
  const before = reads.mock.calls.length;
  release();
  // The late answer is only a reason to read again. Its own list, with SECOND selected, is never shown.
  await waitFor(() => expect(reads.mock.calls.length).toBeGreaterThan(before));
  await waitFor(() => expect(client.isFetching()).toBe(0));
  expect(rowOf(FIRST.address).getByText(PILL)).toBeInTheDocument();
  expect(screen.getAllByText(PILL)).toHaveLength(1);
});
