import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClientProvider } from '@tanstack/react-query';
import { expect, it, vi } from 'vitest';
import BuildStoreCard from './BuildStoreCard';
import * as storeApi from '../buildStoreApi';
import type { BuildStoreSetting, BuildStoreValues } from '../buildStoreApi';
import { createQueryClient } from '../queryClient';
import { renderWithQuery } from '../test/queryWrapper';

const ON_DISK: BuildStoreSetting = {
  kind: 'DISK', endpoint: null, region: null, bucket: null, path: null, pathStyle: null, accessKeyEnd: null,
  secretSet: false, revision: 3, retired: 0,
};
const ON_S3: BuildStoreSetting = {
  kind: 'S3', endpoint: 'https://s3.example.com', region: 'us-east-1', bucket: 'test-bucket', path: 'builds',
  pathStyle: true, accessKeyEnd: 'WXYZ', secretSet: true, revision: 4, retired: 0,
};

/** What the server would answer to a save. */
function stored(revision: number, values: BuildStoreValues | null): BuildStoreSetting {
  if (!values) return { ...ON_DISK, revision: revision + 1, retired: 1 };
  const { endpoint, region, bucket, path, pathStyle } = values;
  return { ...ON_S3, endpoint, region: region || 'us-east-1', bucket, path, pathStyle, revision: revision + 1 };
}

const field = (name: string) => screen.getByLabelText<HTMLInputElement>(name);
const type = (name: string, value: string) => fireEvent.change(field(name), { target: { value } });
const press = (name: string) => fireEvent.click(screen.getByRole('button', { name }));

async function open(setting: BuildStoreSetting) {
  const get = vi.spyOn(storeApi, 'getBuildStore').mockResolvedValue(setting);
  const put = vi.spyOn(storeApi, 'putBuildStore').mockImplementation(async (revision, values) => stored(revision, values));
  const test = vi.spyOn(storeApi, 'testBuildStore').mockResolvedValue({ ok: true, cause: null });
  const view = renderWithQuery(<BuildStoreCard />);
  await screen.findByRole('radio', { name: 'Disk (default)' });
  return { get, put, test, view };
}

function typeAStore() {
  fireEvent.click(screen.getByRole('radio', { name: 'S3' }));
  type('Address', 'https://s3.example.com');
  type('Bucket', 'test-bucket');
  type('Path', 'builds');
  type('Access key', 'TEST-access-WXYZ');
  type('Secret key', 'TEST-secret-hidden');
}

it('starts on disk, with no store fields, nothing to save and a word on what is not used yet', async () => {
  await open(ON_DISK);
  expect(screen.getByRole<HTMLInputElement>('radio', { name: 'Disk (default)' }).checked).toBe(true);
  expect(screen.queryByLabelText('Address')).toBeNull();
  expect(screen.queryByRole('button', { name: 'Test' })).toBeNull();
  expect(screen.getByRole('button', { name: 'Save build storage' })).toBeDisabled();
  expect(screen.getByText(/every build is still kept on disk/)).toBeInTheDocument();
  expect(screen.getByText(/builds that wait already stay where they are/)).toBeInTheDocument();
});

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
  type('Path', 'other');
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
  type('Access key', 'TEST-new');
  type('Secret key', 'TEST-new-secret');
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

it('asks for keys again for another bucket', async () => {
  await open(ON_S3);
  type('Bucket', 'test-other');
  expect(field('Secret key').value).toBe('');
});

it('goes back to disk and sends no store', async () => {
  const { put } = await open(ON_S3);
  fireEvent.click(screen.getByRole('radio', { name: 'Disk (default)' }));
  press('Save build storage');
  await waitFor(() => expect(put).toHaveBeenCalledWith(4, null));
  expect(await screen.findByText('Earlier S3 places that are kept with their keys: 1.')).toBeInTheDocument();
});

it('warns until a test passed, and again after an edit', async () => {
  const { put, test } = await open(ON_DISK);
  typeAStore();
  const warning = /have not passed a test/;
  expect(screen.getByText(warning)).toBeInTheDocument();
  press('Test');
  expect(await screen.findByText(/The test passed/)).toBeInTheDocument();
  expect(test).toHaveBeenCalledWith(expect.objectContaining({ bucket: 'test-bucket', secretKey: 'TEST-secret-hidden' }));
  expect(screen.queryByText(warning)).toBeNull();
  expect(put).not.toHaveBeenCalled();
  type('Region', 'eu-north-1');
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
  type('Address', 'http://10.0.0.7:9000');
  expect(screen.getByText(/is not encrypted/)).toBeInTheDocument();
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
