import { useState } from 'react';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import type { LlmModelView } from '../../../api';
import BuildModelFields, { modelChoices } from './BuildModelFields';
import type { HarnessModels } from './buildDefaultsApi';
import type { ImageModels } from './imageModels';

afterEach(cleanup);

/** A priced catalogue entry. Placeholder names: this is about the rules, not today's vendor list. */
function priced(name: string, notBilled: string[] = []): LlmModelView {
  return {
    id: `TEST-${name}`, type: 'openai', name, label: name, pricingMode: 'METERED',
    rates: { INPUT: 1, OUTPUT: 1 }, outputTokenParam: 'MAX_TOKENS', supportsTemperature: true,
    reasoningEffort: null, extraParams: {}, enabled: true, createdAt: '1970-01-01T00:00:00Z', source: 'MANUAL', notBilled,
  } as unknown as LlmModelView;
}

const REPORTED = { codex: ['INPUT', 'OUTPUT'] };

const KNOWN: HarnessModels = {
  status: 'OK',
  offered: [
    { slug: 'TEST-fast', displayName: 'Test Fast', defaultEffort: 'low', efforts: ['low', 'medium'], visible: true, priority: 1 },
    { slug: 'TEST-deep', displayName: 'Test Deep', defaultEffort: 'high', efforts: ['medium', 'high', 'xhigh'], visible: true, priority: 2 },
  ],
};

const failedAt = '2026-12-31T16:36:00Z';
const observedAt = '2026-12-31T16:26:00Z';

function Picker({ known }: { known: ImageModels }) {
  const [model, setModel] = useState('');
  const [effort, setEffort] = useState('');
  const choices = modelChoices('codex', known, [priced('TEST-any')], REPORTED);
  return <BuildModelFields harness="codex" known={known} choices={choices} model={model} effort={effort}
    setModel={setModel} setEffort={setEffort} />;
}

it('keeps retained choices selectable and clears the warning when fresh options arrive', () => {
  const retained = { ...KNOWN, keyPriced: ['TEST-fast'], observedAt, failedAt };
  const { rerender } = render(<Picker known={retained} />);
  const warning = screen.getByRole('status');
  expect(warning).toHaveTextContent('Latest image read failed at 2026-12-31 16:36:00 UTC');
  expect(warning).toHaveTextContent('Last good model list read at 2026-12-31 16:26:00 UTC');
  expect(screen.queryByText(/price list instead/i)).not.toBeInTheDocument();
  expect(screen.queryByRole('option', { name: /TEST-deep/ })).not.toBeInTheDocument();
  expect(screen.getByRole('option', { name: /TEST-fast/ })).toBeEnabled();
  const model = screen.getByRole('combobox', { name: 'Model' });
  fireEvent.change(model, { target: { value: 'TEST-fast' } });
  expect(model).toHaveValue('TEST-fast');
  const effort = screen.getByRole('combobox', { name: 'Thinking level' });
  fireEvent.change(effort, { target: { value: 'medium' } });
  expect(effort).toHaveValue('medium');

  rerender(<Picker known={{ ...retained, observedAt: '2026-12-31T16:37:00Z', failedAt: null }} />);
  expect(screen.queryByRole('status')).not.toBeInTheDocument();
  expect(effort).toHaveValue('medium');
});

it('labels each image separately when both reads fail during generated preparation', () => {
  const preparationImage = { failedAt: '2026-12-31T16:38:00Z', observedAt: null };
  render(<Picker known={{ ...KNOWN, observedAt, failedAt, preparationImage }} />);
  const [build, preparation] = screen.getAllByRole('status');
  expect(build).toHaveTextContent(/Build image.*16:36:00 UTC.*16:26:00 UTC/);
  expect(preparation).toHaveTextContent(/Specification and plan image.*16:38:00 UTC/);
  expect(preparation).not.toHaveTextContent(/Last good/);
});

