---
headline: Settings can hold an S3-compatible store for finished builds, with a Test button
refs: artyomsv/code-spire#673
---
- Settings → General has a new card, "Build storage": Disk, which stays the default, or S3. The setting is only saved and
  tested for now. Every build is still kept on disk, and a later release starts to use the bucket.
- Test writes, reads and deletes one small file and says in words what is wrong, for example that the key may not list the
  bucket.
- The keys are entered in the app only. They are stored encrypted and never shown again. For another address, bucket or
  path-style choice you enter them again.
- `deploy/README.md`, "Build storage", names the rights that the key needs.
- Upgrading: there is nothing to set.
