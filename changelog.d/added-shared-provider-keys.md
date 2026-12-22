---
headline: Enter an API key once for reviews and agent runs, and give it a monthly budget
refs: artyomsv/code-spire#681
---
- **Settings → AI providers** replaces the two pages for models and build keys. Each provider lists its keys. Old links
  still work. One key can pay for reviews and, at the vendor's own address, for agent runs. A review uses the keys of its
  provider in turn, and an agent run uses the keys of its vendor in turn.
- You can replace a key in place. The app tests the new key before it saves it, and the key keeps its history.
- Reviews and agent runs use a key only at the address it was accepted at. If you change the address of a provider, its
  keys wait, and its reviews are refused until a usable key passes **Check** at the new address or you enter a new one.
  **Check** sends the stored key to the new address, so make sure that the address is right first. If you set the old
  address back, the keys still accepted there work at once.
- A key can have a budget in USD and a reset day. The app stops using the key when it has spent the budget, and starts
  again on the reset day or when you raise the budget. A review or run with no other usable key is then refused. Calls
  that already run can go over the budget. The app does not count calls with no known price, or what the key spends
  elsewhere.
- A subscription seat shows the usage and the reset time that its vendor last reported.
- **Before you upgrade:** back up the database and its encryption keyset, because you cannot go back without the backup. Stop
  every orchestrator, start the new one, then update the review workers and the run workers.
- **After the upgrade** read the log of the orchestrator's first start and open Settings → AI providers. Enter a key again
  that could not be read. If the log names a key that is switched off, switch it on to use it. Check or replace a refused
  key. If one key is stored twice, each copy has a budget of its own: split it, or remove one copy.
- Your keys are shared at once: a review key at the vendor's own address can now pay for builds, and a build key for
  reviews. A build key saved with another address no longer pays for builds.
- Switch off a key whose account has no credit left: it stays available, and each review that gets it fails.
- Spending from API reviews before the upgrade is not counted for a key, so a first budget can allow too much in that month.
- Scripts: add a key with `POST /api/llm-providers/{id}/keys` and replace one with `PUT /api/llm-providers/{id}/keys/{keyId}`,
  both with the provider's address as `baseUrl`. Check one with `POST /api/llm-providers/{id}/keys/{keyId}/check`, with
  `baseUrl` and `secretVersion`. The old calls for this no longer work.
