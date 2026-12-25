---
headline: /fix is switched on per repository and can be paid with a subscription seat
refs: artyomsv/code-spire#625
---
- Settings → Repositories → Factory has a new step that turns `/fix` on or off for the repository. A fix uses the repository's build
  setup: harness, model, thinking level and payment. On a subscription seat it follows the rules of a build: when every seat rests, the fix
  is refused with the time, and no API key is used in its place.
- With `/fix` on and something missing, for example the build setup or an account, the step and the bell say what it is. When a `/fix` is refused, the review's timeline
  in the dashboard says why; the pull request gets no reply.
- `SPIRE_FACTORY_FIX_HARNESS` and `SPIRE_FACTORY_FIX_MODEL` no longer configure `/fix`. When both are set, the first start after the
  update switches `/fix` on for every repository that exists. The next release does not read them, so remove both when you are
  sure that you stay on this version: each start logs a warning while one of them is set. Do not skip this version when `/fix` was on.
- Upgrading: a repository with no build setup refuses `/fix` until you make one, and one with a build setup now uses its model and payment.
  See docs/HISTORY.md, "Upgrading from v0.5.0".
- A work item that stopped because a person acted on it now says so in words.
