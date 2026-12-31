import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { expect, it } from 'vitest';
import { FIRST, FIRST_NAME, open, press, SECOND } from '../../test/imageRegistries';
import { invalidateLive } from '../../liveCache';
import { imageRegistriesKey, RegistryRefusedError } from './imageRegistriesApi';

const PILL = 'Saves images here';
const inDialog = () => within(screen.getByRole('dialog'));
const confirm = () => fireEvent.click(inDialog().getByRole('button', { name: 'Delete' }));

it('asks before it deletes, and Cancel deletes nothing', async () => {
  const { remove } = await open([FIRST, SECOND]);
  press('Delete other.example.com');
  const dialog = within(screen.getByRole('dialog'));
  expect(dialog.getByText('Delete “other.example.com”?')).toBeInTheDocument();
  expect(dialog.queryByText(/no place for images is left/)).toBeNull();
  fireEvent.click(dialog.getByRole('button', { name: 'Cancel' }));
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(remove).not.toHaveBeenCalled();
});

it('says what the delete of the selected one means, and selects no other', async () => {
  const { remove } = await open([FIRST, SECOND]);
  press(`Delete ${FIRST_NAME}`);
  const dialog = within(screen.getByRole('dialog'));
  expect(dialog.getByText(/no place for images is left then/)).toBeInTheDocument();
  fireEvent.click(dialog.getByRole('button', { name: 'Delete' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  expect(remove).toHaveBeenCalledWith('TEST-1', 3);
  expect(screen.queryByText(FIRST.address)).toBeNull();
  expect(screen.queryByText(PILL)).toBeNull();
  expect(screen.getByText(/No registry is selected/)).toBeInTheDocument();
});

it('keeps the dialog with the reason when a delete is refused', async () => {
  const { remove, list } = await open([FIRST, SECOND]);
  remove.mockRejectedValue(new RegistryRefusedError('registry_unknown'));
  list.mockResolvedValue([FIRST]);
  press('Delete other.example.com');
  fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete' }));
  expect(await within(screen.getByRole('dialog')).findByRole('alert')).toHaveTextContent('Somebody else deleted it');
  await waitFor(() => expect(screen.queryByText(SECOND.address)).toBeNull());
  expect(screen.getByRole('dialog')).toBeInTheDocument();
});

it('closes the edit form of a registry that is deleted', async () => {
  await open([FIRST, SECOND]);
  press('Edit other.example.com');
  press('Delete other.example.com');
  fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete' }));
  expect(await screen.findByRole('heading', { name: 'Add a registry' })).toBeInTheDocument();
});

/** Somebody else changed FIRST: the server has revision 9 of it, and refuses any other. */
async function openAChangedOne() {
  const page = await open([FIRST, SECOND]);
  const changed = { ...FIRST, path: 'theirs', username: 'TEST-theirs', revision: 9 };
  page.list.mockResolvedValue([changed, SECOND]);
  page.remove.mockImplementation(async (_id, revision) => {
    if (revision !== 9) throw new RegistryRefusedError('registry_changed');
    page.list.mockResolvedValue([SECOND]);
  });
  press(`Delete ${FIRST_NAME}`);
  return { ...page, changed };
}

it('says what a registry is now when somebody else changed it, and deletes that only on a second Delete', async () => {
  const { remove } = await openAChangedOne();
  confirm();
  const alert = await inDialog().findByRole('alert');
  expect(alert).toHaveTextContent('Somebody else changed this registry, so it was not deleted.');
  expect(alert).toHaveTextContent('It is now registry.example.com/theirs, and the app signs in as TEST-theirs.');
  expect(inDialog().getByText('Delete “registry.example.com/theirs”?')).toBeInTheDocument();
  expect(remove).toHaveBeenCalledTimes(1);
  expect(remove).toHaveBeenLastCalledWith('TEST-1', 3);
  confirm();
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  expect(remove).toHaveBeenLastCalledWith('TEST-1', 9);
  expect(screen.queryByText(FIRST.address)).toBeNull();
});

it('sends the revision that the dialog showed, also when the list behind it is newer', async () => {
  const { remove, list, client } = await open([FIRST, SECOND]);
  press(`Delete ${FIRST_NAME}`);
  list.mockResolvedValue([{ ...FIRST, path: 'theirs', revision: 9 }, SECOND]);
  await act(() => client.invalidateQueries({ queryKey: imageRegistriesKey }));
  expect(screen.getByText('theirs')).toBeInTheDocument();
  expect(inDialog().getByText(`Delete “${FIRST_NAME}”?`)).toBeInTheDocument();
  confirm();
  await waitFor(() => expect(remove).toHaveBeenCalledWith('TEST-1', 3));
});

it('follows a selection that moved while the dialog was open', async () => {
  const { list, client } = await open([FIRST, SECOND]);
  press('Delete other.example.com');
  expect(inDialog().queryByText(/no place for images is left/)).toBeNull();
  list.mockResolvedValue([{ ...FIRST, selected: false }, { ...SECOND, selected: true }]);
  await act(() => client.invalidateQueries({ queryKey: imageRegistriesKey }));
  expect(inDialog().getByText(/no place for images is left then/)).toBeInTheDocument();
});

it('does not take the old list for the present one when another read takes the place of its own', async () => {
  const { list, client, changed } = await openAChangedOne();
  list.mockReturnValue(new Promise(() => {}));
  confirm();
  await waitFor(() => expect(list).toHaveBeenCalledTimes(2));
  act(() => { void invalidateLive(client, imageRegistriesKey); });
  const alert = await inDialog().findByRole('alert');
  expect(alert).toHaveTextContent('so it was not deleted. The list is being read again. Try once more.');
  expect(alert).not.toHaveTextContent('It is now');
  list.mockResolvedValue([changed, SECOND]);
  confirm();
  expect(await inDialog().findByText('Delete “registry.example.com/theirs”?')).toBeInTheDocument();
});

it('says that a changed registry is gone when it is', async () => {
  const { list } = await openAChangedOne();
  list.mockResolvedValue([SECOND]);
  confirm();
  expect(await inDialog().findByRole('alert')).toHaveTextContent('Somebody else deleted it');
});

it('says that nothing was deleted when the changed registry cannot be read, and keeps the old revision', async () => {
  const { list, remove } = await openAChangedOne();
  list.mockRejectedValue(new Error('TEST-down'));
  confirm();
  expect(await inDialog().findByRole('alert')).toHaveTextContent('so it was not deleted. TEST-down');
  confirm();
  await waitFor(() => expect(remove).toHaveBeenCalledTimes(2));
  expect(remove).toHaveBeenLastCalledWith('TEST-1', 3);
});
