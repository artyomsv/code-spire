import { screen } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import * as auth from '../../auth';
import { field, FIRST, press, SECOND, typeIn } from '../../test/imageRegistries';
import { renderWithQuery } from '../../test/queryWrapper';
import ImageRegistries from './ImageRegistries';

const PATH = '/api/settings/image-registries';
const HUB = { ...FIRST, address: 'docker.io', path: 'x' };
const WITH_PORT = { ...SECOND, address: 'docker.io:443', path: 'x' };

async function openWithConflict(rows = [HUB, WITH_PORT]) {
  const fetch = vi.spyOn(auth, 'apiFetch').mockImplementation(async (_, init) =>
    init?.method
      ? new Response('{"reason":"registry_exists"}', { status: 409 })
      : new Response(JSON.stringify(rows)));
  renderWithQuery(<ImageRegistries />);
  await screen.findByText(HUB.address);
  return fetch;
}

it.each([HUB, WITH_PORT])('explains how to retry an edit of $address/x without deleting either row', async row => {
  const fetch = await openWithConflict();
  press(`Edit ${row.address}/x`);
  press('Save registry');

  const alert = await screen.findByRole('alert');
  expect(alert).toHaveTextContent('Another row has the same address and path.');
  expect(alert).toHaveTextContent('you can delete the other row and try again.');
  expect(field('Address')).toHaveAttribute('aria-invalid', 'true');
  expect(field('Address')).toHaveAttribute('aria-describedby', alert.id);
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(fetch.mock.calls).toEqual([
    [PATH], [`${PATH}/${row.id}`, expect.objectContaining({ method: 'PUT' })], [PATH],
  ]);
});

it.each([
  { fieldName: 'Address', from: { ...SECOND, path: 'x' } },
  { fieldName: 'Path', from: { ...WITH_PORT, path: 'old' } },
])('asks for a correction when changing $fieldName would conflict with another login', async ({ fieldName, from }) => {
  await openWithConflict([HUB, from]);
  press(`Edit ${from.address}/${from.path}`);
  typeIn(fieldName, fieldName === 'Address' ? HUB.address : HUB.path);
  typeIn('Secret', 'TEST-secret');
  press('Save registry');

  const alert = await screen.findByRole('alert');
  expect(alert).toHaveTextContent('Correct the address or path and try again.');
  expect(alert).not.toHaveTextContent(/delete/i);
  expect(field('Address')).toHaveAttribute('aria-invalid', 'true');
});

it('offers to edit the saved registry or change the path when adding a duplicate', async () => {
  const fetch = await openWithConflict([HUB]);
  typeIn('Address', WITH_PORT.address);
  typeIn('Path', 'x');
  typeIn('User name', 'TEST-other');
  typeIn('Secret', 'TEST-secret');
  press('Save registry');

  expect(await screen.findByRole('alert')).toHaveTextContent('Edit that one, or type another path.');
  expect(field('Address')).toHaveAttribute('aria-invalid', 'true');
  expect(fetch.mock.calls).toEqual([
    [PATH], [PATH, expect.objectContaining({ method: 'POST' })], [PATH],
  ]);
});
