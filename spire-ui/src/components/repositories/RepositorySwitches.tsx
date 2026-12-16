import { BLOCK_APPROVAL_AT_LABEL, type BlockApprovalAt } from '../../api';
import SettingField from '../SettingField';
import type { RepositoryInput } from './repositoriesApi';
import RepositoryStartReview from './RepositoryStartReview';

interface Props {
  fields: RepositoryInput;
  onChange: (next: Partial<RepositoryInput>) => void;
}

const LEVELS: BlockApprovalAt[] = ['BLOCKER', 'MAJOR', 'MINOR'];

/** "Only Major and above block from round" (V134): 0 is never, then rounds 2 to 6; 3 when the server sent none. */
const ROUNDS = [0, 2, 3, 4, 5, 6];
export const DEFAULT_MAJOR_BLOCKS_FROM_ROUND = 3;

/**
 * Only the GitHub adapter can set a pull request's labels (V120) and read its checks (V121); both settings are hidden
 * for the other forges.
 */
const LABEL_FORGES = new Set(['github']);

/**
 * Whether the repository is served at all, whether the reviewer may change a pull request's merge state, and which
 * open findings block approval (V115), and on GitHub whether each review leaves a verdict label (V120).
 */
export default function RepositorySwitches({ fields, onChange }: Props) {
  return <>
    <label className="field-check"><input type="checkbox" checked={fields.enabled} onChange={e => onChange({ enabled: e.target.checked })} /><span>Enabled</span></label>
    <label className="field-check"><input type="checkbox" checked={fields.reviewerMayApprove} onChange={e => onChange({ reviewerMayApprove: e.target.checked })} /><span>Reviewer may approve</span></label>
    <p className="prov-sub">Off: every review is posted as a comment and the bot never changes a pull request's merge state.</p>
    <SettingField label="Block approval at" scope="repository"
      hint="The lowest severity of an open finding that stops the review from approving.">
      <select aria-label="Block approval at" value={fields.blockApprovalAt}
        onChange={e => onChange({ blockApprovalAt: e.target.value as BlockApprovalAt })}>
        {LEVELS.map(level => <option key={level} value={level}>{BLOCK_APPROVAL_AT_LABEL[level]}</option>)}
      </select></SettingField>
    <p className="prov-sub">Open findings at this level or higher make the review Request changes and hold a factory land. Info and nits never block.</p>
    <SettingField label="Only Major and above block from round" scope="repository"
      hint="From this round an open Minor finding no longer holds the pull request. A Minor on a changed line is still posted; a new finding off the changed lines is posted only when it is a Blocker.">
      <select aria-label="Only Major and above block from round"
        value={fields.majorBlocksFromRound ?? DEFAULT_MAJOR_BLOCKS_FROM_ROUND}
        onChange={e => onChange({ majorBlocksFromRound: Number(e.target.value) })}>
        {ROUNDS.map(round => <option key={round} value={round}>{round === 0 ? 'Never' : `Round ${round}`}</option>)}
      </select></SettingField>
    {LABEL_FORGES.has(fields.scmType) && <>
      <label className="field-check"><input type="checkbox" checked={fields.verdictLabels} onChange={e => onChange({ verdictLabels: e.target.checked })} /><span>Verdict labels</span></label>
      <p className="prov-sub">Sets review: approved or review: changes-requested after each review and removes other review: labels. With Start review after checks finish, a red build sets review: ci-failed.</p>
      <RepositoryStartReview fields={fields} onChange={onChange} />
    </>}
  </>;
}
