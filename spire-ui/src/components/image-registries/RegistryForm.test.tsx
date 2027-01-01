import { fireEvent, screen, waitFor } from '@testing-library/react';
import { expect, it } from 'vitest';
import { field, FIRST, FIRST_NAME, open, press, SECOND, typeARegistry, typeIn } from '../../test/imageRegistries';
import { RegistryRefusedError, type RegistryTestResult } from './imageRegistriesApi';

const PASSED = 'Test passed: the app can save and read images here.';
const NEW_VALUES = {
  address: 'other.example.com', path: 'team/checks', username: 'TEST-other', secret: 'TEST-secret-hidden',
};

it('adds a registry, shows it, and empties the form', async () => {
  const { add } = await open([FIRST]);
  typeARegistry();
  press('Save registry');
  expect(await screen.findByText('The registry is saved.')).toBeInTheDocument();
  expect(add).toHaveBeenCalledWith(NEW_VALUES);
  expect(screen.getByText(SECOND.address)).toBeInTheDocument();
  for (const name of ['Address', 'Path', 'User name', 'Secret']) expect(field(name).value).toBe('');
});

it('tests what is typed and saves nothing', async () => {
  const { add, test } = await open([]);
  typeARegistry();
  press('Test');
  expect(await screen.findByText(PASSED)).toHaveClass('modal-ok');
  expect(screen.queryByText(/stranger/)).toBeNull();
  expect(test).toHaveBeenCalledWith(null, NEW_VALUES);
  expect(add).not.toHaveBeenCalled();
});

it.each([
  ['Address', 'third.example.com'],
  ['Secret', 'TEST-secret-new'],
])('forgets a passed test when %s changes', async (name, value) => {
  await open([]);
  typeARegistry();
  press('Test');
  await screen.findByText(PASSED);
  typeIn(name, value);
  expect(screen.queryByText(PASSED)).toBeNull();
});

it.each([
  ['refused_login', 'The registry did not accept the user name and the secret.'],
  ['TEST_new_cause', 'The test did not pass, for a reason that this page does not know: TEST_new_cause.'],
])('says in words what a failed test found (%s)', async (cause, sentence) => {
  const { test } = await open([]);
  test.mockResolvedValue({ ok: false, cause });
  typeARegistry();
  press('Test');
  expect(await screen.findByRole('alert')).toHaveTextContent(sentence);
  expect(screen.queryByText(PASSED)).toBeNull();
});

it('shows that a test runs, and sends one request', async () => {
  const { test } = await open([FIRST]);
  let answer: (result: RegistryTestResult) => void = () => {};
  test.mockReturnValue(new Promise(resolve => { answer = resolve; }));
  typeARegistry();
  const button = screen.getByRole('button', { name: 'Test' });
  fireEvent.click(button);
  fireEvent.click(button);
  expect(await screen.findByRole('button', { name: 'Testing…' })).toBeDisabled();
  expect(screen.getByText(/This can take 30 seconds/)).toBeInTheDocument();
  expect(screen.getByRole('group', { name: 'Add a registry' })).toBeDisabled();
  expect(screen.getByRole('button', { name: `Edit ${FIRST_NAME}` })).toBeDisabled();
  answer({ ok: true, cause: null });
  expect(await screen.findByText(PASSED)).toBeInTheDocument();
  expect(screen.queryByText(/This can take 30 seconds/)).toBeNull();
  expect(test).toHaveBeenCalledTimes(1);
});

it('gives the keyboard back to Test when the test ends', async () => {
  await open([]);
  typeARegistry();
  press('Test');
  await screen.findByText(PASSED);
  await waitFor(() => expect(screen.getByRole('button', { name: 'Test' })).toHaveFocus());
});

it('leaves the keyboard where a person went while the test ran', async () => {
  const { test } = await open([]);
  let answer: (result: RegistryTestResult) => void = () => {};
  test.mockReturnValue(new Promise(resolve => { answer = resolve; }));
  const elsewhere = document.body.appendChild(document.createElement('button'));
  typeARegistry();
  press('Test');
  elsewhere.focus();
  answer({ ok: true, cause: null });
  await screen.findByText(PASSED);
  expect(elsewhere).toHaveFocus();
  elsewhere.remove();
});

it('asks for the secret of a new registry before it sends anything', async () => {
  const { add, test } = await open([]);
  typeIn('Address', 'other.example.com');
  typeIn('User name', 'TEST-other');
  press('Test');
  expect(screen.getByRole('alert')).toHaveTextContent('Type the secret.');
  expect(field('Secret')).toHaveFocus();
  expect(field('Secret')).toBeInvalid();
  press('Save registry');
  expect(add).not.toHaveBeenCalled();
  expect(test).not.toHaveBeenCalled();
});

