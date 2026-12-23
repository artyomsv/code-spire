import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClientProvider } from '@tanstack/react-query';
import { expect, it, vi } from 'vitest';
import BuildStoreCard from './BuildStoreCard';
import * as storeApi from '../buildStoreApi';
import { createQueryClient } from '../queryClient';
import { EARLIER, field, ON_DISK, ON_S3, open, press, stored, typeAStore, typeIn } from '../test/buildStoreCard';

it('saves a store, and no key is on the page or in the cache afterwards', async () => {
  const client = createQueryClient();
  vi.spyOn(storeApi, 'getBuildStore').mockResolvedValue(ON_DISK);
  const put = vi.spyOn(storeApi, 'putBuildStore').mockImplementation(async (revision, values) => stored(revision, values));
  const { container } = render(<QueryClientProvider client={client}><BuildStoreCard /></QueryClientProvider>);
  await screen.findByRole('radio', { name: 'S3' });
  typeAStore();
  expect(field('Secret key').type).toBe('password');
  expect(field('Access key').type).toBe('password');
  press('Save build storage');
  expect(await screen.findByText('Build storage is saved.')).toBeInTheDocument();
  expect(put).toHaveBeenCalledWith(3, {
    endpoint: 'https://s3.example.com', region: '', bucket: 'test-bucket', path: 'builds', pathStyle: true,
    accessKey: 'TEST-access-WXYZ', secretKey: 'TEST-secret-hidden',
  });
  expect(screen.getByText('Keys are saved. The access key ends in WXYZ.')).toBeInTheDocument();
  const inputs = [...container.querySelectorAll('input')].map(input => input.value).join();
  const cached = JSON.stringify([client.getQueryCache().getAll().map(query => query.state),
    client.getMutationCache().getAll().map(mutation => mutation.state)]);
  for (const place of [container.innerHTML, inputs, cached]) {
    expect(place).not.toContain('TEST-secret-hidden');
    expect(place).not.toContain('TEST-access');
  }
  expect(cached).toContain('test-bucket');
});

it('sends two empty keys when only the path is changed', async () => {
  const { put } = await open(ON_S3);
  typeIn('Path', 'other');
  expect(screen.queryByLabelText('Secret key')).toBeNull();
  press('Save build storage');
  await waitFor(() => expect(put).toHaveBeenCalledWith(4, expect.objectContaining({
    path: 'other', accessKey: '', secretKey: '',
  })));
});

it('replaces the keys only when asked, and starts from empty fields', async () => {
  const { put } = await open(ON_S3);
  press('Replace the keys');
  expect(field('Access key').value).toBe('');
  typeIn('Access key', 'TEST-new');
  typeIn('Secret key', 'TEST-new-secret');
  press('Save build storage');
  await waitFor(() => expect(put).toHaveBeenCalledWith(4, expect.objectContaining({
    bucket: 'test-bucket', accessKey: 'TEST-new', secretKey: 'TEST-new-secret',
  })));
  expect(await screen.findByRole('button', { name: 'Replace the keys' })).toBeInTheDocument();
});

it('says when the saved keys cannot be read', async () => {
  const { view } = await open({ ...ON_S3, secretSet: false, accessKeyEnd: null });
  expect(screen.getByText('The saved keys cannot be read. Enter both keys again.')).toBeInTheDocument();
  expect(field('Secret key').value).toBe('');
  view.unmount();
  await open(ON_S3);
  press('Replace the keys');
  expect(screen.queryByText(/cannot be read/)).toBeNull();
});

it('says it once when a test is refused for the same reason', async () => {
  const { test } = await open({ ...ON_S3, secretSet: false, accessKeyEnd: null });
  const sentence = 'The saved keys cannot be read. Enter both keys again.';
  test.mockRejectedValue(new Error(sentence));
  press('Test');
  await waitFor(() => expect(screen.getByRole('button', { name: 'Test' })).toBeEnabled());
  expect(test).toHaveBeenCalledTimes(1);
  expect(screen.getAllByText(sentence)).toHaveLength(1);
});

it('says it when only the server knows it', async () => {
  const { test } = await open(ON_S3);
  test.mockRejectedValue(new Error('The saved keys cannot be read. Enter both keys again.'));
  press('Test');
  expect(await screen.findByRole('alert')).toHaveTextContent('The saved keys cannot be read. Enter both keys again.');
});

