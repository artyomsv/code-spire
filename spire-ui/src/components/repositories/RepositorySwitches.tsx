import { BLOCK_APPROVAL_AT_LABEL, type BlockApprovalAt } from '../../api';
import SettingField from '../SettingField';
import type { RepositoryInput } from './repositoriesApi';
import RepositoryStartReview from './RepositoryStartReview';

interface Props {
  fields: RepositoryInput;
  onChange: (next: Partial<RepositoryInput>) => void;
}

const LEVELS: BlockApprovalAt[] = ['BLOCKER', 'MAJOR', 'MINOR'];

/** "Only Major and above block from round" (V134): 0 is never, then rounds 2 to 6; 2 when the server sent none. */
const ROUNDS = [0, 2, 3, 4, 5, 6];
export const DEFAULT_MAJOR_BLOCKS_FROM_ROUND = 2;

/** "Only Blockers block from round" (V146): 0 is never, then rounds 2 to 20; 4 when the server sent none. */
const BLOCKER_ROUNDS = [0, ...Array.from({ length: 19 }, (_, i) => i + 2)];
export const DEFAULT_BLOCKERS_FROM_ROUND = 4;

const roundLabel = (round: number): string => (round === 0 ? 'Never' : `Round ${round}`);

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
      hint="From this round a new Major is posted only on a changed line. A new Minor is not posted, and an open one no longer blocks.">
      <select aria-label="Only Major and above block from round"
        value={fields.majorBlocksFromRound ?? DEFAULT_MAJOR_BLOCKS_FROM_ROUND}
        onChange={e => onChange({ majorBlocksFromRound: Number(e.target.value) })}>
        {ROUNDS.map(round => <option key={round} value={round}>{roundLabel(round)}</option>)}
      </select></SettingField>
    <SettingField label="Only Blockers block from round" scope="repository"
      hint="From this round only a new Blocker is posted. An open Major from an earlier round still blocks.">
      <select aria-label="Only Blockers block from round"
        value={fields.blockersFromRound ?? DEFAULT_BLOCKERS_FROM_ROUND}
        onChange={e => onChange({ blockersFromRound: Number(e.target.value) })}>
        {BLOCKER_ROUNDS.map(round => <option key={round} value={round}>{roundLabel(round)}</option>)}
      </select></SettingField>
    <label className="field-check"><input type="checkbox" checked={fields.documentsMayBlock ?? false} onChange={e => onChange({ documentsMayBlock: e.target.checked })} /><span>Documents can block approval</span></label>
    <p className="prov-sub">Off: findings in documents are posted in the first review only and never hold a pull request, except a security Blocker. Files that steer agents, such as CLAUDE.md, are not documents.</p>
    {LABEL_FORGES.has(fields.scmType) && <>
      <label className="field-check"><input type="checkbox" checked={fields.verdictLabels} onChange={e => onChange({ verdictLabels: e.target.checked })} /><span>Verdict labels</span></label>
      <p className="prov-sub">Sets review: approved or review: changes-requested after each review and removes other review: labels. With Start review after checks finish, a red build sets review: ci-failed.</p>
      <RepositoryStartReview fields={fields} onChange={onChange} />
    </>}
  </>;
}
