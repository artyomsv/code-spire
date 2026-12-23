import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClientProvider } from '@tanstack/react-query';
import { expect, it, vi } from 'vitest';
import BuildStoreCard from './BuildStoreCard';
import * as storeApi from '../buildStoreApi';
import type { BuildStoreSetting } from '../buildStoreApi';
import { createQueryClient } from '../queryClient';
import { field, ON_DISK, ON_S3, open, press, typeAStore, typeIn } from '../test/buildStoreCard';
import { renderWithQuery } from '../test/queryWrapper';

it('starts on disk, with no store fields, nothing to save and a word on what is not used yet', async () => {
  await open(ON_DISK);
  expect(screen.getByRole<HTMLInputElement>('radio', { name: 'Disk (default)' }).checked).toBe(true);
  expect(screen.queryByLabelText('Address')).toBeNull();
  expect(screen.queryByRole('button', { name: 'Test' })).toBeNull();
  expect(screen.getByRole('button', { name: 'Save build storage' })).toBeDisabled();
  expect(screen.getByText(/everything still reads the disk/)).toBeInTheDocument();
  expect(screen.getByText(/builds that wait already stay where they are/)).toBeInTheDocument();
});

it('shows the new setting when a test comes too late', async () => {
  const { get, test } = await open(ON_S3);
  test.mockRejectedValueOnce(new storeApi.StaleBuildStoreError('stale'));
  get.mockResolvedValue({ ...ON_S3, accessKeyEnd: 'BBBB', revision: 9 });
  press('Test');
  expect(await screen.findByText(/Somebody else changed the build storage/)).toBeInTheDocument();
  press('Test');
  await waitFor(() => expect(test).toHaveBeenLastCalledWith(9, expect.anything()));
});

it('says so when the new setting cannot be read after a late save', async () => {
  const { get, put } = await open(ON_S3);
  typeIn('Path', 'other');
  put.mockRejectedValueOnce(new storeApi.StaleBuildStoreError('stale'));
  get.mockRejectedValue(new Error('Failed to load the build storage (500)'));
  press('Save build storage');
  expect(await screen.findByRole('alert')).toHaveTextContent('Failed to load the build storage (500)');
  expect(field('Path').value).toBe('other');
});

it('goes back to disk and sends no store', async () => {
  const { put } = await open(ON_S3);
  fireEvent.click(screen.getByRole('radio', { name: 'Disk (default)' }));
  press('Save build storage');
  await waitFor(() => expect(put).toHaveBeenCalledWith(4, null));
  expect(await screen.findByRole('region', { name: 'Earlier S3 places' })).toHaveTextContent('path old');
});

it('warns until a test passed, and again after an edit', async () => {
  const { put, test } = await open(ON_DISK);
  typeAStore();
  const warning = /have not passed a test/;
  expect(screen.getByText(warning)).toBeInTheDocument();
  press('Test');
  expect(await screen.findByText(/The test passed/)).toBeInTheDocument();
  expect(test).toHaveBeenCalledWith(3, expect.objectContaining({ bucket: 'test-bucket', secretKey: 'TEST-secret-hidden' }));
  expect(screen.queryByText(warning)).toBeNull();
  expect(put).not.toHaveBeenCalled();
  typeIn('Region', 'eu-north-1');
  expect(screen.getByText(warning)).toBeInTheDocument();
  expect(screen.queryByText(/The test passed/)).toBeNull();
});