it('asks for keys again for another bucket', async () => {
  await open(ON_S3);
  typeIn('Bucket', 'test-other');
  expect(field('Secret key').value).toBe('');
  expect(screen.getByText(/No keys are saved for this address, bucket and path-style choice/)).toBeInTheDocument();
});

it('asks for keys again when the path style changes the host that is called', async () => {
  await open(ON_S3);
  fireEvent.click(screen.getByRole('checkbox'));
  expect(field('Secret key').value).toBe('');
  fireEvent.click(screen.getByRole('checkbox'));
  expect(screen.queryByLabelText('Secret key')).toBeNull();
});

it('names the keys of a path that was saved before, which the server would use', async () => {
  await open({ ...ON_S3, earlier: [EARLIER] });
  expect(screen.getByText('Keys are saved. The access key ends in WXYZ.')).toBeInTheDocument();
  typeIn('Path', 'old');
  expect(screen.getByText('Keys are saved. The access key ends in AAAA.')).toBeInTheDocument();
  press('Replace the keys');
  expect(screen.getByText(/leave both empty to use the saved ones. The access key ends in AAAA/)).toBeInTheDocument();
});

it('forgets typed keys when disk is chosen', async () => {
  const { put } = await open(ON_DISK);
  typeAStore();
  fireEvent.click(screen.getByRole('radio', { name: 'Disk (default)' }));
  fireEvent.click(screen.getByRole('radio', { name: 'S3' }));
  expect(field('Bucket').value).toBe('test-bucket');
  expect(field('Access key').value).toBe('');
  expect(field('Secret key').value).toBe('');
  press('Save build storage');
  await waitFor(() => expect(put).toHaveBeenCalledWith(3, expect.objectContaining({ accessKey: '', secretKey: '' })));
});

it('goes back to the saved keys when disk is chosen and left again', async () => {
  await open(ON_S3);
  press('Replace the keys');
  typeIn('Access key', 'TEST-a');
  fireEvent.click(screen.getByRole('radio', { name: 'Disk (default)' }));
  fireEvent.click(screen.getByRole('radio', { name: 'S3' }));
  expect(screen.getByText('Keys are saved. The access key ends in WXYZ.')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Save build storage' })).toBeDisabled();
});

/** The inputs are the same ones before and after, so nothing else would empty them. */
it('empties the key inputs when the saved setting is shown and its keys cannot be read', async () => {
  const { get, put } = await open({ ...ON_S3, secretSet: false, accessKeyEnd: null });
  typeIn('Access key', 'TEST-a');
  typeIn('Secret key', 'TEST-s');
  put.mockRejectedValueOnce(new storeApi.StaleBuildStoreError('stale'));
  get.mockResolvedValue({ ...ON_S3, secretSet: false, accessKeyEnd: null, revision: 9 });
  press('Save build storage');
  fireEvent.click(await screen.findByRole('button', { name: 'show the saved one' }));
  expect(field('Access key').value).toBe('');
  expect(field('Secret key').value).toBe('');
});

it('keeps the fields open while a key is typed and removed again', async () => {
  await open(ON_S3);
  typeIn('Bucket', 'test-other');
  typeIn('Access key', 'TEST-a');
  typeIn('Bucket', 'test-bucket');
  expect(screen.getByRole('button', { name: 'Save build storage' })).toBeEnabled();
  typeIn('Access key', '');
  expect(field('Secret key')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Save build storage' })).toBeDisabled();
});

it('forgets a passed test when a key is typed', async () => {
  await open(ON_DISK);
  typeAStore();
  press('Test');
  expect(await screen.findByText(/The test passed/)).toBeInTheDocument();
  typeIn('Secret key', 'TEST-another-hidden');
  expect(screen.queryByText(/The test passed/)).toBeNull();
});

/** The saved keys behind the empty fields may be others now. */
it('forgets a passed test when somebody else saved in between', async () => {
  const { get, put } = await open(ON_S3);
  typeIn('Path', 'other');
  press('Test');
  expect(await screen.findByText(/The test passed/)).toBeInTheDocument();
  put.mockRejectedValueOnce(new storeApi.StaleBuildStoreError('stale'));
  get.mockResolvedValue({ ...ON_S3, accessKeyEnd: 'BBBB', revision: 9 });
  press('Save build storage');
  expect(await screen.findByText(/Somebody else changed the build storage/)).toBeInTheDocument();
  expect(screen.queryByText(/The test passed/)).toBeNull();
  expect(screen.getByText(/have not passed a test/)).toBeInTheDocument();
  expect(screen.getByText('Keys are saved. The access key ends in BBBB.')).toBeInTheDocument();
});
