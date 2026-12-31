import type { OutstandingCheck } from './workPreparationApi';

// Only the server's cause code selects prose. Older records may have neither a name nor a cause.
const reasons = new Map([
  ['DEPENDENCY_TRANSFER', 'A dependency download failed during transfer.'],
  ['RUNNER_LOST', 'The CI runner lost its connection.'],
  ['TIME_LIMIT', 'The CI job exceeded its execution time limit.'],
  ['CODE', 'A test or source check failed.'],
  ['UNKNOWN', 'The cause is unknown.'],
]);

export default function CheckExplanation({ check }: { check: OutstandingCheck }) {
  const reason = reasons.get(check.cause ?? '');
  const name = reason && check.name && /^[A-Za-z0-9][A-Za-z0-9 ._()+/,-]{0,159}$/.test(check.name)
    && !/bearer |password|token|secret|gh[pousr]_|github_pat_|[a-z0-9_]{32}/i.test(check.name)
    ? check.name : `Check ${check.number}`;
  return <><strong>{name}</strong> · {reason ?? 'The cause is unknown.'}</>;
}
