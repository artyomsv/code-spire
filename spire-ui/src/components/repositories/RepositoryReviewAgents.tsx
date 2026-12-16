import SettingField from '../SettingField';
import type { AgentFailure, RepositoryInput, ReviewDepth } from './repositoriesApi';

interface Props {
  fields: RepositoryInput;
  /** "Review with" is a harness, where every agent still runs in one run. */
  harness: boolean;
  onChange: (next: Partial<RepositoryInput>) => void;
}

export const REVIEW_DEPTH_LABEL: Record<ReviewDepth, string> = {
  ECONOMY: 'Economy — one call',
  STANDARD: 'Standard — repository agents separately',
  THOROUGH: 'Thorough — every agent separately',
};

export const AGENT_FAILURE_LABEL: Record<AgentFailure, string> = {
  POST_WHAT_FINISHED: 'Post what finished',
  FAIL_REVIEW: 'Fail the review',
};

/** What a harness repository is told: separate runs exist on the API path only. */
export const HARNESS_AGENTS_LINE = 'Separate runs apply to API reviews; a harness runs every agent in one run for now.';

const DEPTHS: ReviewDepth[] = ['ECONOMY', 'STANDARD', 'THOROUGH'];
const FAILURES: AgentFailure[] = ['POST_WHAT_FINISHED', 'FAIL_REVIEW'];

/**
 * "Review depth" and "When an agent fails" (V130, docs/superpowers/specs/2026-12-05-review-agents-design.md §2, §6):
 * how a review's agents run on the API path, and what a review does when one of its separate agents does not finish.
 */
export default function RepositoryReviewAgents({ fields, harness, onChange }: Props) {
  return <>
    <SettingField label="Review depth" scope="repository"
      hint="How the review's agents run. Each agent run separately is its own paid call. An agent file's run: overrides this for that agent.">
      <select aria-label="Review depth" value={fields.reviewDepth ?? 'ECONOMY'}
        onChange={e => onChange({ reviewDepth: e.target.value as ReviewDepth })}>
        {DEPTHS.map(depth => <option key={depth} value={depth}>{REVIEW_DEPTH_LABEL[depth]}</option>)}
      </select></SettingField>
    <SettingField label="When an agent fails" scope="repository"
      hint="Post what finished: the findings of the agents that finished are posted, the others are named, and the review never approves. Fail the review: nothing is posted.">
      <select aria-label="When an agent fails" value={fields.agentFailure ?? 'POST_WHAT_FINISHED'}
        onChange={e => onChange({ agentFailure: e.target.value as AgentFailure })}>
        {FAILURES.map(policy => <option key={policy} value={policy}>{AGENT_FAILURE_LABEL[policy]}</option>)}
      </select></SettingField>
    {harness && <p className="prov-sub">{HARNESS_AGENTS_LINE}</p>}
  </>;
}
