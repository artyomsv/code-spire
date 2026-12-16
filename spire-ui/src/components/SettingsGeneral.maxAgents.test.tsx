import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import SettingsGeneral from './SettingsGeneral';
import * as api from '../api';
import * as diffLimitApi from '../reviewDiffLimitApi';
import * as restartApi from '../automaticRestartApi';
import * as maxAgentsApi from '../reviewMaxAgentsApi';
import * as roundLimitApi from '../reviewRoundLimitApi';
import { queryWrapper } from '../test/queryWrapper';
import { MAX_AGENTS_REFUSED } from './ReviewMaxAgentsField';

/**
 * Max repository agents per review (review agents increment 2). Blank means the default, 4, and must send `null`,
 * never the `0` that `Number('')` produces: 0 would run no repository agent at all.
 */
describe('SettingsGeneral — Max repository agents', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(restartApi, 'getAutomaticRestart').mockResolvedValue({
      skipped: true, failed: true, intervalMinutes: 15, windowHours: 24, maximum: 3,
    });
    vi.spyOn(diffLimitApi, 'getReviewDiffLimit').mockResolvedValue({ limitTokens: null });
    vi.spyOn(roundLimitApi, 'getReviewRoundLimit').mockResolvedValue({ roundLimit: null });
    vi.spyOn(api, 'getReviewSettings').mockResolvedValue({ maxAttempts: 3, backoffBaseMs: 5000, backoffFactor: 2 });
    vi.spyOn(api, 'getConversationSettings').mockResolvedValue({
      level: 'REPORT_ONLY', turnCap: 4, maxAttempts: 5, backoffBaseMs: 2000, backoffFactor: 2,
    });
    vi.spyOn(api, 'getCapSettings').mockResolvedValue({
      maxChangedFiles: null, maxDiffBytes: null, spendCapMillicents: null, callCap: null, windowMinutes: 1440,
    });
  });

  function agentsInput(): HTMLInputElement {
    return screen.getByRole('spinbutton', { name: 'Max repository agents per review' }) as HTMLInputElement;
  }

  it('shows the stored value', async () => {
    vi.spyOn(maxAgentsApi, 'getReviewMaxAgents').mockResolvedValue({ maxAgents: 6 });
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');

    expect(agentsInput().value).toBe('6');
    expect(screen.getByText('Built-in agents are not counted. Empty means 4.')).toBeInTheDocument();
  });

  it('refuses 17 with the message, sending nothing', async () => {
    vi.spyOn(maxAgentsApi, 'getReviewMaxAgents').mockResolvedValue({ maxAgents: null });
    const put = vi.spyOn(maxAgentsApi, 'putReviewMaxAgents');
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');

    fireEvent.change(agentsInput(), { target: { value: '17' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByText(MAX_AGENTS_REFUSED)).toBeInTheDocument();
    expect(put).not.toHaveBeenCalled();
  });

  it('saves a typed number', async () => {
    vi.spyOn(maxAgentsApi, 'getReviewMaxAgents').mockResolvedValue({ maxAgents: null });
    const put = vi.spyOn(maxAgentsApi, 'putReviewMaxAgents').mockResolvedValue({ maxAgents: 2 });
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');

    fireEvent.change(agentsInput(), { target: { value: '2' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(put).toHaveBeenCalledWith({ maxAgents: 2 }));
    expect(await screen.findByText('Saved')).toBeInTheDocument();
  });

  it('sends null when a stored value is cleared back to blank', async () => {
    vi.spyOn(maxAgentsApi, 'getReviewMaxAgents').mockResolvedValue({ maxAgents: 2 });
    const put = vi.spyOn(maxAgentsApi, 'putReviewMaxAgents').mockResolvedValue({ maxAgents: null });
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');

    fireEvent.change(agentsInput(), { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(put).toHaveBeenCalledWith({ maxAgents: null }));
    expect(agentsInput().value).toBe('');
  });

  it('leaves the value alone when only another field changed', async () => {
    vi.spyOn(maxAgentsApi, 'getReviewMaxAgents').mockResolvedValue({ maxAgents: 2 });
    const put = vi.spyOn(maxAgentsApi, 'putReviewMaxAgents');
    vi.spyOn(diffLimitApi, 'setReviewDiffLimit').mockResolvedValue({ limitTokens: 90_000 });
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');

    fireEvent.change(screen.getByRole('spinbutton', { name: 'Review diff limit (tokens)' }), {
      target: { value: '90000' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByText('Saved')).toBeInTheDocument();
    expect(put).not.toHaveBeenCalled();
  });
});