it('says in words what a failed test found, and still lets it be saved', async () => {
  const { test } = await open(ON_DISK);
  test.mockResolvedValue({ ok: false, cause: 'no_such_bucket' });
  typeAStore();
  press('Test');
  expect(await screen.findByText('The store has no bucket with this name.')).toBeInTheDocument();
  expect(screen.getByText(/have not passed a test/)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Save build storage' })).toBeEnabled();
});

it('warns about http and not about https', async () => {
  await open(ON_S3);
  expect(screen.queryByText(/is not encrypted/)).toBeNull();
  typeIn('Address', 'http://10.0.0.7:9000');
  expect(screen.getByText(/is not encrypted/)).toHaveTextContent('nobody on the network can read them');
});

it('locks the fields and both buttons while it works, and sends one request', async () => {
  const { test } = await open(ON_S3);
  let answer: (result: storeApi.BuildStoreTestResult) => void = () => {};
  test.mockReturnValue(new Promise(resolve => { answer = resolve; }));
  const button = screen.getByRole('button', { name: 'Test' });
  fireEvent.click(button);
  fireEvent.click(button);
  expect(await screen.findByRole('button', { name: 'Testing…' })).toBeDisabled();
  expect(screen.getByRole('group', { name: 'Where finished builds are kept' })).toBeDisabled();
  expect(screen.getByRole('button', { name: 'Save build storage' })).toBeDisabled();
  answer({ ok: true, cause: null });
  expect(await screen.findByText(/The test passed/)).toBeInTheDocument();
  expect(test).toHaveBeenCalledTimes(1);
});

it('keeps what was typed after a save that came too late, and saves it over the new setting on request', async () => {
  const { get, put } = await open(ON_DISK);
  typeAStore();
  put.mockRejectedValueOnce(new storeApi.StaleBuildStoreError('stale'));
  get.mockResolvedValue({ ...ON_S3, bucket: 'test-of-somebody', revision: 9 });
  press('Save build storage');
  expect(await screen.findByText(/Somebody else changed the build storage/)).toHaveTextContent('test-of-somebody');
  expect(field('Bucket').value).toBe('test-bucket');
  expect(field('Secret key').value).toBe('TEST-secret-hidden');
  press('Save build storage');
  await waitFor(() => expect(put).toHaveBeenLastCalledWith(9, expect.objectContaining({ bucket: 'test-bucket' })));
  expect(await screen.findByText('Build storage is saved.')).toBeInTheDocument();
  expect(screen.queryByText(/Somebody else changed/)).toBeNull();
});

it('shows the setting of the other admin on request and forgets the typed keys', async () => {
  const { get, put } = await open(ON_DISK);
  typeAStore();
  put.mockRejectedValueOnce(new storeApi.StaleBuildStoreError('stale'));
  get.mockResolvedValue({ ...ON_S3, bucket: 'test-of-somebody', revision: 9 });
  press('Save build storage');
  fireEvent.click(await screen.findByRole('button', { name: 'show the saved one' }));
  expect(field('Bucket').value).toBe('test-of-somebody');
  expect(screen.queryByLabelText('Secret key')).toBeNull();
  expect(screen.queryByText(/Somebody else changed/)).toBeNull();
});

it('shows a refusal and keeps what was typed', async () => {
  const { put } = await open(ON_DISK);
  typeAStore();
  put.mockRejectedValue(new Error('The bucket name must not look like an IP address.'));
  press('Save build storage');
  expect(await screen.findByRole('alert')).toHaveTextContent('must not look like an IP address');
  expect(field('Secret key').value).toBe('TEST-secret-hidden');
});

it('fills from a read made on this visit, not from the cache', async () => {
  const client = createQueryClient();
  client.setQueryData(storeApi.buildStoreKey, { ...ON_S3, bucket: 'test-old' });
  let answer: (setting: BuildStoreSetting) => void = () => {};
  vi.spyOn(storeApi, 'getBuildStore').mockReturnValue(new Promise(resolve => { answer = resolve; }));
  render(<QueryClientProvider client={client}><BuildStoreCard /></QueryClientProvider>);
  expect(screen.getByText('Reading the build storage…')).toBeInTheDocument();
  expect(screen.queryByLabelText('Bucket')).toBeNull();
  answer(ON_S3);
  expect((await screen.findByLabelText<HTMLInputElement>('Bucket')).value).toBe('test-bucket');
});

it('says so when the setting cannot be read', async () => {
  vi.spyOn(storeApi, 'getBuildStore').mockRejectedValue(new Error('Failed to load the build storage (500)'));
  renderWithQuery(<BuildStoreCard />);
  expect(await screen.findByText('Failed to load the build storage (500)')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Save build storage' })).toBeNull();
});
