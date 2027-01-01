import type { CheckWithTools } from '../repositories/factory/checks/toolRules';
import type { PillTone } from './SoftPill';
import type { WorkVerification } from './workPreparationApi';

type CheckResult = WorkVerification['checks'][number];

export interface VerifyRow {
  command: string;
  /** Null when it is not known which check this was. */
  tools: string[] | null;
  /** What the run worker reported; null for a check that it did not come to. */
  check: CheckResult | null;
  result: { tone: PillTone; words: string };
}

/** The shell's codes for "cannot run" and "not found"; the server reads them as a missing tool. */
const NO_TOOL_CODES = [126, 127];

function resultOf(check: CheckResult | null, reason: string | null): VerifyRow['result'] {
  if (!check || check.exitCode === null) {
    // After a lost answer nobody knows what ran. A check that was lost with its pod, or in its first second, has no time.
    if (reason === 'verify_could_not_run') return { tone: 'muted', words: 'No result' };
    // A check with a time did begin. Only the time limit says why it has no exit code.
    if (check && check.wallMillis > 0) return { tone: 'muted', words: reason === 'timed_out' ? 'Stopped' : 'No result' };
    return { tone: 'muted', words: 'Did not run' };
  }
  if (check.exitCode === 0) return { tone: 'good', words: 'Passed' };
  return reason === 'tool_missing' && NO_TOOL_CODES.includes(check.exitCode) ? { tone: 'warn', words: 'Tool missing' } : { tone: 'crit', words: 'Failed' };
}

/** Every check of the approval with its result, also those that the verify did not come to. */
export function verifyRows({ checks, reason }: WorkVerification, bound: CheckWithTools[]): VerifyRow[] {
  const isSame = checks.length <= bound.length && checks.every((check, index) => check.command === bound[index].command);
  const row = (command: string, tools: string[] | null, check: CheckResult | null) => ({ command, tools, check, result: resultOf(check, reason) });
  return isSame ? bound.map(({ command, tools }, index) => row(command, tools, checks[index] ?? null))
    : checks.map(check => row(check.command, null, check));
}
