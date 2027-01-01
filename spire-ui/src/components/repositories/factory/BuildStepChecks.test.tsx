import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as build from './buildDefaultsApi';
import { TEST_TOOLS } from './checks/testTools';
import { buildSetup } from './factoryFixtures';
import { renderFactory, step, stubFactoryApis } from './factoryTestSetup';

// Each check of a build setup has its own tools, and the save sends both lists in one order.
beforeEach(stubFactoryApis);

const types = ['INPUT', 'CACHED_INPUT', 'CACHE_WRITE', 'OUTPUT', 'REASONING'];
const offer = (more: Partial<build.BuildOptions>) => vi.mocked(build.buildOptions).mockResolvedValue({
  harnesses: ['codex'], buildHarnesses: ['codex'], subscriptionHarnesses: [], reportedTypes: { codex: types }, ...more });
const saveButton = () => screen.getByRole('button', { name: 'Save build setup' });

async function change(saved: Partial<build.BuildDefaults>) {
  vi.mocked(build.buildDefaults).mockResolvedValue(buildSetup({ revision: 2, baseBranch: 'main', harness: 'codex', model: 'TEST-model', ...saved }));
  renderFactory();
  fireEvent.click(within(await step(5)).getByRole('button', { name: 'Change' }));
  await screen.findByRole('button', { name: 'Save build setup' });
}
async function save() {
  await waitFor(() => expect(saveButton()).toBeEnabled());
  fireEvent.click(saveButton());
  await waitFor(() => expect(build.saveBuildDefaults).toHaveBeenCalled());
  return vi.mocked(build.saveBuildDefaults).mock.calls[0]![1];
}

it('saves an old setup without tools unchanged', async () => {
  offer({ tools: TEST_TOOLS, checkImages: 'READY' });
  await change({ verifyCommands: ['TEST-a', 'TEST-b'] });
  expect(await screen.findAllByText('none: runs in the agent image, as today')).toHaveLength(2);
  expect(await save()).toMatchObject({ verifyCommands: ['TEST-a', 'TEST-b'], verifyTools: [[], []] });
});

it('is still usable, and saves the same, when this version has no tools', async () => {
  offer({ tools: [], checkImages: 'READY' });
  await change({ verifyCommands: ['TEST-a'], verifyTools: [[]] });
  expect(await screen.findByText('This version has no tools to pick.')).toBeInTheDocument();
  expect(await save()).toMatchObject({ verifyCommands: ['TEST-a'], verifyTools: [[]] });
});

it('sends no tools to an older server, which offers none', async () => {
  offer({});
  await change({ verifyCommands: ['TEST-a'] });
  expect(await save()).not.toHaveProperty('verifyTools');
});

it('keeps Save off while a tool misses what it needs, and sends the tools in the order of the commands', async () => {
  offer({ tools: TEST_TOOLS, checkImages: 'READY' });
  await change({ verifyCommands: ['TEST-a', 'TEST-b'], verifyTools: [['test-yarn'], []] });
  expect(await screen.findByText('TEST Yarn needs Node. Add Node to this check.')).toBeInTheDocument();
  expect(saveButton()).toBeDisabled();
  fireEvent.click(screen.getAllByRole('button', { name: 'Add a tool' })[0]);
  fireEvent.click(screen.getByRole('button', { name: 'TEST Node' }));
  fireEvent.click(screen.getByRole('button', { name: 'Move check 1 down' }));
  expect(await save()).toMatchObject({ verifyCommands: ['TEST-b', 'TEST-a'], verifyTools: [[], ['test-yarn', 'test-node']] });
});

it('never drops a tool that this version lost: Save waits until a person removes it', async () => {
  offer({ tools: TEST_TOOLS, checkImages: 'READY' });
  await change({ verifyCommands: ['TEST-a'], verifyTools: [['test-gone']] });
  expect(await screen.findByText(/This version does not have the tool test-gone/)).toBeInTheDocument();
  expect(saveButton()).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: 'Remove test-gone' }));
  expect(await save()).toMatchObject({ verifyTools: [[]] });
});

