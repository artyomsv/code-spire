/** Why a protected-path refusal decision opened, closed, or refused an answer (artyomsv/code-spire#629). */
export const REFUSAL_REASONS: Record<string, string> = {
  push_gate_refused: 'The push gate blocked protected changes. Review the build decision.',
  refusal_stopped_by_operator: 'An operator stopped the plan after a protected change was blocked.',
  refusal_decision_required: 'This decision is about blocked protected changes. Answer it with Retry, Deliver or Stop.',
  no_accepted_changes: 'No accepted step has made changes, so there is nothing to deliver.',
  retry_exclusions_too_long: 'The blocked paths exceed the space available in the retry prompt.',
  policy_cap_reached: 'The item has no build run left for the steps that remain.',
};