it('never shows a saved secret in the edit form, and keeps it when the field stays empty', async () => {
  const { change } = await open([FIRST]);
  press(`Edit ${FIRST_NAME}`);
  expect(screen.getByRole('heading', { name: 'Edit registry' })).toBeInTheDocument();
  expect(field('Address').value).toBe('registry.example.com');
  expect(field('Address')).toHaveFocus();
  expect(field('Path').value).toBe('spired/checks');
  expect(field('User name').value).toBe('TEST-robot');
  expect(field('Secret').value).toBe('');
  expect(field('Secret')).toHaveAttribute('type', 'password');
  expect(field('Secret')).toHaveAttribute('placeholder', 'Saved. Type to replace it');
  press('Save registry');
  await waitFor(() => expect(change).toHaveBeenCalledWith('TEST-1', 3,
    { address: 'registry.example.com', path: 'spired/checks', username: 'TEST-robot', secret: '' }));
  expect(await screen.findByRole('heading', { name: 'Add a registry' })).toBeInTheDocument();
  await waitFor(() => expect(screen.getByRole('button', { name: `Edit ${FIRST_NAME}` })).toHaveFocus());
});

it('tests a saved registry with its saved secret', async () => {
  const { test } = await open([FIRST]);
  press(`Edit ${FIRST_NAME}`);
  press('Test');
  await screen.findByText(PASSED);
  expect(test).toHaveBeenCalledWith('TEST-1', expect.objectContaining({ secret: '' }));
});

it.each([
  ['Address', 'third.example.com'],
  ['Path', 'other'],
  ['User name', 'TEST-third'],
])('asks for the secret again when %s was changed, before it sends anything', async (name, value) => {
  const { change, test } = await open([FIRST]);
  press(`Edit ${FIRST_NAME}`);
  typeIn(name, value);
  expect(screen.getByText(/so type the secret again/)).toBeInTheDocument();
  expect(field('Secret')).toHaveAttribute('placeholder', '');
  press('Save registry');
  press('Test');
  expect(screen.getByRole('alert')).toHaveTextContent('Type the secret.');
  expect(change).not.toHaveBeenCalled();
  expect(test).not.toHaveBeenCalled();
  typeIn('Secret', 'TEST-secret-new');
  press('Save registry');
  await waitFor(() => expect(change).toHaveBeenCalledWith('TEST-1', 3, expect.objectContaining({ secret: 'TEST-secret-new' })));
});

it('sends a secret of a no-break space, which is a secret for the server', async () => {
  const { add } = await open([]);
  typeARegistry();
  typeIn('Secret', '\u00a0');
  press('Save registry');
  await waitFor(() => expect(add).toHaveBeenCalledWith({ ...NEW_VALUES, secret: '\u00a0' }));
});

it('lets every field of an unusable registry be changed, and asks for its secret', async () => {
  const { change } = await open([{ ...FIRST, secretSet: false }]);
  press(`Edit ${FIRST_NAME}`);
  expect(screen.getByText(/Check each field, and type the secret again/)).toBeInTheDocument();
  expect(field('Secret')).toHaveAttribute('placeholder', '');
  for (const name of ['Address', 'Path', 'User name', 'Secret']) expect(field(name)).toBeEnabled();
  press('Save registry');
  expect(screen.getByRole('alert')).toHaveTextContent('Type the secret.');
  expect(change).not.toHaveBeenCalled();
});

it('puts a refusal on its field and keeps what was typed', async () => {
  const { add } = await open([]);
  add.mockRejectedValue(new RegistryRefusedError('registry_path_invalid'));
  typeARegistry();
  press('Save registry');
  expect(await screen.findByRole('alert')).toHaveTextContent('The path is not valid.');
  await waitFor(() => expect(field('Path')).toHaveFocus());
  expect(field('Path')).toBeInvalid();
  expect(field('Address')).toBeValid();
  expect(field('Secret').value).toBe('TEST-secret-hidden');
});

it('keeps what was typed when somebody else saved first, and then saves over the new values', async () => {
  const { change, list } = await open([FIRST]);
  press(`Edit ${FIRST_NAME}`);
  typeIn('Path', 'mine');
  typeIn('Secret', 'TEST-secret-new');
  change.mockRejectedValueOnce(new RegistryRefusedError('registry_changed'));
  list.mockResolvedValue([{ ...FIRST, path: 'theirs', revision: 9 }]);
  press('Save registry');
  expect(await screen.findByRole('alert')).toHaveTextContent('It is now registry.example.com/theirs');
  expect(field('Path').value).toBe('mine');
  expect(field('Secret').value).toBe('TEST-secret-new');
  press('Save registry');
  await waitFor(() => expect(change).toHaveBeenLastCalledWith('TEST-1', 9, expect.objectContaining({ path: 'mine' })));
});

it('leaves an edit without a change on Cancel, and gives the keyboard back', async () => {
  const { change } = await open([FIRST]);
  press(`Edit ${FIRST_NAME}`);
  typeIn('Path', 'other');
  press('Cancel');
  expect(screen.getByRole('heading', { name: 'Add a registry' })).toBeInTheDocument();
  expect(field('Path').value).toBe('');
  expect(change).not.toHaveBeenCalled();
  expect(screen.getByRole('button', { name: `Edit ${FIRST_NAME}` })).toHaveFocus();
});
