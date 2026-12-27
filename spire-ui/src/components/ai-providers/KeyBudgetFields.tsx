import { useId } from 'react';
import SettingField from '../SettingField';
import type { KeyView } from './aiProvidersApi';
import { budgetToSend, resetDayOf, type KeyFields } from './keyFields';

const BAD_BUDGET = 'Enter an amount above 0 and at most 90 billion, with no more than 2 decimals, or leave it empty.';
const BAD_DAY = 'Enter a day from 1 to 31.';

interface KeyBudgetFieldsProps {
  fields: KeyFields;
  /** Null adds a key. */
  initial: KeyView | null;
  onPatch: (change: Partial<KeyFields>) => void;
}

/** A key's budget and its reset day, each with why it cannot be saved. */
export default function KeyBudgetFields({ fields, initial, onPatch }: KeyBudgetFieldsProps) {
  const ids = useId();
  return (
    <>
      <div className="field-row-2">
        <SettingField label="Budget (USD)" scope="key" inputId={`${ids}-budget`} hint="Empty means no budget.">
          <input id={`${ids}-budget`} className="mono" inputMode="decimal" value={fields.budget}
            onChange={e => onPatch({ budget: e.target.value })} />
        </SettingField>
        <SettingField label="Reset day" scope="key" inputId={`${ids}-day`}
          hint="1 to 31. A day after the month's end means the month's last day. The reset is at midnight UTC.">
          <input id={`${ids}-day`} className="mono" inputMode="numeric" value={fields.resetDay}
            onChange={e => onPatch({ resetDay: e.target.value })} />
        </SettingField>
      </div>
      {budgetToSend(fields.budget, initial) === undefined && (
        <div className="modal-msg modal-error" role="alert">{BAD_BUDGET}</div>
      )}
      {resetDayOf(fields.resetDay) === undefined && <div className="modal-msg modal-error" role="alert">{BAD_DAY}</div>}
      <small className="field-hint">
        The key stops when this app has spent the budget. It starts again on the reset day, or when you raise the
        budget.
      </small>
    </>
  );
}
