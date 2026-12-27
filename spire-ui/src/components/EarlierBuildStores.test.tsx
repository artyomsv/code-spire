import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import * as storeApi from '../buildStoreApi';
import { testMessage } from './buildStoreForm';
import { EARLIER, field, ON_S3, open, press, typeIn } from '../test/buildStoreCard';

const DELETE = 'Delete bucket test-bucket, path old at https://s3.example.com';

it('does not offer to delete a place that open work items need, and says how many', async () => {
  await open({ ...ON_S3, earlier: [{ ...EARLIER, waitingBuilds: 2, newestKeptAt: '2026-12-01T10:00:00Z' }] });
  expect(screen.getByRole('button', { name: DELETE })).toBeDisabled();
  const region = screen.getByRole('region', { name: 'Earlier S3 places' });
  expect(region).toHaveTextContent('Builds of open work items that need it: 2.');
  expect(region).toHaveTextContent('Newest build kept there:');
});

it('warns before a delete about an upload that no build recorded', async () => {
  await open({ ...ON_S3, earlier: [{ ...EARLIER, newestSentAt: '2026-12-01T10:00:00Z' }] });
  const region = screen.getByRole('region', { name: 'Earlier S3 places' });
  expect(region).toHaveTextContent('may have left an object');
  expect(region).not.toHaveTextContent('No build was ever kept there');
  press(DELETE);
  expect(screen.getByRole('dialog')).toHaveTextContent('Look into the bucket first');
});

it('says so, and warns of nothing, when no build was ever sent to a place', async () => {
  await open({ ...ON_S3, earlier: [EARLIER] });
  expect(screen.getByRole('region', { name: 'Earlier S3 places' })).toHaveTextContent('No build was ever kept there.');
  press(DELETE);
  expect(screen.getByRole('dialog')).not.toHaveTextContent('Look into the bucket first');
});

it('shows no list when no place was selected before', async () => {
  await open(ON_S3);
  expect(screen.queryByRole('region', { name: 'Earlier S3 places' })).toBeNull();
});

it('asks first, says how long to wait, then deletes and keeps what is typed', async () => {
  const remove = vi.spyOn(storeApi, 'deleteBuildStore').mockResolvedValue({ ...ON_S3, revision: 5 });
  const { put } = await open({ ...ON_S3, earlier: [{ ...EARLIER, newestKeptAt: '2026-12-01T10:00:00Z' }] });
  typeIn('Path', 'typed');
  press(DELETE);
  const dialog = screen.getByRole('dialog');
  expect(dialog).toHaveTextContent('SPIRE_RUN_HELD_RETENTION');
  expect(dialog).toHaveTextContent('With 0 it deletes none');
  expect(remove).not.toHaveBeenCalled();
  fireEvent.click(within(dialog).getByRole('button', { name: 'Delete' }));
  await waitFor(() => expect(screen.queryByRole('region', { name: 'Earlier S3 places' })).toBeNull());
  expect(remove).toHaveBeenCalledWith(EARLIER.id);
  expect(screen.getByText('The S3 place is deleted.')).toBeInTheDocument();
  expect(field('Path').value).toBe('typed');
  expect(screen.queryByText(/Somebody else changed/)).toBeNull();
  press('Save build storage');
  await waitFor(() => expect(put).toHaveBeenCalledWith(5, expect.objectContaining({ path: 'typed' })));
});

it('forgets the test that was made before a delete', async () => {
  vi.spyOn(storeApi, 'deleteBuildStore').mockResolvedValue({ ...ON_S3, revision: 5 });
  await open({ ...ON_S3, earlier: [EARLIER] });
  typeIn('Path', 'typed');
  press('Test');
  await screen.findByText(testMessage({ ok: true, cause: null }));
  press(DELETE);
  fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete' }));
  await screen.findByText('The S3 place is deleted.');
  expect(screen.queryByText(testMessage({ ok: true, cause: null }))).toBeNull();
});

it('shows the setting of another admin that the answer to a delete brings', async () => {
  vi.spyOn(storeApi, 'deleteBuildStore').mockResolvedValue({ ...ON_S3, bucket: 'test-of-somebody', revision: 6 });
  await open({ ...ON_S3, earlier: [EARLIER] });
  typeIn('Path', 'typed');
  press(DELETE);
  fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete' }));
  expect(await screen.findByText(/Somebody else changed the build storage/)).toHaveTextContent('test-of-somebody');
  expect(field('Path').value).toBe('typed');
});

it('shows why the server refused and keeps the place', async () => {
  vi.spyOn(storeApi, 'deleteBuildStore').mockRejectedValue(new Error('This build store is selected.'));
  await open({ ...ON_S3, earlier: [EARLIER] });
  press(DELETE);
  const dialog = screen.getByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Delete' }));
  expect(await within(dialog).findByText('This build store is selected.')).toBeInTheDocument();
  expect(screen.getByRole('region', { name: 'Earlier S3 places' })).toBeInTheDocument();
});
