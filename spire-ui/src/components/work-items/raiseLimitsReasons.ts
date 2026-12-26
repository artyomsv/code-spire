/** Why an item stopped at a limit of its policy, and why a raise of its limits was refused (artyomsv/code-spire#755). */
export const RAISE_LIMITS_REASONS: Record<string, string> = {
  policy_cap_reached: 'This item reached a limit of its policy. An admin can use Raise limits to go on.',
  limit_raise_unavailable: 'This item is not stopped at a limit now, so there is nothing to raise. Read it again.',
  limit_still_reached: 'The new numbers do not free this item, so nothing was recorded.',
  limits_changed: 'The numbers changed after they were shown, so nothing was recorded. Check them again.',
  limit_build_ended: 'The finished build of this item is no longer kept, so raising its limits cannot continue it. Readmit builds the work again.',
  work_item_changed: 'The item changed in the meantime. Read it again.',
  review_fix_not_auto: 'The current policy does not let the factory repair a review by itself.',
};
