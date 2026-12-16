import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import SettingsGeneral from './SettingsGeneral';
import * as api from '../api';
import * as restartApi from '../automaticRestartApi';
import * as diffLimitApi from '../reviewDiffLimitApi';
import * as maxAgentsApi from '../reviewMaxAgentsApi';
import * as roundLimitApi from '../reviewRoundLimitApi';
import { queryWrapper } from '../test/queryWrapper';
import { INTERVAL_PAST_WINDOW, INTERVAL_REFUSED, INVALID_STORED_RESTART, MAXIMUM_REFUSED } from './AutomaticRestartFields';

const STORED = { skipped: true, failed: true, intervalMinutes: 15, windowHours: 24, maximum: 3 };

/** The Automatic restart group: five values, one PUT, sent only when one of them changed or the row is damaged. */
describe('SettingsGeneral — Automatic restart', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(restartApi, 'getAutomaticRestart').mockResolvedValue(STORED);
    vi.spyOn(diffLimitApi, 'getReviewDiffLimit').mockResolvedValue({ limitTokens: null });
    vi.spyOn(maxAgentsApi, 'getReviewMaxAgents').mockResolvedValue({ maxAgents: null });
    vi.spyOn(roundLimitApi, 'getReviewRoundLimit').mockResolvedValue({ roundLimit: null });
    vi.spyOn(api, 'getReviewSettings').mockResolvedValue({ maxAttempts: 3, backoffBaseMs: 5000, backoffFactor: 2 });
    vi.spyOn(api, 'getConversationSettings').mockResolvedValue({
      level: 'REPORT_ONLY', turnCap: 4, maxAttempts: 5, backoffBaseMs: 2000, backoffFactor: 2,
    });
    vi.spyOn(api, 'getCapSettings').mockResolvedValue({
      maxChangedFiles: null, maxDiffBytes: null, spendCapMillicents: null, callCap: null, windowMinutes: 1440,
    });
  });

  async function open() {
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Automatic restart');
  }

  const number = (name: string) => screen.getByRole('spinbutton', { name }) as HTMLInputElement;
  const save = () => fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  it('sends the five values together when one changed', async () => {
    const put = vi.spyOn(restartApi, 'putAutomaticRestart').mockResolvedValue({ ...STORED, failed: false });
    await open();
    expect(number('Check every (minutes)').value).toBe('15');

    fireEvent.click(screen.getByRole('checkbox', { name: 'Failed reviews, when the cause can go away' }));
    save();

    await waitFor(() => expect(put).toHaveBeenCalledWith({ ...STORED, failed: false }));
    expect(await screen.findByText('Saved')).toBeInTheDocument();
  });

  it.each([
    ['Check every (minutes)', '4', INTERVAL_REFUSED],
    ['Check every (minutes)', '1441', INTERVAL_REFUSED],
    ['Maximum restarts', '', MAXIMUM_REFUSED],
    ['Stop checking after (hours)', '1', INTERVAL_PAST_WINDOW],
  ])('refuses %s = "%s", sending nothing', async (name, typed, message) => {
    vi.mocked(restartApi.getAutomaticRestart).mockResolvedValue({ ...STORED, intervalMinutes: 61 });
    const put = vi.spyOn(restartApi, 'putAutomaticRestart');
    await open();

    fireEvent.change(number(name), { target: { value: typed } });
    save();

    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(put).not.toHaveBeenCalled();
  });

  it('says that a damaged row restarts nothing, and replaces it on any Save', async () => {
    vi.mocked(restartApi.getAutomaticRestart).mockResolvedValue({ ...STORED, invalidStoredValue: true });
    const put = vi.spyOn(restartApi, 'putAutomaticRestart').mockResolvedValue(STORED);
    await open();
    expect(screen.getByText(INVALID_STORED_RESTART)).toBeInTheDocument();

    save();

    await waitFor(() => expect(put).toHaveBeenCalledWith(STORED));
  });
});
