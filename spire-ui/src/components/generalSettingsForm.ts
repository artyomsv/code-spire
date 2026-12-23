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
import { putAutomaticRestart, type StoredAutomaticRestart } from '../automaticRestartApi';
import { putCheckLogLimit, type StoredCheckLogLimit } from '../checkLogLimitApi';
import { checkLogLimitPayload, checkLogLimitText, validateCheckLogLimit } from './CheckLogLimitField';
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
  /** Automatic restart: five values, one setting. */
  restart: AutomaticRestartValues;
  /** Only on the form as loaded: the stored row cannot be used, so any Save must replace it. */
  restartInvalid?: boolean;
  /** The CI log limit in KiB, as text: a blank field sends null (the default, 256), never 0. */
  checkLog: string;
  /** Only on the form as loaded: the stored limit is not a valid one, so a blank Save must still clear it. */
  checkLogInvalid?: boolean;
}

/**
 * The first field error, or null. Checked before anything is sent: a typed 0 is rejected outright, not just skipped,
 * and rejecting it means the OTHER groups are not saved either on the same click — one Save for the whole page.
 */
export function validateGeneral(form: GeneralForm, loaded?: GeneralForm): string | null {
  return validateDiffLimit(form.diffLimit) ?? validateMaxAgents(form.maxAgents)
    ?? validateRestart(form.restart) ?? validateCheckLogLimit(form.checkLog) ?? validateCapFields(form.caps, loaded?.caps);
}

/** The form fields for a stored limit: its text, and whether the stored row is invalid. */
export function diffLimitFields(stored: StoredReviewDiffLimit): Pick<GeneralForm, 'diffLimit' | 'diffLimitInvalid'> {
  return { diffLimit: diffLimitText(stored), diffLimitInvalid: stored.invalidStoredValue === true };
}

/** The form fields for a stored agent cap: its text, and whether the stored row is invalid. */
export function maxAgentsFields(stored: StoredReviewMaxAgents): Pick<GeneralForm, 'maxAgents' | 'maxAgentsInvalid'> {
  return { maxAgents: maxAgentsText(stored), maxAgentsInvalid: stored.invalidStoredValue === true };
}

/** The form fields for the stored automatic restart, and whether its row cannot be used. */
export function restartFields(stored: StoredAutomaticRestart): Pick<GeneralForm, 'restart' | 'restartInvalid'> {
  return { restart: restartValues(stored), restartInvalid: stored.invalidStoredValue === true };
}

/** The form fields for a stored CI log limit: its text, and whether the stored row is invalid. */
export function checkLogFields(stored: StoredCheckLogLimit): Pick<GeneralForm, 'checkLog' | 'checkLogInvalid'> {
  return { checkLog: checkLogLimitText(stored), checkLogInvalid: stored.invalidStoredValue === true };
}

/**
 * Writes only the groups that moved since `loaded` (an untouched group is not rewritten because its sibling was) and
 * returns what the server stored, since it clamps out-of-range values. An invalid stored limit is always written, so a
 * blank Save deletes it.
 */
export async function saveChangedGroups(form: GeneralForm, loaded: GeneralForm): Promise<GeneralForm> {
  const sendsDiffLimit = loaded.diffLimitInvalid === true || form.diffLimit.trim() !== loaded.diffLimit;
  const sendsMaxAgents = loaded.maxAgentsInvalid === true || form.maxAgents.trim() !== loaded.maxAgents;
  const sendsRestart = loaded.restartInvalid === true || differs(form.restart, loaded.restart);
  const sendsCheckLog = loaded.checkLogInvalid === true || form.checkLog.trim() !== loaded.checkLog;
  const [review, conversation, caps, limit, agents, restart, checkLog] = await Promise.all([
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
    sendsRestart
      ? putAutomaticRestart(restartPayload(form.restart)).then(restartFields)
      : Promise.resolve({ restart: loaded.restart, restartInvalid: loaded.restartInvalid }),
    sendsCheckLog
      ? putCheckLogLimit(checkLogLimitPayload(form.checkLog)).then(checkLogFields)
      : Promise.resolve({ checkLog: loaded.checkLog, checkLogInvalid: loaded.checkLogInvalid }),
  ]);
  return { review, conversation, caps, ...limit, ...agents, ...restart, ...checkLog };
}

function differs(a: unknown, b: unknown): boolean {
  return JSON.stringify(a) !== JSON.stringify(b);
}
