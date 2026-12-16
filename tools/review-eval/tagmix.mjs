// One tag is one reviewer at one reasoning effort: score.mjs pools a tag's answers by pull request and run number, so
// a tag that holds API replays at two efforts, or API replays beside harness answers, would score as one. Two workflow
// runs under one tag each write their own artifact and never see each other's files, so only the scorer, reading the
// downloaded files together, can refuse the mix.

/** What produced an answer file: a harness answer, an API replay at one effort, or neither. */
export function originOf(answer) {
  const replay = answer?.replay;
  if (replay === undefined || replay === null) return 'harness answer (no replay block)';
  if (replay.path !== 'api') return 'unknown origin (a replay block without path "api")';
  if (!Object.hasOwn(replay, 'reasoningEffort')) return 'API replay, reasoning effort unrecorded';
  return `API replay, reasoning effort ${replay.reasoningEffort ?? 'none'}`;
}

/** Null when every answer has one origin; otherwise why the tag may not be scored, naming each origin's files. */
export function mixedTag(tag, answers) {
  const groups = new Map();
  for (const { file, answer } of answers) {
    const origin = originOf(answer);
    groups.set(origin, [...(groups.get(origin) ?? []), file]);
  }
  if (groups.size < 2) return null;
  const listed = [...groups].map(([origin, files]) => `${origin}: ${files.join(', ')}`);
  return `runs/${tag} mixes answers a score may not pool, so it is not scored. ${listed.join('; ')}. `
    + 'Move each origin to its own tag.';
}
