/** Expected operator language for both the answer response and the persisted item. */
export const decisionConflicts = [
  ['policy_changed_requires_new_decision', 'factory policy changed'],
  ['authority_changed_requires_new_decision', 'source account or its approval permissions'],
  ['generation_changed_requires_new_decision', 'new generation'],
  ['phase_changed_requires_new_decision', 'different phase'],
  ['item_changed_requires_new_decision', 'step, build or verification result'],
  ['labels_changed_requires_new_decision', 'labels or the people who applied them'],
  ['artifacts_changed_requires_new_decision', 'specification, plan or bound revision'],
] as const;
