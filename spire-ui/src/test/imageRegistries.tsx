import { fireEvent, screen, within } from '@testing-library/react';
import { vi } from 'vitest';
import ImageRegistries from '../components/image-registries/ImageRegistries';
import * as registryApi from '../components/image-registries/imageRegistriesApi';
import type { ImageRegistry } from '../components/image-registries/imageRegistriesApi';
import { renderWithQuery } from './queryWrapper';

export const FIRST: ImageRegistry = {
  id: 'TEST-1', address: 'registry.example.com', path: 'spired/checks', username: 'TEST-robot', secretSet: true,
  selected: true, revision: 3,
};
export const SECOND: ImageRegistry = {
  id: 'TEST-2', address: 'other.example.com', path: '', username: 'TEST-other', secretSet: true, selected: false, revision: 1,
};
export const FIRST_NAME = 'registry.example.com/spired/checks';

export const field = (name: string) => screen.getByLabelText<HTMLInputElement>(name);
export const typeIn = (name: string, value: string) => fireEvent.change(field(name), { target: { value } });
export const press = (name: string) => fireEvent.click(screen.getByRole('button', { name }));
export const rowOf = (text: string) => within(screen.getByText(text).closest('tr') as HTMLElement);

/** Opens the page on these registries. Each call of the API answers as the server does for a change that it accepts. */
export async function open(rows: ImageRegistry[]) {
  const spies = {
    list: vi.spyOn(registryApi, 'listImageRegistries').mockResolvedValue(rows),
    add: vi.spyOn(registryApi, 'addImageRegistry').mockResolvedValue([...rows, SECOND]),
    change: vi.spyOn(registryApi, 'changeImageRegistry').mockResolvedValue(rows),
    select: vi.spyOn(registryApi, 'selectImageRegistry')
      .mockImplementation(async id => rows.map(row => ({ ...row, selected: row.id === id }))),
    remove: vi.spyOn(registryApi, 'deleteImageRegistry').mockImplementation(async id => rows.filter(row => row.id !== id)),
    test: vi.spyOn(registryApi, 'testImageRegistry').mockResolvedValue({ ok: true, cause: null }),
  };
  const view = renderWithQuery(<ImageRegistries />);
  await screen.findByText(rows.length > 0 ? rows[0].address : 'No image registry yet');
  return { ...spies, view };
}

export function typeARegistry() {
  typeIn('Address', 'other.example.com');
  typeIn('Path', 'team/checks');
  typeIn('User name', 'TEST-other');
  typeIn('Secret', 'TEST-secret-hidden');
}
