import { fireEvent, screen, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { keyBudget, providerKey } from '../../test/providerKeyFixtures';
import { renderWithQuery } from '../../test/queryWrapper';
import * as keysApi from './aiProvidersApi';
import KeyForm from './KeyForm';

const add = () => vi.mocked(keysApi.addProviderKey);
const update = () => vi.mocked(keysApi.updateProviderKey);

const SHOWN = 'https://shown.example.test/v1';

function renderForm(initial: keysApi.KeyView | null) {
  const onClose = vi.fn();
  const onSaved = vi.fn();
  const form = (baseUrl: string) => (
    <KeyForm provider={{ id: 'TEST-provider-1', baseUrl }} initial={initial} onClose={onClose} onSaved={onSaved} />
  );
  const { rerender } = renderWithQuery(form(SHOWN));
  return { onClose, onSaved, moveProvider: (baseUrl: string) => rerender(form(baseUrl)) };
}

const type = (label: string, value: string) =>
  fireEvent.change(screen.getByLabelText(label), { target: { value } });
const button = (name: string) => screen.getByRole('button', { name });

beforeEach(() => {
  vi.spyOn(keysApi, 'addProviderKey').mockResolvedValue(providerKey({ id: 'TEST-key-new' }));
  vi.spyOn(keysApi, 'updateProviderKey').mockResolvedValue(providerKey());
  vi.spyOn(keysApi, 'invalidateProviderKeys').mockResolvedValue(undefined);
});

describe('KeyForm — edit', () => {
  it('never fills the key field, and keeps the stored key when it stays empty', async () => {
    const initial = providerKey({ budget: keyBudget({ limitMillicents: 2_500_000, resetDay: 15 }) });
    const { onSaved } = renderForm(initial);
    const secret = screen.getByLabelText('New key');
    expect(secret).toHaveValue('');
    expect(secret).toHaveAttribute('type', 'password');
    expect(secret).toHaveAttribute('autocomplete', 'new-password');
    expect(screen.getByLabelText('Budget (USD)')).toHaveValue('25.00');
    expect(screen.queryByRole('button', { name: 'Test and save' })).toBeNull();

    fireEvent.click(button('Save'));

    await waitFor(() => expect(onSaved).toHaveBeenCalledWith(providerKey(), false));
    expect(update()).toHaveBeenCalledWith('TEST-provider-1', 'TEST-key-1',
      { label: 'TEST-key', apiKey: null, baseUrl: null, budgetMillicents: 2_500_000, budgetResetDay: 15 });
    expect(keysApi.invalidateProviderKeys).toHaveBeenCalledWith(expect.anything(), 'TEST-provider-1');
  });

  it('sends a new key and says it is tested first', async () => {
    const { onSaved } = renderForm(providerKey());
    type('New key', 'TEST-new-secret');
    fireEvent.click(button('Test and save'));

    await waitFor(() => expect(onSaved).toHaveBeenCalledWith(providerKey(), true));
    expect(update().mock.calls[0][2].apiKey).toBe('TEST-new-secret');
  });

  // React writes the value of a controlled input into its `value` attribute, so the attribute tells the two apart.
  it('never holds the typed key in React, and empties the field after the save', async () => {
    const { onSaved } = renderForm(providerKey());
    const secret = screen.getByLabelText('New key');
    type('New key', 'TEST-new-secret');
    type('Label', 'TEST-renamed');
    expect(secret).toHaveValue('TEST-new-secret');
    expect(secret).not.toHaveAttribute('value', 'TEST-new-secret');
    fireEvent.click(button('Test and save'));

    await waitFor(() => expect(onSaved).toHaveBeenCalled());
    expect(update().mock.calls[0][2].apiKey).toBe('TEST-new-secret');
    expect(secret).toHaveValue('');
  });

  it('takes a key of spaces for none', () => {
    renderForm(providerKey());
    type('New key', '  ');
    expect(button('Save')).toBeEnabled();
  });

  it.each([
    ['25.00', 2_500_000],
    ['0.29', 29_000],
    ['1.1', 110_000],
    ['', null],
  ])('sends the budget "%s" as %s millicents', async (typed, millicents) => {
    renderForm(providerKey({ budget: keyBudget({ limitMillicents: 5_000_000 }) }));
    type('Budget (USD)', typed);
    fireEvent.click(button('Save'));

    await waitFor(() => expect(update()).toHaveBeenCalled());
    expect(update().mock.calls[0][2].budgetMillicents).toBe(millicents);
  });

  it.each(['0', '0.00', '-1', '1.005', '1e3', '1,5', 'TEST', '1\u200b0'])('refuses the budget "%s"', typed => {
    renderForm(providerKey());
    type('Budget (USD)', typed);

    expect(screen.getByRole('alert')).toHaveTextContent('Enter an amount above 0');
    expect(button('Save')).toBeDisabled();
  });

  it('sends back an untouched budget that is finer than a cent', async () => {
    renderForm(providerKey({ budget: keyBudget({ limitMillicents: 2_500_500 }) }));
    expect(screen.getByLabelText('Budget (USD)')).toHaveValue('25.005');
    fireEvent.click(button('Save'));

    await waitFor(() => expect(update()).toHaveBeenCalled());
    expect(update().mock.calls[0][2].budgetMillicents).toBe(2_500_500);
  });

  it('does not send back a budget that the read may have rounded, and takes a new amount', async () => {
    renderForm(providerKey({ budget: keyBudget({ limitMillicents: Number.MAX_SAFE_INTEGER + 1 }) }));
    type('Label', 'TEST-renamed');
    expect(screen.getByRole('alert')).toHaveTextContent('at most 90 billion');
    expect(button('Save')).toBeDisabled();

    type('Budget (USD)', '25.00');
    fireEvent.click(button('Save'));
    await waitFor(() => expect(update()).toHaveBeenCalled());
    expect(update().mock.calls[0][2].budgetMillicents).toBe(2_500_000);
  });

  it.each(['0', '32', '', '1.5'])('refuses the reset day "%s"', typed => {
    renderForm(providerKey());
    type('Reset day', typed);

    expect(screen.getByRole('alert')).toHaveTextContent('Enter a day from 1 to 31.');
    expect(button('Save')).toBeDisabled();
  });

  it.each(['1', '31'])('takes the reset day %s', typed => {
    renderForm(providerKey());
    type('Reset day', typed);
    expect(button('Save')).toBeEnabled();
  });

  it('shows the vendor refusal and stays open with what was typed', async () => {
    update().mockRejectedValue(new Error('TEST-vendor refused the key'));
    const { onClose, onSaved } = renderForm(providerKey());
    type('Label', 'TEST-renamed');
    type('New key', 'TEST-bad-secret');
    fireEvent.click(button('Test and save'));

    expect(await screen.findByRole('alert')).toHaveTextContent('TEST-vendor refused the key');
    expect(screen.getByLabelText('Label')).toHaveValue('TEST-renamed');
    expect(screen.getByLabelText('New key')).toHaveValue('TEST-bad-secret');
    expect(button('Test and save')).toBeEnabled();
    expect(onClose).not.toHaveBeenCalled();
    expect(onSaved).not.toHaveBeenCalled();
    expect(keysApi.invalidateProviderKeys).not.toHaveBeenCalled();
  });

  it('saves once, however often Save is clicked while it runs', () => {
    update().mockReturnValue(new Promise(() => {}));
    renderForm(providerKey());
    fireEvent.click(button('Save'));

    expect(button('Saving…')).toBeDisabled();
    fireEvent.click(button('Saving…'));
    expect(update()).toHaveBeenCalledTimes(1);
  });

  it('says when the secret was last replaced', () => {
    renderForm(providerKey({ keyChangedAt: '1970-01-01T00:00:00Z' }));
    expect(screen.getByText(/^Key last changed on/)).toBeInTheDocument();
  });

  it('says nothing of a change when the secret was never replaced', () => {
    renderForm(providerKey({ keyChangedAt: null }));
    expect(screen.queryByText(/^Key last changed on/)).toBeNull();
  });

  it.each([
    ['says that the budget is reached', true, '2099-01-01T00:00:00Z', 1],
    ['does not say so below the budget', false, '2099-01-01T00:00:00Z', 0],
    ['does not say so once the reset is past', true, '1970-01-01T00:00:00Z', 0],
  ])('%s', (_name, reached, resetsAt, shown) => {
    renderForm(providerKey({ budget: keyBudget({ reached, resetsAt }) }));
    expect(screen.queryAllByText('Budget reached')).toHaveLength(shown);
  });

  it.each([
    ['About reset day — key', "A day after the month's end means the month's last day. The reset is at midnight UTC."],
    ['About new key — key', 'A key can only be replaced, never read back.'],
  ])('explains itself at "%s"', (about, hint) => {
    renderForm(providerKey());
    fireEvent.focus(button(about));
    expect(screen.getByRole('tooltip')).toHaveTextContent(hint);
  });
});

describe('KeyForm — where the key goes', () => {
  it.each<[string, keysApi.KeyView | null]>([
    ['API key', null],
    ['New key', providerKey()],
  ])('keeps the address it opened with for "%s", whatever the provider has later', async (field, initial) => {
    const { onSaved, moveProvider } = renderForm(initial);
    type('Label', 'TEST-key');
    type(field, 'TEST-secret');
    moveProvider('https://moved.example.test/v1');

    expect(screen.getByLabelText(field)).toHaveAccessibleDescription(`The key you enter is sent to ${SHOWN}`);
    fireEvent.click(button('Test and save'));

    await waitFor(() => expect(onSaved).toHaveBeenCalled());
    const sent = initial ? update().mock.calls[0][2] : add().mock.calls[0][1];
    expect(sent).toMatchObject({ apiKey: 'TEST-secret', baseUrl: SHOWN });
  });
});

describe('KeyForm — add', () => {
  it('needs a label and a secret before Save', async () => {
    const { onSaved } = renderForm(null);
    type('Label', 'TEST-second');
    expect(button('Save')).toBeDisabled();
    type('API key', 'TEST-key');
    type('Label', ' ');
    expect(button('Test and save')).toBeDisabled();
    type('Label', 'TEST-second');
    fireEvent.click(button('Test and save'));

    await waitFor(() => expect(onSaved).toHaveBeenCalledWith(providerKey({ id: 'TEST-key-new' }), true));
    expect(add()).toHaveBeenCalledWith('TEST-provider-1',
      { label: 'TEST-second', apiKey: 'TEST-key', baseUrl: SHOWN, budgetMillicents: null, budgetResetDay: 1 });
    expect(screen.queryByText(/^Key last changed on/)).toBeNull();
  });
});
