---
headline: Settings can hold an S3-compatible store for finished builds, with a Test button
refs: artyomsv/code-spire#673
---
- Settings → General has a new card, "Build storage": Disk, which stays the default, or S3. **The setting is only saved and
  tested for now. Every build still stays on disk, also with S3 selected.** A later release starts to use the bucket.
- Test writes, reads and deletes one small file and says in words what is wrong, for example that the key needs the right to
  list the bucket. `deploy/README.md`, "Build storage", names the rights.
- An administrator enters the keys in the app only. They are stored encrypted, and the app shows no more than the last four
  characters of the access key. For another address, bucket or path-style choice you enter them again.
- Upgrading: there is nothing to set. The order is in `docs/HISTORY.md`, "Upgrading from v0.4.0".