it('offers the price list after a failed first read without inventing a good read', () => {
  render(<Picker known={{ status: 'IMAGE_UNAVAILABLE', offered: [], observedAt: null, failedAt }} />);
  expect(screen.getByText(/Latest image read failed/)).toHaveTextContent('2026-12-31 16:36:00 UTC');
  expect(screen.queryByText(/Last good/)).not.toBeInTheDocument();
  expect(screen.getByText(/Showing the price list instead/)).toBeInTheDocument();
  expect(screen.getByRole('option', { name: 'TEST-any' })).toBeEnabled();
});

it('distinguishes catalog offers from a verified image list and accepts older options', () => {
  const { rerender } = render(<Picker known={{ ...KNOWN, observedAt: null, failedAt }} />);
  expect(screen.getByRole('status')).toHaveTextContent(/Latest image read failed/);
  expect(screen.queryByText(/Last good|price list instead/i)).not.toBeInTheDocument();
  rerender(<Picker known={KNOWN} />);
  expect(screen.queryByRole('status')).not.toBeInTheDocument();
  expect(screen.getByRole('option', { name: /TEST-fast/ })).toBeInTheDocument();
});

// The operator's report: codex was offered Claude and Gemini. When the image says what it runs, the
// price list must not add models of its own — it only decides whether each one can be paid for.
it('offers the models the harness runs, not everything on the price list', () => {
  const choices = modelChoices('codex', KNOWN, [priced('TEST-fast'), priced('TEST-claude'), priced('TEST-gemini')], REPORTED);

  expect(choices.map(choice => choice.value)).toEqual(['TEST-fast', 'TEST-deep']);
});

// A model the harness runs but nobody has priced yet is SHOWN — so the operator learns it exists — and
// blocked with the reason, because an API-key run cannot be paid for without a rate.
it('shows a model the harness runs but that has no price, and says what is missing', () => {
  const choices = modelChoices('codex', KNOWN, [priced('TEST-fast')], REPORTED);

  const deep = choices.find(choice => choice.value === 'TEST-deep');
  expect(deep?.blocked).toMatch(/no price yet/);
  expect(choices.find(choice => choice.value === 'TEST-fast')?.blocked).toBeNull();
});

// Every option disabled makes the select ignore clicks and keys, which reads as broken (operator,
// 2026-09-23). The screen names the reason; see BuildStep.
it('marks every model blocked when none has a price', () => {
  const choices = modelChoices('codex', KNOWN, [], REPORTED);

  expect(choices.every(choice => choice.blocked !== null)).toBe(true);
});

// When the image did not say, the price list is all there is — what this screen offered before — and it
// is not dressed up as the harness's own list.
it('falls back to the price list, and says why, when the harness list is unknown', () => {
  const unknown: HarnessModels = { status: 'NO_CATALOGUE', offered: [] };
  const choices = modelChoices('codex', unknown, [priced('TEST-any')], REPORTED);

  expect(choices.map(choice => choice.value)).toEqual(['TEST-any']);

  render(<BuildModelFields harness="codex" known={unknown} choices={choices} model="" effort=""
    setModel={() => { }} setEffort={() => { }} />);
  expect(screen.getByRole('status')).toHaveTextContent(/built without deploy\/agent\/build-codex\.sh/);
});

// The levels belong to the model: Codex itself offers "Model and Effort" together, and they differ per
// model. Choosing a different model must rebuild the list from THAT model.
it('offers the thinking levels of the chosen model, with its own default named', () => {
  const choices = modelChoices('codex', KNOWN, [priced('TEST-fast'), priced('TEST-deep')], REPORTED);
  render(<BuildModelFields harness="codex" known={KNOWN} choices={choices} model="TEST-deep" effort=""
    setModel={() => { }} setEffort={() => { }} />);

  const levels = Array.from(screen.getByRole('combobox', { name: 'Thinking level' }).querySelectorAll('option')).map(option => option.textContent);
  expect(levels).toEqual(['Model default (high)', 'medium', 'high', 'xhigh']);
});

