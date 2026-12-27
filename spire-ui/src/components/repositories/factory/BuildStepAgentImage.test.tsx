import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as build from './buildDefaultsApi';
import { buildSetup } from './factoryFixtures';
import { field, renderFactory, step, stubFactoryApis } from './factoryTestSetup';

// A Java build needs a JDK in its agent image: the setup picks one of the names the deployment lists.
beforeEach(stubFactoryApis);

const types = ['INPUT', 'CACHED_INPUT', 'CACHE_WRITE', 'OUTPUT', 'REASONING'];
const listing = (toolchains?: Record<string, string[]>, more: Partial<build.BuildOptions> = {}) => vi.mocked(build.buildOptions).mockResolvedValue({
  harnesses: ['codex', 'TEST-other'], buildHarnesses: ['codex', 'TEST-other'], subscriptionHarnesses: [],
  reportedTypes: { codex: types, 'TEST-other': types }, toolchains, ...more });
const runs = (slug: string): build.HarnessModels => ({ status: 'OK', keyPriced: [slug],
  offered: [{ slug, displayName: slug, defaultEffort: 'medium', efforts: ['medium'], visible: true, priority: 1 }] });

async function change(saved: Partial<build.BuildDefaults> = {}) {
  vi.mocked(build.buildDefaults).mockResolvedValue(buildSetup({ revision: 2, baseBranch: 'main', harness: 'codex', model: 'TEST-model', ...saved }));
  renderFactory();
  fireEvent.click(within(await step(5)).getByRole('button', { name: 'Change' }));
  await screen.findByRole('option', { name: 'TEST-other' });
}

async function save() {
  await waitFor(() => expect(screen.getByRole('button', { name: 'Save build setup' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: 'Save build setup' }));
  await waitFor(() => expect(build.saveBuildDefaults).toHaveBeenCalled());
  return vi.mocked(build.saveBuildDefaults).mock.calls[0]![1];
}

it('offers the listed images and saves the chosen name', async () => {
  listing({ codex: ['test-java'] });
  await change();
  expect(screen.getByLabelText('Agent image', field)).toHaveValue('');
  fireEvent.change(screen.getByLabelText('Agent image', field), { target: { value: 'test-java' } });
  expect(await save()).toMatchObject({ harness: 'codex', toolchain: 'test-java' });
});

it('says so when the harness\'s own image is chosen, because no name would keep the saved one', async () => {
  listing({ codex: ['test-java'] });
  await change({ toolchain: 'test-java' });
  fireEvent.change(screen.getByLabelText('Agent image', field), { target: { value: '' } });
  expect(await save()).toHaveProperty('toolchain', '');
});

it('shows no choice and sends none when the deployment lists no image', async () => {
  listing();
  await change();
  expect(screen.queryByLabelText('Agent image', field)).toBeNull();
  expect(await save()).not.toHaveProperty('toolchain');
});

it('names a saved image that is no longer listed', async () => {
  listing({ codex: [] });
  await change({ toolchain: 'test-gone' });
  expect(screen.getByRole('option', { name: 'test-gone (not configured here)' })).toBeInTheDocument();
});

it('offers the models of the chosen image, and saves no model that image does not run', async () => {
  listing({ codex: ['test-java'] }, { models: { codex: runs('TEST-model') }, toolchainModels: { codex: { 'test-java': runs('TEST-java-model') } } });
  await change();
  await waitFor(() => expect(screen.getByRole('button', { name: 'Save build setup' })).toBeEnabled());
  fireEvent.change(screen.getByLabelText('Agent image', field), { target: { value: 'test-java' } });
  expect(screen.getByRole('option', { name: 'TEST-model (not offered here)' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Save build setup' })).toBeDisabled();
  fireEvent.change(screen.getByLabelText('Model', field), { target: { value: 'TEST-java-model' } });
  expect(await save()).toMatchObject({ model: 'TEST-java-model', toolchain: 'test-java' });
});

it('drops the image with its harness', async () => {
  listing({ codex: ['test-java'], 'TEST-other': ['test-java'] });
  await change({ toolchain: 'test-java' });
  fireEvent.change(screen.getByLabelText('Harness', field), { target: { value: 'TEST-other' } });
  expect(screen.getByLabelText('Agent image', field)).toHaveValue('');
});
