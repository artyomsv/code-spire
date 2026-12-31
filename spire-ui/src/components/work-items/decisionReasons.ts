/** Why an answer to a decision was refused, or why a decision closed: the answer response and the item's history. */
export const DECISION_REASONS: Record<string, string> = {
  artifacts_changed_requires_new_decision: 'The specification, plan or bound revision changed after this decision opened.',
  land_refresh_unavailable: 'The server could not confirm a stale land decision. Nothing was approved. Review the current decision before answering.',
  gate_expired: 'This decision expired.',
  gate_changed: 'This decision was already answered, expired or replaced.',
  gate_binding_mismatch: 'The answer refers to a different generation or artifact.',
  item_not_active: 'This item is no longer active.',
  authority_changed_during_read: 'Settings changed while the factory checked the decision. Try again.',
  artifacts_changed_during_read: 'The prepared task changed during the check. Review the current task before answering.',
  policy_changed_requires_new_decision: 'The factory policy changed after this decision opened.',
  authority_changed_requires_new_decision: 'The source account or its approval permissions changed or could no longer be confirmed.',
  item_changed_requires_new_decision: 'The work item no longer matches the original decision. Its step, build or verification result may have changed.',
  generation_changed_requires_new_decision: 'The item moved to a new generation after this decision opened.',
  phase_changed_requires_new_decision: 'The item moved to a different phase after this decision opened.',
  labels_changed_requires_new_decision: 'The applied labels or the people who applied them changed after this decision opened.',
  verify_result_pending: 'The verify result is still being recorded. Try Retry build again in a moment.',
  build_store_silent: 'The build store that has this build gives no answer. This decision stays open. Press Retry build again when the store answers.',
};