it('keeps Save off for an empty command, and says which check it is', async () => {
  offer({ tools: TEST_TOOLS, checkImages: 'READY' });
  await change({ verifyCommands: ['TEST-a'] });
  await waitFor(() => expect(saveButton()).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: 'Add a check' }));
  expect(saveButton()).toBeDisabled();
  expect(screen.getByText('To save, write a command for check 2, or remove it.')).toBeInTheDocument();
  fireEvent.change(screen.getByRole('textbox', { name: 'Command 2' }), { target: { value: '  TEST-b ' } });
  expect(await save()).toMatchObject({ verifyCommands: ['TEST-a', 'TEST-b'], verifyTools: [[], []] });
});

it('keeps Save off above the limits of the server, and says what to do', async () => {
  offer({ tools: TEST_TOOLS, checkImages: 'READY' });
  await change({ verifyCommands: Array.from({ length: 20 }, (_, index) => `TEST-${index}`) });
  await waitFor(() => expect(saveButton()).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: 'Add a check' }));
  fireEvent.change(screen.getByRole('textbox', { name: 'Command 21' }), { target: { value: 'TEST-20' } });
  expect(saveButton()).toBeDisabled();
  expect(screen.getByText('To save, remove 1 of the 21 checks. A setup has at most 20.')).toBeInTheDocument();
});

it('asks for the registry again when the person comes back to the page', async () => {
  offer({ tools: TEST_TOOLS, checkImages: 'REGISTRY_REQUIRED' });
  await change({ verifyCommands: ['TEST-a'], verifyTools: [['test-node']] });
  expect(await screen.findByText(/needs an image registry/)).toBeInTheDocument();
  offer({ tools: TEST_TOOLS, checkImages: 'READY' });
  fireEvent(window, new Event('visibilitychange'));
  await waitFor(() => expect(screen.queryByText(/needs an image registry/)).toBeNull());
  expect(screen.getByDisplayValue('TEST-a')).toBeInTheDocument();
});

it('names the tools of the closed setup, and shows the id of one that is gone', async () => {
  vi.mocked(build.buildDefaults).mockResolvedValue(buildSetup({ revision: 2, baseBranch: 'main', harness: 'codex', model: 'TEST-model',
    verifyCommands: ['TEST-a'], verifyTools: [['test-node', 'test-gone']], toolNames: { 'test-node': 'TEST Node' } }));
  renderFactory();
  expect(within(await step(5)).getByText(/checks: TEST-a \(TEST Node, test-gone\)/)).toBeInTheDocument();
});

it('warns when no run worker can make the images now, and still saves', async () => {
  offer({ tools: TEST_TOOLS, checkImages: 'NO_WORKER' });
  await change({ verifyCommands: ['TEST-a'], verifyTools: [['test-node']] });
  expect(await screen.findByText(/No run worker that can make the images/)).toBeInTheDocument();
  expect(await save()).toMatchObject({ verifyTools: [['test-node']] });
});

it('shows why the server refused the save, and keeps the form', async () => {
  offer({ tools: TEST_TOOLS, checkImages: 'READY' });
  vi.mocked(build.saveBuildDefaults).mockRejectedValue(new Error('TEST-refused'));
  await change({ verifyCommands: ['TEST-a'], verifyTools: [['test-node']] });
  await save();
  expect(await screen.findByText('TEST-refused')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Remove TEST Node' })).toBeInTheDocument();
});

it('says that the options could not be read, and keeps the saved tools on screen', async () => {
  vi.mocked(build.buildOptions).mockRejectedValue(new Error('TEST-down'));
  vi.mocked(build.buildDefaults).mockResolvedValue(buildSetup({ revision: 2, baseBranch: 'main', harness: 'codex', model: 'TEST-model',
    verifyCommands: ['TEST-a'], verifyTools: [['test-node']] }));
  renderFactory();
  const five = within(await step(5));
  expect(five.getByText(/checks: TEST-a \(test-node\)/)).toBeInTheDocument();
  fireEvent.click(five.getByRole('button', { name: 'Change' }));
  expect(await screen.findByText(/could not be read: TEST-down/)).toBeInTheDocument();
  expect(screen.getByText('test-node')).toBeInTheDocument();
  expect(saveButton()).toBeDisabled();
});
