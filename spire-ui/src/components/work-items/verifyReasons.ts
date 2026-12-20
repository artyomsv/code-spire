/** Accept unverified (artyomsv/code-spire#615): the fact in an item's history, and why the answer was refused. */
export const VERIFY_ACCEPT_REASONS: Record<string, string> = {
  verify_accepted_unverified: 'An operator accepted this build although its checks did not run. It is not verified.',
  verify_skipped_no_checks: 'No check commands are set, so verification was skipped. This build is not verified.',
  accept_requires_unverified_result: 'Only a build whose checks did not run can be accepted unverified. A failed check cannot.',
  unverified_result_not_acceptable: 'This result leaves no build to go on with, so it cannot be accepted. Retry the build, or stop.',
};
