import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as fix from './fixSettingsApi';
import * as land from './landSettingsApi';
import { fixSetup, landSetup } from './factoryFixtures';
import { renderFactory, step, stubFactoryApis } from './factoryTestSetup';

beforeEach(stubFactoryApis);

describe('/fix', () => {
  it('reads again what it lacks after a save of another step', async () => {
    vi.mocked(fix.fixSettings).mockResolvedValueOnce(fixSetup({ revision: 1, enabled: true, problem: 'TEST-no build setup.' }))
      .mockResolvedValue(fixSetup({ revision: 1, enabled: true }));
    renderFactory();
    expect(await screen.findByText(/TEST-no build setup\./)).toHaveAttribute('role', 'status');
    vi.spyOn(land, 'saveLandSettings').mockResolvedValue(landSetup({ revision: 1 }));
    // Every save of the tab re-reads all of it; the land form is the shortest one to send.
    fireEvent.click(within(await step(7)).getByRole('button', { name: 'Change' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Save land setup' }));
    await waitFor(() => expect(screen.queryByText(/TEST-no build setup/)).toBeNull());
    expect(within(await step(8)).getByText('on')).toBeInTheDocument();
  });

  it('keeps the other steps when its own read fails, and reads again on Retry', async () => {
    vi.mocked(fix.fixSettings).mockRejectedValueOnce(new Error('TEST-500')).mockResolvedValue(fixSetup({ revision: 1, enabled: true }));
    renderFactory();
    expect(await within(await step(8)).findByRole('alert')).toHaveTextContent('TEST-500');
    expect(within(await step(7)).getByRole('button', { name: 'Change' })).toBeEnabled();
    fireEvent.click(within(await step(8)).getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText(/It uses the build setup of step 5/)).toBeInTheDocument();
    expect(screen.queryByRole('alert')).toBeNull();
  });
});
