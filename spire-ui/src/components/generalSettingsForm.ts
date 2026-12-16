import {
  setCapSettings,
  setConversationSettings,
  setReviewSettings,
  type ConversationSettings,
  type ReviewSettings,
} from '../api';
import { setReviewDiffLimit, type StoredReviewDiffLimit } from '../reviewDiffLimitApi';
import { capFieldsPayload, initialCapFields, validateCapFields, type CapFieldValues } from './CapSettings';
import { diffLimitPayload, diffLimitText, validateDiffLimit } from './ReviewDiffLimitField';
import { putReviewMaxAgents, type StoredReviewMaxAgents } from '../reviewMaxAgentsApi';
import { maxAgentsPayload, maxAgentsText, validateMaxAgents } from './ReviewMaxAgentsField';
import { putReviewRoundLimit, type StoredReviewRoundLimit } from '../reviewRoundLimitApi';
import { roundLimitPayload, roundLimitText, validateRoundLimit } from './ReviewRoundLimitField';
import { putAutomaticRestart, type StoredAutomaticRestart } from '../automaticRestartApi';
import { restartPayload, restartValues, validateRestart, type AutomaticRestartValues } from './AutomaticRestartFields';

/** Every group the General page edits, as the form holds it; also what the form was filled from. */
export interface GeneralForm {
  review: ReviewSettings;
  conversation: ConversationSettings;
  caps: CapFieldValues;
  /** Kept as text, as the cap fields are: a blank field sends null ("as much as the model allows"), never 0. */
  diffLimit: string;
  /**
   * Only on the form as loaded: the stored Review diff limit is not a valid limit. It shows as blank, so a blank Save
   * would otherwise look unchanged and leave the bad row in place (PR 456, code-quality/M-5).
   */
  diffLimitInvalid?: boolean;
  /** Max repository agents per review, as text: a blank field sends null (the default, 4), never 0. */
  maxAgents: string;
  /** Only on the form as loaded: the stored cap is not a valid one, so a blank Save must still clear it. */
  maxAgentsInvalid?: boolean;
  /** The round limit, as text: a blank field sends null (the default, 8); 0 is a real value, never. */
  roundLimit: string;
  /** Only on the form as loaded: the stored limit is not a valid one, so a blank Save must still clear it. */
  roundLimitInvalid?: boolean;
  /** Automatic restart: five values, one setting. */
  restart: AutomaticRestartValues;
  /** Only on the form as loaded: the stored row cannot be used, so any Save must replace it. */
  restartInvalid?: boolean;
}

/**
 * The first field error, or null. Checked before anything is sent: a typed 0 is rejected outright, not just skipped,
 * and rejecting it means the OTHER groups are not saved either on the same click — one Save for the whole page.
 */
export function validateGeneral(form: GeneralForm, loaded?: GeneralForm): string | null {
  return validateDiffLimit(form.diffLimit) ?? validateMaxAgents(form.maxAgents) ?? validateRoundLimit(form.roundLimit)
    ?? validateRestart(form.restart) ?? validateCapFields(form.caps, loaded?.caps);
}

/** The form fields for a stored limit: its text, and whether the stored row is invalid. */
export function diffLimitFields(stored: StoredReviewDiffLimit): Pick<GeneralForm, 'diffLimit' | 'diffLimitInvalid'> {
  return { diffLimit: diffLimitText(stored), diffLimitInvalid: stored.invalidStoredValue === true };
}

/** The form fields for a stored agent cap: its text, and whether the stored row is invalid. */
export function maxAgentsFields(stored: StoredReviewMaxAgents): Pick<GeneralForm, 'maxAgents' | 'maxAgentsInvalid'> {
  return { maxAgents: maxAgentsText(stored), maxAgentsInvalid: stored.invalidStoredValue === true };
}

/** The form fields for a stored round limit: its text, and whether the stored row is invalid. */
export function roundLimitFields(
  stored: StoredReviewRoundLimit,
): Pick<GeneralForm, 'roundLimit' | 'roundLimitInvalid'> {
  return { roundLimit: roundLimitText(stored), roundLimitInvalid: stored.invalidStoredValue === true };
}

/** The form fields for the stored automatic restart, and whether its row cannot be used. */
export function restartFields(stored: StoredAutomaticRestart): Pick<GeneralForm, 'restart' | 'restartInvalid'> {
  return { restart: restartValues(stored), restartInvalid: stored.invalidStoredValue === true };
}

/**
 * Writes only the groups that moved since `loaded` (an untouched group is not rewritten because its sibling was) and
 * returns what the server stored, since it clamps out-of-range values. An invalid stored limit is always written, so a
 * blank Save deletes it.
 */
export async function saveChangedGroups(form: GeneralForm, loaded: GeneralForm): Promise<GeneralForm> {
  const sendsDiffLimit = loaded.diffLimitInvalid === true || form.diffLimit.trim() !== loaded.diffLimit;
  const sendsMaxAgents = loaded.maxAgentsInvalid === true || form.maxAgents.trim() !== loaded.maxAgents;
  const sendsRoundLimit = loaded.roundLimitInvalid === true || form.roundLimit.trim() !== loaded.roundLimit;
  const sendsRestart = loaded.restartInvalid === true || differs(form.restart, loaded.restart);
  const [review, conversation, caps, limit, agents, rounds, restart] = await Promise.all([
    form.review.maxAttempts !== loaded.review.maxAttempts ? setReviewSettings(form.review) : Promise.resolve(loaded.review),
    differs(form.conversation, loaded.conversation)
      ? setConversationSettings(form.conversation)
      : Promise.resolve(loaded.conversation),
    differs(form.caps, loaded.caps)
      ? setCapSettings(capFieldsPayload(form.caps)).then(initialCapFields)
      : Promise.resolve(loaded.caps),
    sendsDiffLimit
      ? setReviewDiffLimit(diffLimitPayload(form.diffLimit)).then(diffLimitFields)
      : Promise.resolve({ diffLimit: loaded.diffLimit, diffLimitInvalid: loaded.diffLimitInvalid }),
    sendsMaxAgents
      ? putReviewMaxAgents(maxAgentsPayload(form.maxAgents)).then(maxAgentsFields)
      : Promise.resolve({ maxAgents: loaded.maxAgents, maxAgentsInvalid: loaded.maxAgentsInvalid }),
    sendsRoundLimit
      ? putReviewRoundLimit(roundLimitPayload(form.roundLimit)).then(roundLimitFields)
      : Promise.resolve({ roundLimit: loaded.roundLimit, roundLimitInvalid: loaded.roundLimitInvalid }),
    sendsRestart
      ? putAutomaticRestart(restartPayload(form.restart)).then(restartFields)
      : Promise.resolve({ restart: loaded.restart, restartInvalid: loaded.restartInvalid }),
  ]);
  return { review, conversation, caps, ...limit, ...agents, ...rounds, ...restart };
}

function differs(a: unknown, b: unknown): boolean {
  return JSON.stringify(a) !== JSON.stringify(b);
}
