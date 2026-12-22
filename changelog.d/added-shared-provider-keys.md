---
headline: Enter an API key once for reviews and agent runs, and give it a monthly budget
refs: artyomsv/code-spire#681
---
- **Settings → AI providers** replaces the two pages for models and build keys. Each provider lists its keys. One key can
  pay for reviews and for agent runs, and the app uses the keys of a provider in turn. Old links still work.
- You can replace a key in place. The app tests the new key before it saves it, and the key keeps its history.
- The form shows the address a key goes to. If somebody changes that address while the form is open, the app refuses the
  key and sends it nowhere.
- A key is only sent to the address it was accepted at. If you change the address of a provider, its keys wait until you
  press **Check** on each one, and reviews are refused until then. If you set the old address back, they work at once.
- A key can have a budget in USD and a reset day. The app stops using the key when it has spent the budget, and starts
  again on the reset day or when you raise the budget. A review with no other key is then refused, with the date. The
  last call or run can go over the budget, and the app does not see what the key spends elsewhere.
- Each subscription seat shows how much of its limit is used and when the limit starts again.
- **Before you upgrade:** back up the database and its encryption keyset, because you cannot go back without the backup. Stop
  every orchestrator, start the new one, then update the review workers and the run workers. If the log names a key that
  could not be read, enter that key again. If it names one key stored twice, each copy has a budget of its own: split it, or remove one copy.
- Your keys are shared at once: a review key can now pay for builds, and a build key for reviews. A build key saved with an
  address other than the vendor's own no longer pays for builds.
- A provider's keys are used in turn. Switch off a key whose account has no credit left: it stays available, and each review
  that gets it fails.
- Spending from API reviews before the upgrade is not counted for a key, so a first budget can allow too much in that month.
- A script that called `POST /api/harness-credentials` must use `POST /api/llm-providers/{id}/keys`, and send
  the provider's address with the key as `baseUrl`. A script that checks a key must send `baseUrl` and the key's `secretVersion`.
