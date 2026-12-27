import { screen, within } from '@testing-library/react';
import { vi } from 'vitest';
import * as api from '../api';
import { usage } from '../components/dashboard/dashboardTestData';
import * as usageApi from '../usageApi';
import { poolSeat } from './seatFixtures';

export const row = async (label: string) =>
  within((await screen.findByRole('rowheader', { name: label })).closest('tr') as HTMLElement);
export const button = (name: string) => screen.getByRole('button', { name });
export const serveSeats = (...seats: api.HarnessCredentialView[]) =>
  vi.mocked(api.fetchHarnessCredentials).mockResolvedValue(seats);

/** One seat with no reported usage and no open sign-in; every action of a seat succeeds. */
export function stubHarnessesTab() {
  vi.spyOn(api, 'fetchHarnessCredentials').mockResolvedValue([poolSeat()]);
  vi.spyOn(usageApi, 'fetchUsage').mockResolvedValue(usage({ seats: [] }));
  vi.spyOn(api, 'fetchHarnessSignInProgress').mockResolvedValue(null);
  vi.spyOn(api, 'disableHarnessCredential').mockResolvedValue(undefined);
  vi.spyOn(api, 'enableHarnessCredential').mockResolvedValue(undefined);
  vi.spyOn(api, 'clearHarnessCredentialRejection').mockResolvedValue(undefined);
  vi.spyOn(api, 'restHarnessCredential').mockResolvedValue(undefined);
}
