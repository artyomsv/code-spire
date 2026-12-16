import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import SettingsGeneral from './SettingsGeneral';
import * as api from '../api';
import * as diffLimitApi from '../reviewDiffLimitApi';
import * as restartApi from '../automaticRestartApi';
import * as maxAgentsApi from '../reviewMaxAgentsApi';
import * as roundLimitApi from '../reviewRoundLimitApi';
import { queryWrapper } from '../test/queryWrapper';

/**
 * One Save for both groups: the page holds two endpoints, which an operator should not have to notice
 * as two buttons — and an untouched group must not be rewritten just because its sibling changed.
 */
describe('SettingsGeneral', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(restartApi, 'getAutomaticRestart').mockResolvedValue({
      skipped: true, failed: true, intervalMinutes: 15, windowHours: 24, maximum: 3,
    });
    // Every General read fetches the agent cap too (review agents increment 2).
    vi.spyOn(maxAgentsApi, 'getReviewMaxAgents').mockResolvedValue({ maxAgents: null });
    vi.spyOn(roundLimitApi, 'getReviewRoundLimit').mockResolvedValue({ roundLimit: null });
    vi.spyOn(diffLimitApi, 'getReviewDiffLimit').mockResolvedValue({ limitTokens: null });
    vi.spyOn(api, 'getReviewSettings').mockResolvedValue({ maxAttempts: 3, backoffBaseMs: 5000, backoffFactor: 2 });
    vi.spyOn(api, 'getConversationSettings').mockResolvedValue({
      level: 'REPORT_ONLY', turnCap: 4, maxAttempts: 5, backoffBaseMs: 2000, backoffFactor: 2,
    });
    vi.spyOn(api, 'getCapSettings').mockResolvedValue({
      maxChangedFiles: null, maxDiffBytes: null, spendCapMillicents: null, callCap: null, windowMinutes: 1440,
    });
  });

  // A cached copy may be out of date; the form must not let the operator edit and save it back.
  it('fills the form only from a read made on this visit', async () => {
    const wrapper = queryWrapper();
    const first = render(<SettingsGeneral />, { wrapper });
    expect(await screen.findByRole('button', { name: 'Save' })).toBeInTheDocument();
    first.unmount();
    vi.mocked(api.getReviewSettings).mockReturnValue(new Promise(() => {}));
    render(<SettingsGeneral />, { wrapper });
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(screen.getByText('Loading…')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save' })).toBeNull();
  });

  it('shows a single Save for both groups', async () => {
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');
    expect(screen.getByText('Conversation')).toBeTruthy();
    expect(screen.getAllByRole('button', { name: 'Save' })).toHaveLength(1);
  });

  it('writes only the group that changed', async () => {
    const putReview = vi.spyOn(api, 'setReviewSettings').mockResolvedValue({ maxAttempts: 6, backoffBaseMs: 5000, backoffFactor: 2 });
    const putConversation = vi.spyOn(api, 'setConversationSettings');
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');

    // The review group's only number input is its retry budget.
    const reviewAttempts = screen.getAllByRole('spinbutton')[0];
    fireEvent.change(reviewAttempts, { target: { value: '6' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(putReview).toHaveBeenCalledWith({ maxAttempts: 6, backoffBaseMs: 5000, backoffFactor: 2 }));
    expect(putConversation).not.toHaveBeenCalled();
  });

  it('surfaces a save failure without claiming success', async () => {
    vi.spyOn(api, 'setReviewSettings').mockRejectedValue(new Error('boom'));
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');

    const reviewAttempts = screen.getAllByRole('spinbutton')[0];
    fireEvent.change(reviewAttempts, { target: { value: '7' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await screen.findByText('boom');
    expect(screen.queryByText('Saved')).toBeNull();
  });

  it('explains each field through an info control rather than prose', async () => {
    render(<SettingsGeneral />, { wrapper: queryWrapper() });
    await screen.findByText('Code review');
    // Keyboard-reachable, not hover-only.
    expect(screen.getByRole('button', { name: 'About retry attempts — code review' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'About turn cap — conversation' })).toBeTruthy();
  });
});

