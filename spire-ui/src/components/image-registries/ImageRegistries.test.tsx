import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClientProvider } from '@tanstack/react-query';
import { expect, it, vi } from 'vitest';
import { createQueryClient } from '../../queryClient';
import { FIRST, FIRST_NAME, open, press, rowOf, SECOND } from '../../test/imageRegistries';
import { renderWithQuery } from '../../test/queryWrapper';
import ImageRegistries from './ImageRegistries';
import * as registryApi from './imageRegistriesApi';
import { imageRegistriesKey, RegistryRefusedError } from './imageRegistriesApi';

const PILL = 'Saves images here';

it('shows an honest empty state, with the form to add the first one', async () => {
  await open([]);
  expect(screen.getByText('No image registry yet')).toBeInTheDocument();
  expect(screen.queryByRole('table')).toBeNull();
  expect(screen.getByRole('heading', { name: 'Add a registry' })).toBeInTheDocument();
});

it('does not take a failed read for an empty list, and reads again on request', async () => {
  const list = vi.spyOn(registryApi, 'listImageRegistries').mockRejectedValue(new Error('TEST-down'));
  renderWithQuery(<ImageRegistries />);
  expect(await screen.findByRole('alert')).toHaveTextContent('Could not load the image registries: TEST-down');
  expect(screen.queryByText('No image registry yet')).toBeNull();
  list.mockResolvedValue([FIRST]);
  press('Retry loading the image registries');
  expect(await screen.findByText(FIRST.address)).toBeInTheDocument();
});

// Task 10 of docs/superpowers/plans/2026-12-30-verify-tool-blocks.md takes this sentence and this test out: a check uses them then.
it('says that no check uses the images yet', async () => {
  await open([FIRST]);
  expect(screen.getByText(/No check uses these images yet\.$/)).toHaveClass('prov-note');
});

it('shows each registry with its path, its user and its state', async () => {
  await open([FIRST, SECOND]);
  const first = rowOf(FIRST.address);
  expect(first.getByText('spired/checks')).toBeInTheDocument();
  expect(first.getByText('TEST-robot')).toBeInTheDocument();
  expect(first.getByText(PILL)).toHaveClass('soft-pill', 'good');
  expect(first.queryByRole('button', { name: /^Save images here/ })).toBeNull();
  expect(rowOf(SECOND.address).getByText('Not selected')).toBeInTheDocument();
});

it('moves the green pill to one row only', async () => {
  const { select } = await open([FIRST, SECOND]);
  press('Save images here: other.example.com');
  expect(await screen.findByText('other.example.com is selected.')).toBeInTheDocument();
  expect(rowOf(SECOND.address).getByText(PILL)).toBeInTheDocument();
  expect(select).toHaveBeenCalledWith('TEST-2');
  expect(screen.getAllByText(PILL)).toHaveLength(1);
  expect(screen.getByRole('button', { name: `Save images here: ${FIRST_NAME}` })).toBeEnabled();
});

it('gives the keyboard to Edit of the row that was selected', async () => {
  await open([FIRST, SECOND]);
  const pressed = screen.getByRole('button', { name: 'Save images here: other.example.com' });
  pressed.focus();
  fireEvent.click(pressed);
  await waitFor(() => expect(screen.getByRole('button', { name: 'Edit other.example.com' })).toHaveFocus());
});

it('locks the page while one is being selected', async () => {
  const { select } = await open([FIRST, SECOND]);
  let answer = () => {};
  select.mockReturnValue(new Promise<void>(resolve => { answer = resolve; }));
  press('Save images here: other.example.com');
  expect(await screen.findByRole('button', { name: 'Selecting… other.example.com' })).toBeDisabled();
  expect(screen.getByRole('button', { name: `Delete ${FIRST_NAME}` })).toBeDisabled();
  expect(screen.getByRole('button', { name: 'Save registry' })).toBeDisabled();
  answer();
  await waitFor(() => expect(screen.getByRole('button', { name: 'Save registry' })).toBeEnabled());
});

