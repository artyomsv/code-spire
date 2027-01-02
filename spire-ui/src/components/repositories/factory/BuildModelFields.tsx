import { TriangleAlert } from 'lucide-react';
import type { LlmModelView } from '../../../api';
import { TOKEN_TYPE_LABEL, unpricedTypesFor } from '../../../llmPricing';
import SettingField from '../../SettingField';
import type { HarnessModels, PayWith } from './buildDefaultsApi';
import type { ImageModels, ImageReadTimes } from './imageModels';

/** Why a harness has no model list, as a sentence. The empty dropdown alone could mean any of these. */
const NO_LIST: Record<string, string> = {
  UNKNOWN: 'The run worker has not said which models this harness runs yet. Showing the price list instead.',
  NO_CATALOGUE: 'This agent image does not say which models it runs — it was built without deploy/agent/build-codex.sh. Showing the price list instead.',
  UNREADABLE: 'This agent image declares a model list that could not be read. Showing the price list instead.',
  IMAGE_UNAVAILABLE: 'The agent image could not be reached, so its model list is unknown. Showing the price list instead.',
};

const missingLabel = (types: string[]) => types.map(type => TOKEN_TYPE_LABEL[type as keyof typeof TOKEN_TYPE_LABEL]).join(', ');

/**
 * Why an offered model cannot be paid for with an API key, from the local price list: an API-key run needs a rate for
 * every type the harness reports, and the save would refuse it anyway. Only for a server that sends no keyPriced.
 */
function localBlock(price: LlmModelView | undefined, unpriced: (model: LlmModelView) => string[]): string | null {
  if (!price) return 'no price yet — add it in Settings → AI providers → Models';
  const missing = unpriced(price);
  return missing.length ? `no price for ${missingLabel(missing)}` : null;
}

/** One choosable model: what it is called, and why it cannot be chosen when it cannot. */
export interface ModelChoice { value: string; label: string; blocked: string | null }

/**
 * The models to offer for this harness, and what blocks each (M3.5 part M).
 *
 * <p>When the image says what it runs, THAT is the list — the price list only decides whether each one
 * can be paid for. When it does not, the price list is all there is, which is what this screen offered
 * before, and the screen says so rather than presenting it as the harness's own list.
 */
export function modelChoices(harness: string, known: HarnessModels | undefined, priced: LlmModelView[],
                             reported: Record<string, string[]>, payWith: PayWith = 'API_KEY'): ModelChoice[] {
  // A subscription is not priced per token (M3.5 part F): no model is held back for a missing rate.
  const subscription = payWith === 'SUBSCRIPTION';
  const unpriced = (model: LlmModelView) => (harness && !subscription ? unpricedTypesFor(model, reported[harness]) : []);
  if (known?.status === 'OK') {
    // The server says which offered models an API key can pay for; only those are offered for a key, and its answer
    // decides (it resolves catalog aliases, which the local list below cannot). An older server sends no list, and
    // the local price list then marks the rest as blocked instead.
    const keyPriced = Array.isArray(known.keyPriced) ? known.keyPriced : null;
    return known.offered.filter(model => subscription || keyPriced === null || keyPriced.includes(model.slug)).map(model => ({
      value: model.slug,
      label: model.displayName === model.slug ? model.slug : `${model.displayName} (${model.slug})`,
      blocked: subscription || keyPriced !== null ? null : localBlock(priced.find(entry => entry.name === model.slug), unpriced),
    }));
  }
  return priced.map(model => {
    const missing = unpriced(model);
    return {
      value: model.name,
      label: model.name === model.label ? model.label : `${model.label} (${model.name})`,
      blocked: missing.length ? `no price for ${missingLabel(missing)}` : null,
    };
  });
}

function ReadTime({ value }: { value: string }) {
  return <time dateTime={value}>{value.replace('T', ' ').replace(/Z$/, ' UTC')}</time>;
}

function ImageWarning({ image, label }: { image: ImageReadTimes; label?: string }) {
  if (!image.failedAt) return null;
  return <p className="factory-note" role="status">
    <TriangleAlert size={14} aria-hidden="true" /> {label && <strong>{label}. </strong>}
    Latest image read failed at <ReadTime value={image.failedAt} />.
    {image.observedAt && <> Last good model list read at <ReadTime value={image.observedAt} />.</>}
  </p>;
}

interface Props {
  harness: string;
  known: ImageModels | undefined;
  choices: ModelChoice[];
  model: string;
  effort: string;
  setModel: (model: string) => void;
  setEffort: (effort: string) => void;
  /** Which setting these fields belong to, for the info controls' names. */
  scope?: string;
}

/**
 * The model and its thinking level, chosen together because the levels belong to the model.
 *
 * <p>Codex shows its models as "Select Model and Effort", and the levels differ per model — measured
 * 2026-09-18, one allows low to ultra and another only low to xhigh. So the level list is rebuilt from the
 * chosen model every time, and it is offered only when the image said which levels exist: there is nothing
 * honest to offer otherwise, and the save refuses a level it cannot check.
 */
export default function BuildModelFields({ harness, known, choices, model, effort, setModel, setEffort, scope = 'build setup' }: Props) {
  const runs = known?.status === 'OK' ? known.offered.find(entry => entry.slug === model) : undefined;
  return <>
    {harness && known && <ImageWarning image={known} label={known.preparationImage && 'Build image'} />}
    {harness && known?.preparationImage && <ImageWarning image={known.preparationImage} label="Specification and plan image" />}
    {harness && known && known.status !== 'OK' && <p className="factory-note" role="status">{NO_LIST[known.status]}</p>}
    <SettingField label="Model" scope={scope} hint="Required. The model the agent calls. An API-key run also needs a rate for every token type this harness reports, set in Settings → AI providers → Models.">
      <select aria-label="Model" value={model} onChange={event => { setModel(event.target.value); setEffort(''); }}>
        <option value="">{choices.length ? 'Select a model' : 'No model is available'}</option>
        {choices.map(choice => <option key={choice.value} value={choice.value} disabled={choice.blocked !== null}>
          {choice.label}{choice.blocked ? ` — ${choice.blocked}` : ''}</option>)}
        {model && !choices.some(choice => choice.value === model) && <option value={model}>{model} (not offered here)</option>}
      </select></SettingField>
    {runs && runs.efforts.length > 0 && <SettingField label="Thinking level" scope={scope} hint="How hard the model thinks. The levels are the ones this model offers; deeper costs more and takes longer.">
      <select aria-label="Thinking level" value={effort} onChange={event => setEffort(event.target.value)}>
        <option value="">Model default ({runs.defaultEffort})</option>
        {runs.efforts.map(level => <option key={level} value={level}>{level}</option>)}
      </select></SettingField>}
  </>;
}
