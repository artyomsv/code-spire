import SettingField from '../SettingField';
import type { ChecksScope, RepositoryInput, StartReview } from './repositoriesApi';

interface Props {
  fields: RepositoryInput;
  onChange: (next: Partial<RepositoryInput>) => void;
}

export const START_REVIEW_LABEL: Record<StartReview, string> = {
  IMMEDIATELY: 'Immediately',
  AFTER_CHECKS: 'After checks finish',
};

/** The info control's explanation (spire-ui/docs/WIDGETS.md: explanations sit on the info control, not under it). */
export const START_REVIEW_HINT = 'When a review of a new commit starts. After checks finish: a red build gets no review '
  + 'and no charge, shown as "Skipped: checks failed", and with Verdict labels on it sets review: ci-failed while '
  + 'the commit is still the head. If a re-run of the failed checks passes on the same commit, the review '
  + 'starts again by itself (read every 15 minutes for 24 hours, or at once on the check\'s webhook). '
  + 'Checks still pending after 60 minutes start a review that never approves.';

export const CHECKS_SCOPE_LABEL: Record<ChecksScope, string> = {
  REQUIRED: 'Wait for required checks',
  ALL: 'Wait for all checks',
};

/** The second control's explanation: what each set counts, and the one thing both always wait for. */
export const CHECKS_SCOPE_HINT = 'Which checks the review waits for. Required checks: the ones GitHub requires for the '
  + 'pull request (the target branch\'s rulesets and branch protection); every check when none is required. All '
  + 'checks: every check on the commit, optional ones too, such as a code scan. Both wait for a required check that has '
  + 'not reported yet; if it never reports, the review starts after 60 minutes, names it, and never approves. When '
  + 'the reviewer account cannot read the branch\'s rules, or the branch requires a workflow, the checks cannot be '
  + 'counted: the review starts after 60 minutes and never approves.';

const CHOICES: StartReview[] = ['IMMEDIATELY', 'AFTER_CHECKS'];
const SCOPES: ChecksScope[] = ['REQUIRED', 'ALL'];

/**
 * "Start review" (V121, docs/superpowers/specs/2026-11-24-review-waits-for-ci-design.md): review a new commit at once,
 * or only once every check on it finished green. GitHub only, beside "Verdict labels"; the caller hides it elsewhere.
 * Under "After checks finish", "Wait for" (V151) picks the required checks or all of them; the choice is kept while
 * "Immediately" hides it.
 */
export default function RepositoryStartReview({ fields, onChange }: Props) {
  return (
    <>
      <SettingField label="Start review" scope="repository" hint={START_REVIEW_HINT}>
        <select aria-label="Start review" value={fields.startReview ?? 'IMMEDIATELY'}
          onChange={e => onChange({ startReview: e.target.value as StartReview })}>
          {CHOICES.map(choice => <option key={choice} value={choice}>{START_REVIEW_LABEL[choice]}</option>)}
        </select>
      </SettingField>
      {fields.startReview === 'AFTER_CHECKS' && (
        <SettingField label="Wait for" scope="repository" hint={CHECKS_SCOPE_HINT}>
          <select aria-label="Wait for" value={fields.checksScope ?? 'REQUIRED'}
            onChange={e => onChange({ checksScope: e.target.value as ChecksScope })}>
            {SCOPES.map(scope => <option key={scope} value={scope}>{CHECKS_SCOPE_LABEL[scope]}</option>)}
          </select>
        </SettingField>
      )}
    </>
  );
}
