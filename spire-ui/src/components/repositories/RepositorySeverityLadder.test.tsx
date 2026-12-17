import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import type { RepositoryInput } from './repositoriesApi';
import RepositorySwitches from './RepositorySwitches';

const LABEL = 'Only Blockers block from round';

const fields = (ladder: Partial<RepositoryInput>): RepositoryInput => ({
  scmType: 'github', forgeOrigin: 'https://forge.example.test', workspace: 'TEST-owner', slug: 'TEST-repo',
  enabled: true, reviewerAccountId: null, factoryAccountId: null, reviewerMayApprove: true, blockApprovalAt: 'MINOR',
  verdictLabels: false, reviewLlmProviderId: null, reviewLlmModel: null, reviewHarness: null, ...ladder,
});

/** V146, the severity ladder: round 4 and documents off by default. */
describe('The severity ladder', () => {
  it('shows round 4 and documents off when the server sent neither', () => {
    render(<RepositorySwitches fields={fields({})} onChange={vi.fn()} />);

    const select = screen.getByRole('combobox', { name: LABEL }) as HTMLSelectElement;
    expect(select.selectedOptions[0].textContent).toBe('Round 4');
    expect(select.options).toHaveLength(20);
    expect((screen.getByRole('checkbox', { name: 'Documents can block approval' }) as HTMLInputElement).checked).toBe(false);
  });

  it('sends Never as 0 and the documents switch as a boolean', () => {
    const onChange = vi.fn();
    render(<RepositorySwitches fields={fields({ blockersFromRound: 4 })} onChange={onChange} />);

    fireEvent.change(screen.getByRole('combobox', { name: LABEL }), { target: { value: '0' } });
    fireEvent.click(screen.getByRole('checkbox', { name: 'Documents can block approval' }));

    expect(onChange).toHaveBeenCalledWith({ blockersFromRound: 0 });
    expect(onChange).toHaveBeenCalledWith({ documentsMayBlock: true });
  });
});
