/** Why the delivery of a finished build waits or stopped, in the operator's words. */
export const DELIVERY_REASONS: Record<string, string> = {
  policy_changed_before_delivery: 'Policy changed before delivery completed. Delivery has stopped.',
  publication_permit_expired: 'No publication outcome was observed before permission expired. Delivery has stopped.',
  publication_dispatch_uncertain: 'Publication was not acknowledged. Its outcome is still being checked.',
  publication_dispatch_missed: 'Publication could not be dispatched. The current policy will be checked before retrying.',
  build_store_unavailable: 'The build store that has this build gives no answer. Delivery goes on when it answers.',
  publisher_not_ready: 'The run worker could not make the publisher of this build ready. Delivery is tried again each minute. The log of the run worker names the cause.',
  build_host_away: 'No run worker that can read this build is at work. Start the run worker of the host that made it. Delivery goes on by itself then. If that worker runs already, its host has a new name: see "The name of the host" in deploy/README.md. If the host is gone for good, stop the item.',
  publication_failed: 'The publisher did not report a successful delivery.',
  held_run_not_ready: 'The build has no observed checkpoint ready for publication.',
  verified_build_required: 'Delivery requires verification of this build.',
  verified_checkpoint_not_observed: 'Verification of the retained build could not be confirmed.',
  draft_pr_unsupported: 'This forge cannot create the requested draft pull request.',
  requested_pr_state_not_observed: 'The forge did not confirm the requested pull request state.',
  proposal_outcome_unknown: 'The pull request response was lost. The forge is being checked for an existing request.',
};
