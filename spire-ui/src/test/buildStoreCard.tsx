import { fireEvent, screen } from '@testing-library/react';
import { vi } from 'vitest';
import * as storeApi from '../buildStoreApi';
import type { BuildStoreSetting, BuildStoreValues, EarlierPlace } from '../buildStoreApi';
import BuildStoreCard from '../components/BuildStoreCard';
import { renderWithQuery } from './queryWrapper';

export const ON_DISK: BuildStoreSetting = {
  kind: 'DISK', endpoint: null, region: null, bucket: null, path: null, pathStyle: null, accessKeyEnd: null,
  secretSet: false, revision: 3, earlier: [],
};
export const ON_S3: BuildStoreSetting = {
  kind: 'S3', endpoint: 'https://s3.example.com', region: 'us-east-1', bucket: 'test-bucket', path: 'builds',
  pathStyle: true, accessKeyEnd: 'WXYZ', secretSet: true, revision: 4, earlier: [],
};
export const EARLIER: EarlierPlace = {
  id: '00000000-0000-0000-0000-000000000001', waitingBuilds: 0, newestKeptAt: null, newestSentAt: null, endpoint: 'https://s3.example.com', bucket: 'test-bucket', path: 'old', pathStyle: true, accessKeyEnd: 'AAAA',
  secretSet: true,
};

/** What the server would answer to a save. */
export function stored(revision: number, values: BuildStoreValues | null): BuildStoreSetting {
  if (!values) return { ...ON_DISK, revision: revision + 1, earlier: [EARLIER] };
  const { endpoint, region, bucket, path, pathStyle } = values;
  return { ...ON_S3, endpoint, region: region || 'us-east-1', bucket, path, pathStyle, revision: revision + 1 };
}

export const field = (name: string) => screen.getByLabelText<HTMLInputElement>(name);
export const typeIn = (name: string, value: string) => fireEvent.change(field(name), { target: { value } });
export const press = (name: string) => fireEvent.click(screen.getByRole('button', { name }));

export async function open(setting: BuildStoreSetting) {
  const get = vi.spyOn(storeApi, 'getBuildStore').mockResolvedValue(setting);
  const put = vi.spyOn(storeApi, 'putBuildStore').mockImplementation(async (revision, values) => stored(revision, values));
  const test = vi.spyOn(storeApi, 'testBuildStore').mockResolvedValue({ ok: true, cause: null });
  const view = renderWithQuery(<BuildStoreCard />);
  await screen.findByRole('radio', { name: 'Disk (default)' });
  return { get, put, test, view };
}

export function typeAStore() {
  fireEvent.click(screen.getByRole('radio', { name: 'S3' }));
  typeIn('Address', 'https://s3.example.com');
  typeIn('Bucket', 'test-bucket');
  typeIn('Path', 'builds');
  typeIn('Access key', 'TEST-access-WXYZ');
  typeIn('Secret key', 'TEST-secret-hidden');
}
