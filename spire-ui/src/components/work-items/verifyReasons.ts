/** The tools of a check: why a save is refused, and why a check with tools did not run. */
export const CHECK_TOOL_REASONS: Record<string, string> = {
  check_image_unavailable: 'The image of a check could not be made or pulled, or the run worker is of an older version. So the checks did not all run. This says nothing about the code.',
  image_registry_required: 'A check with tools needs an image registry. Select one in Settings → Image registries, then save again.',
  verify_tools_mismatch: 'The tools do not match the check commands. Reload the page and change the checks again.',
  verify_tools_invalid: 'A tool of a check has a name that no tool can have. Reload the page and pick the tools again.',
  verify_tools_required: 'A check has tools, and this page did not send them. Reload the page and change the checks again.',
};

/** Accept unverified (artyomsv/code-spire#615): the fact in an item's history, and why the answer was refused. */
export const VERIFY_ACCEPT_REASONS: Record<string, string> = {
  verify_accepted_unverified: 'An operator accepted this build although its checks did not run. It is not verified.',
  verify_skipped_no_checks: 'No check commands are set, so verification was skipped. This build is not verified.',
  accept_requires_unverified_result: 'Only a build whose checks did not run can be accepted unverified. A failed check cannot.',
  unverified_result_not_acceptable: 'This result leaves no build to go on with, so it cannot be accepted. Retry the build, or stop.',
};
