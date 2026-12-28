import { expect, it } from 'vitest';
import { sentences } from './sentences';

it.each([
  ['Use WorkRun.java. Then stop.', ['Use WorkRun.java.', 'Then stop.']],
  ['Call `a. B`. Go.', ['Call `a. B`.', 'Go.']],
  ['Call ``a ` b. C``. Go.', ['Call ``a ` b. C``.', 'Go.']],
  ['See e.g. the docs', ['See e.g. the docs']],
  ['Is it red? `run` it! 3 tries. (Then stop.) Done', ['Is it red?', '`run` it!', '3 tries. (Then stop.)', 'Done']],
  ['An open ` tick. Then more.', ['An open ` tick.', 'Then more.']],
  ['Use a name, e.g. `WorkRun`, i.e. Java. Then stop.', ['Use a name, e.g. `WorkRun`, i.e. Java.', 'Then stop.']],
  ['Match `a  b`   exactly.  Then stop.', ['Match `a  b` exactly.', 'Then stop.']],
  ['  ', []],
])('cuts %j', (text, parts) => expect(sentences(text)).toEqual(parts));

it('loses no word', () => {
  const text = 'TEST one.\n  Two `x. Y` three!  Four? 5 six. seven\tEight.';
  expect(sentences(text).join(' ')).toBe(text.replace(/\s+/g, ' '));
});
