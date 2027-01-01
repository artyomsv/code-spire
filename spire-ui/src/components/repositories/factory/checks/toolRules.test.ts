import { expect, it } from 'vitest';
import { TEST_TOOLS } from './testTools';
import { emptyChecks, entriesOf, moveCheck, refusedTools, takenBy, toolName, toolProblem, withNewCheck } from './toolRules';

const problem = (...tools: string[]) => toolProblem(tools, TEST_TOOLS);

it('accepts no tools, and a tool with everything it needs in any order', () => {
  expect(problem()).toBeNull();
  expect(problem('test-maven', 'test-jdk21')).toBeNull();
});

it('names what a tool needs', () => {
  expect(problem('test-yarn')).toBe('TEST Yarn needs Node. Add Node to this check.');
  expect(problem('test-maven')).toBe('TEST Maven needs a JDK. Add a JDK to this check.');
});

it('refuses two tools of one kind, and names a tool that this version does not have first', () => {
  expect(problem('test-jdk21', 'test-jdk25')).toBe('This check has more than one JDK. Keep one.');
  expect(problem('test-jdk21', 'test-jdk25', 'test-gone')).toBe('This version does not have the tool test-gone. Remove it from this check.');
});

it('calls no tool unknown before the offers are read', () => {
  expect(toolProblem(['test-gone'], undefined)).toBeNull();
  expect(toolProblem(['test-gone'], [])).toContain('test-gone');
  expect(toolName('test-jdk21', undefined)).toBe('test-jdk21');
  expect(toolName('test-jdk21', TEST_TOOLS)).toBe('TEST JDK 21');
});

it('keeps a second tool of a kind out, and never the one that is picked', () => {
  const [jdk21, jdk25] = TEST_TOOLS;
  expect(takenBy(jdk25, ['test-jdk21'], TEST_TOOLS)).toBe(jdk21);
  expect(takenBy(jdk21, ['test-jdk21'], TEST_TOOLS)).toBeUndefined();
});

it('moves a check with its tools and its key', () => {
  const checks = entriesOf(['TEST-a', 'TEST-b'], [['test-jdk21'], []]);
  expect(moveCheck(checks, 0, 1)).toEqual([{ key: 1, command: 'TEST-b', tools: [] }, { key: 0, command: 'TEST-a', tools: ['test-jdk21'] }]);
});

it('reads a setup with no tools, gives a new check a key of its own, and finds an empty command', () => {
  const { checks, key } = withNewCheck(entriesOf(['TEST-a', '  '], undefined));
  expect(checks.map(check => check.tools)).toEqual([[], [], []]);
  expect(key).toBe(2);
  expect(emptyChecks(checks)).toEqual([2, 3]);
  expect(withNewCheck([]).key).toBe(0);
});

it('puts each refusal of the server into words, and leaves one that it does not know', () => {
  expect(refusedTools('2:tool_unknown:test-gone')).toBe('Check 2 of the build setup uses the tool test-gone, which this version does not have. Remove it from the check.');
  expect(refusedTools('1:tool_kind_twice:NODE')).toBe('Check 1 of the build setup has more than one Node. Keep one.');
  expect(refusedTools('1:tool_needs:test-yarn:NODE')).toBe('Check 1 of the build setup: test-yarn needs Node. Add Node to this check.');
  expect(refusedTools('1:TEST-new-rule')).toBeNull();
});
