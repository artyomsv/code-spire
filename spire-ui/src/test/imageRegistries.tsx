import { QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { vi } from 'vitest';
import ImageRegistries from '../components/image-registries/ImageRegistries';
import * as registryApi from '../components/image-registries/imageRegistriesApi';
import type { ImageRegistry } from '../components/image-registries/imageRegistriesApi';
import { createQueryClient } from '../queryClient';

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

/** Opens the page on these registries. The calls share one list, as on the server: what a change did is seen in the next read. */
export async function open(rows: ImageRegistry[]) {
  let saved = rows;
  const spies = {
    list: vi.spyOn(registryApi, 'listImageRegistries').mockImplementation(async () => saved),
    add: vi.spyOn(registryApi, 'addImageRegistry').mockImplementation(async () => { saved = [...saved, SECOND]; }),
    change: vi.spyOn(registryApi, 'changeImageRegistry').mockResolvedValue(undefined),
    select: vi.spyOn(registryApi, 'selectImageRegistry')
      .mockImplementation(async id => { saved = saved.map(row => ({ ...row, selected: row.id === id })); }),
    remove: vi.spyOn(registryApi, 'deleteImageRegistry')
      .mockImplementation(async id => { saved = saved.filter(row => row.id !== id); }),
    test: vi.spyOn(registryApi, 'testImageRegistry').mockResolvedValue({ ok: true, cause: null }),
  };
  const client = createQueryClient();
  const view = render(<QueryClientProvider client={client}><ImageRegistries /></QueryClientProvider>);
  await screen.findByText(rows.length > 0 ? rows[0].address : 'No image registry yet');
  return { ...spies, client, view };
}

export function typeARegistry() {
  typeIn('Address', 'other.example.com');
  typeIn('Path', 'team/checks');
  typeIn('User name', 'TEST-other');
  typeIn('Secret', 'TEST-secret-hidden');
}
