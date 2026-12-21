/** Why a protected-path refusal decision opened, closed, or refused an answer (artyomsv/code-spire#629). */
export const REFUSAL_REASONS: Record<string, string> = {
  push_gate_refused: 'The push gate blocked protected changes. Review the build decision.',
  refusal_stopped_by_operator: 'An operator stopped the plan after a protected change was blocked.',
  refusal_decision_required: 'This decision is about blocked protected changes. Answer it with Retry, Deliver or Stop.',
  no_accepted_changes: 'No accepted step has made changes, so there is nothing to deliver.',
  retry_exclusions_too_long: 'The blocked paths exceed the space available in the retry prompt.',
  retry_runs_short: 'Retry needs one build run for each step that is left, and the item has fewer. Deliver the accepted steps or stop.',
  retry_steps_short: 'The step limit is lower than the steps that are left. Deliver the accepted steps or stop.',
  retry_prompt_too_long: 'With the current protected paths, a later step prompt is too long to send. Deliver the accepted steps or stop.',
  refusal_rebound_requires_new_decision: 'Settings or the item changed after this decision opened. It was opened again: review it and answer again.',
};
