# Recorded registry answers

Real answers from `ghcr.io`, recorded with `curl` on 2026-11-28 for the public image
`ghcr.io/artyomsv/spire-publisher:0.1.8`. They are the fixtures of `RegistryImageReaderTest`.

| File | What it is |
|---|---|
| `challenge.txt` | the `WWW-Authenticate` header of the 401 on the manifest request |
| `token.json` | the token reply; the token value is replaced by `TEST-token` (the real one was anonymous and short-lived) |
| `index.json` | the image index of the tag (amd64, arm64 and two attestation manifests) |
| `index.digest` | its `Docker-Content-Digest` header |
| `amd64-manifest.json` | the linux/amd64 manifest the index lists |
| `amd64.digest` | its digest (the index entry; the same value the registry sends as header) |
| `amd64-config.json` | the config blob of that manifest, with its `org.opencontainers.image.*` labels |

The test serves them from a local `HttpServer`, so the realm in the challenge is rewritten to that server.
No credential is recorded here.