it('stays locked until the list after a change was read', async () => {
  const { list } = await open([FIRST, SECOND]);
  let answer: (rows: registryApi.ImageRegistry[]) => void = () => {};
  list.mockReturnValue(new Promise(resolve => { answer = resolve; }));
  press('Save images here: other.example.com');
  await waitFor(() => expect(list).toHaveBeenCalledTimes(2));
  expect(screen.getByRole('button', { name: 'Selecting… other.example.com' })).toBeDisabled();
  answer([{ ...FIRST, selected: false }, { ...SECOND, selected: true }]);
  await waitFor(() => expect(screen.getByRole('button', { name: 'Save registry' })).toBeEnabled());
  expect(rowOf(SECOND.address).getByText(PILL)).toBeInTheDocument();
});

it('says that a registry is selected also when the list cannot be read after it', async () => {
  const { list } = await open([FIRST, SECOND]);
  list.mockRejectedValue(new Error('TEST-down'));
  press('Save images here: other.example.com');
  expect(await screen.findByText('other.example.com is selected.')).toBeInTheDocument();
  expect(screen.getByRole('alert')).toHaveTextContent('Could not load the image registries: TEST-down');
  expect(screen.getByRole('button', { name: 'Edit other.example.com' })).toBeDisabled();
});

it('gives the keyboard back to the pressed button when the list cannot be read after a selection', async () => {
  const { list } = await open([FIRST, SECOND]);
  list.mockRejectedValue(new Error('TEST-down'));
  const pressed = screen.getByRole('button', { name: 'Save images here: other.example.com' });
  pressed.focus();
  fireEvent.click(pressed);
  // A browser takes the focus from a button that becomes disabled, and jsdom does not.
  pressed.blur();
  await screen.findByText('other.example.com is selected.');
  await waitFor(() => expect(screen.getByRole('button', { name: 'Save images here: other.example.com' })).toHaveFocus());
});

it('says why a registry was not selected, and reads the list again when it is gone', async () => {
  const { list, select } = await open([FIRST, SECOND]);
  select.mockRejectedValue(new RegistryRefusedError('registry_unknown'));
  list.mockResolvedValue([FIRST]);
  press('Save images here: other.example.com');
  expect(await screen.findByRole('alert')).toHaveTextContent('Somebody else deleted it');
  await waitFor(() => expect(screen.queryByText(SECOND.address)).toBeNull());
});

it('says so when none of the registries is selected', async () => {
  await open([SECOND]);
  expect(screen.getByText(/No registry is selected, so there is no place for images/)).toBeInTheDocument();
});

it.each([
  [true, 'Selected, but not usable'],
  [false, 'Not usable'],
])('never shows a registry that cannot be used as green (selected: %s)', async (selected, words) => {
  await open([{ ...FIRST, secretSet: false, selected }]);
  const row = rowOf(FIRST.address);
  expect(row.getByText(words)).toHaveClass('warn');
  expect(row.getByText(/The saved secret or the address cannot be used/)).toBeInTheDocument();
  expect(screen.queryByText(PILL)).toBeNull();
  expect(row.getByRole('button', { name: `Edit ${FIRST_NAME}` })).toBeEnabled();
});

it('opens Edit and Delete only after a read of this visit', async () => {
  const client = createQueryClient();
  client.setQueryData(imageRegistriesKey, [FIRST]);
  let answer: (rows: registryApi.ImageRegistry[]) => void = () => {};
  vi.spyOn(registryApi, 'listImageRegistries').mockReturnValue(new Promise(resolve => { answer = resolve; }));
  render(<QueryClientProvider client={client}><ImageRegistries /></QueryClientProvider>);
  expect(screen.getByRole('button', { name: `Edit ${FIRST_NAME}` })).toBeDisabled();
  expect(screen.getByRole('button', { name: `Delete ${FIRST_NAME}` })).toBeDisabled();
  expect(screen.getByText(/This is the last list that was read/)).toBeInTheDocument();
  answer([FIRST]);
  await waitFor(() => expect(screen.getByRole('button', { name: `Edit ${FIRST_NAME}` })).toBeEnabled());
  expect(screen.getByRole('button', { name: `Delete ${FIRST_NAME}` })).toBeEnabled();
});
