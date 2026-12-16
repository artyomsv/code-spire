import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import SettingsGeneral from './SettingsGeneral';
import * as api from '../api';
import * as diffLimitApi from '../reviewDiffLimitApi';
import * as restartApi from '../automaticRestartApi';
import * as maxAgentsApi from '../reviewMaxAgentsApi';
import * as roundLimitApi from '../reviewRoundLimitApi';
import { queryWrapper } from '../test/queryWrapper';
import { ROUND_LIMIT_REFUSED } from './ReviewRoundLimitField';

/**
 * The round limit (round-aware re-review slice 4). Blank means the default, 8, and sends `null`; 0 is a real value
 * (never), so it is kept and sent as 0; 1 and 21 are refused before anything is sent.
 */
describe('SettingsGeneral — Round limit', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(restartApi, 'getAutomaticRestart').mockResolvedValue({
      skipped: true, failed: true, intervalMinutes: 15, windowHours: 24, maximum: 3,
    });
    vi.spyOn(diffLimitApi, 'getReviewDiffLimit').mockResolvedValue({ limitTokens: null });
    vi.spyOn(maxAgentsApi, 'getReviewMaxAgents').mockResolvedValue({ maxAgents: null });
    vi.spyOn(api, 'getReviewSettings').mockResolvedValue({ maxAttempts: 3, backoffBaseMs: 5000, backoffFactor: 2 });
    vi.spyOn(api, 'getConversationSettings').mockResolvedValue({
      level: 'REPORT_ONLY', turnCap: 4, maxAttempts: 5, backoffBaseMs: 2000, backoffFactor: 2,
    });
    vi.spyOn(api, 'getCapSettings').mockResolvedValue({
      maxChangedFiles: null, maxDiffBytes: null, spendCapMillicents: null, callCap: null, windowMinutes: 1440,
    });
  });

  function limitInput(): HTMLInputElement {
    return screen.getByRole('spinbutton', { name: 'Round limit' }) as HTMLInputElement;
  }

  it('shows the stored value', async () => {
    vi.spyOn(roundLimitApi, 'getReviewRoundLimit').mockResolvedValue({ roundLimit: 8 });
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');

    expect(limitInput().value).toBe('8');
    expect(screen.getByText('0 means never. Empty means 8.')).toBeInTheDocument();
  });

  it.each(['1', '21', '2.5'])('refuses %s with the message, sending nothing', async (typed) => {
    vi.spyOn(roundLimitApi, 'getReviewRoundLimit').mockResolvedValue({ roundLimit: null });
    const put = vi.spyOn(roundLimitApi, 'putReviewRoundLimit');
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');

    fireEvent.change(limitInput(), { target: { value: typed } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByText(ROUND_LIMIT_REFUSED)).toBeInTheDocument();
    expect(put).not.toHaveBeenCalled();
  });

  it('saves 12', async () => {
    vi.spyOn(roundLimitApi, 'getReviewRoundLimit').mockResolvedValue({ roundLimit: null });
    const put = vi.spyOn(roundLimitApi, 'putReviewRoundLimit').mockResolvedValue({ roundLimit: 12 });
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');

    fireEvent.change(limitInput(), { target: { value: '12' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(put).toHaveBeenCalledWith({ roundLimit: 12 }));
    expect(await screen.findByText('Saved')).toBeInTheDocument();
  });

  it('saves 0, which means never', async () => {
    vi.spyOn(roundLimitApi, 'getReviewRoundLimit').mockResolvedValue({ roundLimit: 8 });
    const put = vi.spyOn(roundLimitApi, 'putReviewRoundLimit').mockResolvedValue({ roundLimit: 0 });
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');

    fireEvent.change(limitInput(), { target: { value: '0' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(put).toHaveBeenCalledWith({ roundLimit: 0 }));
  });

  it('leaves the value alone when only another field changed', async () => {
    vi.spyOn(roundLimitApi, 'getReviewRoundLimit').mockResolvedValue({ roundLimit: 8 });
    const put = vi.spyOn(roundLimitApi, 'putReviewRoundLimit');
    vi.spyOn(maxAgentsApi, 'putReviewMaxAgents').mockResolvedValue({ maxAgents: 2 });
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');

    fireEvent.change(screen.getByRole('spinbutton', { name: 'Max repository agents per review' }), {
      target: { value: '2' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByText('Saved')).toBeInTheDocument();
    expect(put).not.toHaveBeenCalled();
  });
});
