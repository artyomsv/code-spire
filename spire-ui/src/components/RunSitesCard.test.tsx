import { render, screen } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import { queryWrapper } from '../test/queryWrapper';
import RunSitesCard from './RunSitesCard';
import * as sitesApi from './runSitesApi';

const show = () => render(<RunSitesCard runId="TEST-run" />, { wrapper: queryWrapper() });

it('names each site, what happened to it, and where to open a refused one', async () => {
  vi.spyOn(sitesApi, 'getRunSites').mockResolvedValue({ cut: true, sites: [
    { host: 'cdn.example.test', port: 443, source: 'web', outcome: 'refused' },
    { host: 'intranet.example.test', port: 80, source: 'web', outcome: 'unreached' },
    { host: 'api.example.test', port: 443, source: 'model', outcome: 'opened' }] });
  show();
  const rows = (await screen.findAllByRole('listitem')).map(row => row.textContent);
  expect(rows).toEqual(['cdn.example.test refused', 'intranet.example.test:80 not reached', 'api.example.test opened · the agent’s own service']);
  expect(screen.getByText(/this list may not be complete/)).toBeInTheDocument();
  expect(screen.getByText(/A refused site is opened by adding it/)).toBeInTheDocument();
});

it('says so when the sites cannot be read', async () => {
  vi.spyOn(sitesApi, 'getRunSites').mockRejectedValue(new Error('TEST-unreadable'));
  show();
  expect(await screen.findByText('The sites this run asked for could not be read.')).toBeInTheDocument();
});

it('shows no card for a run with no record', async () => {
  const read = vi.spyOn(sitesApi, 'getRunSites').mockResolvedValue({ cut: false, sites: [] });
  show();
  await vi.waitFor(() => expect(read).toHaveBeenCalled());
  expect(screen.queryByRole('region', { name: 'Sites' })).toBeNull();
});
