// A replay's repository: only the reviewed head, its pinned base and their ancestry. No remote, no other branch,
// no later commit, so the agent cannot read the fix that came after the head or the evaluation set.
import { execFileSync } from 'node:child_process';
import { rmSync } from 'node:fs';
import { join } from 'node:path';

function git(args) {
  execFileSync('git', args, { stdio: ['ignore', 'ignore', 'pipe'] });
}

/**
 * Builds `dir` from `source` (a full clone kept out of the agent's way) holding `head` checked out and `base` as
 * refs/spire-base/<baseName>.
 */
export function restrictedCheckout({ source, head, base, baseName, dir }) {
  // A local fetch by commit id needs the source to serve objects it does not advertise.
  git(['-C', source, 'config', 'uploadpack.allowAnySHA1InWant', 'true']);
  git(['init', '--quiet', dir]);
  git(['-C', dir, 'fetch', '--quiet', '--no-tags', '--no-write-fetch-head', source, head, base]);
  git(['-C', dir, 'update-ref', `refs/spire-base/${baseName}`, base]);
  git(['-C', dir, 'checkout', '--quiet', '--detach', head]);
  rmSync(join(dir, '.git', 'FETCH_HEAD'), { force: true });
}
