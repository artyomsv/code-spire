import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import { describe, expect, it, vi } from 'vitest';
import * as fix from './fixSettingsApi';
import FixStep from './FixStep';
import { fixSetup } from './factoryFixtures';
import { queryWrapper } from '../../../test/queryWrapper';

const PROBLEM = 'TEST-problem: no build setup.';
const changed = vi.fn();
const reload = vi.fn();
const showStep = (setting = fixSetup(), open: string | null = 'fix') => render(<FixStep repositoryId="TEST-repository"
  setting={setting} open={open} setOpen={vi.fn()} changed={changed} reload={reload} />, { wrapper: queryWrapper() });
const box = () => screen.getByRole('checkbox', { name: 'Allow /fix on this repository' });
const save = () => fireEvent.click(screen.getByRole('button', { name: 'Save /fix' }));

describe('whether /fix may run', () => {
  it('shows the saved switch and what a fix runs on', () => {
    showStep(fixSetup({ revision: 1, enabled: true }), null);
    expect(screen.getByText('on')).toBeInTheDocument();
    expect(screen.getByText(/It uses the build setup of step 5/)).toBeInTheDocument();
    expect(screen.queryByRole('status')).toBeNull();
  });

  it('says why a fix cannot run at the moment the switch is turned on', () => {
    showStep(fixSetup({ problem: PROBLEM }));
    expect(screen.queryByText(/TEST-problem/)).toBeNull();
    fireEvent.click(box());
    expect(screen.getByRole('status')).toHaveTextContent('Every /fix is refused now. ' + PROBLEM);
  });

  it('keeps saying it on the card while the switch is on, and not while it is off', () => {
    const on = showStep(fixSetup({ revision: 1, enabled: true, problem: PROBLEM }), null);
    expect(screen.getByRole('status')).toHaveTextContent(PROBLEM);
    on.unmount();
    showStep(fixSetup({ revision: 2, enabled: false, problem: PROBLEM }), null);
    expect(screen.queryByRole('status')).toBeNull();
  });

  it('says when nobody could read whether a fix can run, and only while the switch is on', () => {
    const on = showStep(fixSetup({ revision: 1, enabled: true, checked: false }), null);
    expect(screen.getByRole('status')).toHaveTextContent('could not be read');
    on.unmount();
    showStep(fixSetup({ revision: 2, checked: false }), null);
    expect(screen.queryByRole('status')).toBeNull();
  });

  it('names the exceptions to push access', () => {
    showStep(fixSetup(), null);
    expect(screen.getByText(/unless this repository allows or denies that person by name/)).toBeInTheDocument();
  });

  it('saves against the revision it loaded, also when a fix cannot run yet', async () => {
    const saved = vi.spyOn(fix, 'saveFixSettings').mockResolvedValue(fixSetup({ revision: 4, enabled: true, problem: PROBLEM }));
    showStep(fixSetup({ revision: 3, problem: PROBLEM }));
    fireEvent.click(box());
    save();
    await waitFor(() => expect(saved).toHaveBeenCalledWith('TEST-repository', { expectedRevision: 3, enabled: true }));
    await waitFor(() => expect(changed).toHaveBeenCalledWith('/fix is on for this repository.'));
  });

  it('starts from the saved switch again after a cancel', () => {
    function Tab() {
      const [open, setOpen] = useState<string | null>(null);
      return <FixStep repositoryId="TEST-repository" setting={fixSetup()} open={open} setOpen={setOpen} changed={changed} reload={reload} />;
    }
    render(<Tab />, { wrapper: queryWrapper() });
    fireEvent.click(screen.getByRole('button', { name: 'Change' }));
    fireEvent.click(box());
    expect(box()).toBeChecked();
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    fireEvent.click(screen.getByRole('button', { name: 'Change' }));
    expect(box()).not.toBeChecked();
  });

  it('names a refusal, keeps the form and offers a reload', async () => {
    vi.spyOn(fix, 'saveFixSettings').mockRejectedValue(new Error('TEST-refused. Reload it and try again.'));
    showStep();
    save();
    expect(await screen.findByRole('alert')).toHaveTextContent('TEST-refused');
    fireEvent.click(screen.getByRole('button', { name: 'Reload the saved setting' }));
    expect(reload).toHaveBeenCalled();
  });
});
