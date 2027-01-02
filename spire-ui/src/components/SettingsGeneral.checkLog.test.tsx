import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import SettingsGeneral from './SettingsGeneral';
import * as api from '../api';
import * as checkLogApi from '../checkLogLimitApi';
import * as diffLimitApi from '../reviewDiffLimitApi';
import * as maxAgentsApi from '../reviewMaxAgentsApi';
import * as restartApi from '../automaticRestartApi';
import { queryWrapper } from '../test/queryWrapper';
import { CHECK_LOG_LIMIT_REFUSED } from './CheckLogLimitField';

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

async function open(stored: checkLogApi.StoredCheckLogLimit) {
  vi.spyOn(checkLogApi, 'getCheckLogLimit').mockResolvedValue(stored);
  const put = vi.spyOn(checkLogApi, 'putCheckLogLimit').mockImplementation(async value => value);
  render(<SettingsGeneral />, { wrapper: queryWrapper() });
  const input = await screen.findByRole<HTMLInputElement>('textbox', { name: 'CI log limit (KiB)' });
  const save = (value?: string) => {
    if (value !== undefined) fireEvent.change(input, { target: { value } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  };
  return { input, put, save };
}

it('shows the default as an empty field and saves a typed limit', async () => {
  const { input, put, save } = await open({ limitKib: null });
  expect(input.value).toBe('');
  expect(input.placeholder).toBe('16384');
  expect(screen.getByText(/Empty means 16384 KiB/)).toBeInTheDocument();
  expect(screen.getByText(/Scan each failed job’s log from the start/)).toHaveTextContent('partial results');
  fireEvent.focus(screen.getByRole('button', { name: /About ci log limit/i }));
  const hint = await screen.findByRole('tooltip');
  expect(hint).toHaveTextContent('from the start');
  expect(hint).toHaveTextContent('size or time limit');
  expect(hint).toHaveTextContent('only confirmed failed steps');
  expect(hint).toHaveTextContent('16 distinct failing tests followed by up to four source diagnostics');
  expect(hint).toHaveTextContent('how many additional distinct test names it omitted');
  expect(hint).toHaveTextContent('16 to 16384 KiB');
  expect(hint).toHaveTextContent('next repair');
  expect(hint).not.toHaveTextContent(/tail|from the end/i);
  expect(screen.getByText(/Empty means 16384 KiB/)).not.toHaveTextContent(/tail|from the end/i);
  save('16384');
  await waitFor(() => expect(put).toHaveBeenCalledWith({ limitKib: 16384 }));
});

it('keeps a saved 4096 KiB limit and accepts the minimum', async () => {
  const { input, put, save } = await open({ limitKib: 4096 });
  expect(input.value).toBe('4096');
  save('16');
  await waitFor(() => expect(put).toHaveBeenCalledWith({ limitKib: 16 }));
});

it('sends null, never 0, when a stored limit is cleared', async () => {
  const { input, put, save } = await open({ limitKib: 256 });
  expect(input.value).toBe('256');
  save('');
  await waitFor(() => expect(put).toHaveBeenCalledWith({ limitKib: null }));
});

it.each(['15', '16385', '300.5', '1e', '1e3'])('refuses %s and sends nothing', async value => {
  const { put, save } = await open({ limitKib: null });
  save(value);
  expect(await screen.findByText(CHECK_LOG_LIMIT_REFUSED)).toBeInTheDocument();
  expect(put).not.toHaveBeenCalled();
});

it('clears an invalid stored value with a blank Save, and leaves a valid one alone', async () => {
  const { put, save } = await open({ limitKib: null, invalidStoredValue: true });
  expect(screen.getByText(/Repairs use 16384 KiB/)).toBeInTheDocument();
  save();
  await waitFor(() => expect(put).toHaveBeenCalledWith({ limitKib: null }));
  put.mockClear();
  await screen.findByText('Saved');
  save();
  await screen.findByText('Saved');
  expect(put).not.toHaveBeenCalled();
});
