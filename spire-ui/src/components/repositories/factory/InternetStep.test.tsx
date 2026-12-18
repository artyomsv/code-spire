import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import * as internet from './agentInternetApi';
import InternetStep from './InternetStep';
import { internetSetup } from './factoryFixtures';
import { queryWrapper } from '../../../test/queryWrapper';

const changed = vi.fn();
const showStep = (setting = internetSetup(), open: string | null = 'internet') => render(<InternetStep repositoryId="TEST-repository"
  setting={setting} open={open} setOpen={vi.fn()} changed={changed} reload={vi.fn()} />, { wrapper: queryWrapper() });
const choose = (name: RegExp) => fireEvent.click(screen.getByRole('radio', { name }));
const save = () => screen.getByRole('button', { name: 'Save internet access' });

describe('what the agent may open', () => {
  it('shows the saved setting and that reviews never get it', () => {
    showStep(internetSetup({ revision: 2, mode: 'hosts', hosts: ['registry.example.test'] }), null);
    expect(screen.getByText(/a list of hosts · registry.example.test/)).toBeInTheDocument();
    expect(screen.getByText(/Reviews, specifications and plans never get it/)).toBeInTheDocument();
  });

  it('says that a build’s check commands follow it, and what they get with no choice', () => {
    showStep(internetSetup({ revision: 0, mode: 'installed', hosts: [] }), null);
    expect(screen.getByText(/builds and a build’s check commands/)).toBeInTheDocument();
    expect(screen.getByText(/no internet on Kubernetes and keep the host’s network on Docker/)).toBeInTheDocument();
  });

  it('saves one host per line against the revision it loaded', async () => {
    const saved = vi.spyOn(internet, 'saveAgentInternet').mockResolvedValue(internetSetup({ revision: 4, mode: 'hosts', hosts: ['a.example.test'] }));
    showStep(internetSetup({ revision: 3 }));
    choose(/^List/);
    expect(save()).toBeDisabled();
    fireEvent.change(screen.getByRole('textbox', { name: 'Hosts' }), { target: { value: ' a.example.test \n\n*.b.example.test' } });
    fireEvent.click(save());
    await waitFor(() => expect(saved).toHaveBeenCalledWith('TEST-repository',
      { expectedRevision: 3, mode: 'hosts', hosts: ['a.example.test', '*.b.example.test'] }));
  });

  it('warns what open means, and goes back to as installed with no hosts', async () => {
    const saved = vi.spyOn(internet, 'saveAgentInternet').mockResolvedValue(internetSetup({ revision: 2 }));
    showStep(internetSetup({ revision: 1, mode: 'hosts', hosts: ['a.example.test'] }));
    choose(/^Open/);
    expect(screen.getByText(/can send this repository’s code to any site/)).toBeInTheDocument();
    expect(screen.getByText(/holds its own model key/)).toBeInTheDocument();
    choose(/^As installed/);
    fireEvent.click(save());
    await waitFor(() => expect(saved).toHaveBeenCalledWith('TEST-repository', { expectedRevision: 1, mode: 'installed', hosts: [] }));
    expect(changed).toHaveBeenCalledWith('Agent internet saved: as installed.');
  });

  it('names a refusal and keeps the form', async () => {
    vi.spyOn(internet, 'saveAgentInternet').mockRejectedValue(new Error('TEST-refused. Reload it and try again.'));
    showStep();
    choose(/^Off/);
    fireEvent.click(save());
    expect(await screen.findByRole('alert')).toHaveTextContent('TEST-refused');
    expect(screen.getByRole('button', { name: 'Reload the saved setting' })).toBeInTheDocument();
  });
});