// Nothing honest to offer when the image did not say which levels exist, and the save refuses a level it
// cannot check — so no level control is shown at all.
it('offers no thinking level when the harness list is unknown', () => {
  const unknown: HarnessModels = { status: 'UNKNOWN', offered: [] };
  render(<BuildModelFields harness="codex" known={unknown} choices={modelChoices('codex', unknown, [priced('TEST-any')], REPORTED)}
    model="TEST-any" effort="" setModel={() => { }} setEffort={() => { }} />);

  expect(screen.queryByRole('combobox', { name: 'Thinking level' })).not.toBeInTheDocument();
});

// A level chosen for one model is not carried to the next: another model may not offer it at all.
it('clears the thinking level when the model changes', () => {
  let cleared = 'not-called';
  const choices = modelChoices('codex', KNOWN, [priced('TEST-fast'), priced('TEST-deep')], REPORTED);
  render(<BuildModelFields harness="codex" known={KNOWN} choices={choices} model="TEST-deep" effort="xhigh"
    setModel={() => { }} setEffort={effort => { cleared = effort; }} />);

  fireEvent.change(screen.getByRole('combobox', { name: 'Model' }), { target: { value: 'TEST-fast' } });

  expect(cleared).toBe('');
});

// A harness may run models with no thinking levels at all; an empty level list is not a choice.
it('hides the thinking level when a model declares none', () => {
  const known: HarnessModels = { status: 'OK', offered: [
    { slug: 'TEST-plain', displayName: 'Test Plain', defaultEffort: '', efforts: [], visible: true, priority: 1 }] };
  render(<BuildModelFields harness="codex" known={known} choices={modelChoices('codex', known, [priced('TEST-plain')], REPORTED)}
    model="TEST-plain" effort="" setModel={() => { }} setEffort={() => { }} />);

  expect(screen.queryByRole('combobox', { name: 'Thinking level' })).not.toBeInTheDocument();
  expect(screen.queryByText(/Model default/)).not.toBeInTheDocument();
});

// The server's own answer (keyPriced): an API key is offered only the models it can pay for; a seat any offered one.
const PRICED_BY_SERVER: HarnessModels = { ...KNOWN, keyPriced: ['TEST-fast'] };

it('does not offer an unpriced model for API-key payment', () => {
  const choices = modelChoices('codex', PRICED_BY_SERVER, [priced('TEST-fast'), priced('TEST-deep')], REPORTED, 'API_KEY');

  expect(choices.map(choice => choice.value)).toEqual(['TEST-fast']);
});

it('offers the same unpriced model for seat payment', () => {
  const choices = modelChoices('codex', PRICED_BY_SERVER, [priced('TEST-fast')], REPORTED, 'SUBSCRIPTION');

  expect(choices.map(choice => choice.value)).toEqual(['TEST-fast', 'TEST-deep']);
  expect(choices.every(choice => choice.blocked === null)).toBe(true);
});

it('offers nothing for a key when the server prices none', () => {
  const none: HarnessModels = { ...KNOWN, keyPriced: [] };

  expect(modelChoices('codex', none, [priced('TEST-fast')], REPORTED, 'API_KEY')).toEqual([]);
});

// The server's keyPriced resolves catalog aliases; the local list knows only the canonical name. An offered alias the
// server prices is runnable even though no local row carries its name.
it('trusts the server for an offered alias it prices', () => {
  const aliased: HarnessModels = {
    status: 'OK',
    offered: [{ slug: 'TEST-fast-alias', displayName: 'TEST-fast-alias', defaultEffort: 'low', efforts: ['low'], visible: true, priority: 1 }],
    keyPriced: ['TEST-fast-alias'],
  };

  const choices = modelChoices('codex', aliased, [priced('TEST-fast')], REPORTED, 'API_KEY');

  expect(choices).toEqual([{ value: 'TEST-fast-alias', label: 'TEST-fast-alias', blocked: null }]);
});
