export const WORK_COMMAND_REASONS = {
  work_item_stopped_by_operator: 'An operator stopped this work item.',
  work_item_changed: 'The work item changed. Refresh the workflow and review it again.',
  work_item_stop_unavailable: 'This work item has already completed or stopped.',
  work_item_unknown: 'That work item no longer exists.',
  branch_kept_after_stop: 'The branch was kept after Stop.',
};

const STOP_REASONS = new Set(['work_item_stopped_by_operator', 'gate_rejected', 'verify_stopped_by_operator',
  'land_stopped_by_operator', 'review_fix_stopped_by_operator']);

export function stoppedByOperator(item: { workflowStatus: string; reason: string }) {
  return item.workflowStatus === 'stopped' && STOP_REASONS.has(item.reason);
}
