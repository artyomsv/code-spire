# Trial: stacked check images and a library cache

Task 1 of the tools-of-each-check work (`2026-12-30-verify-tool-blocks-design.md`). The code of the trial is thrown away.
All numbers are measured on one Windows PC with Docker Desktop (Docker 29.8.0, overlay2 store) and a local kind cluster
(kind 0.33.0, node `v1.37.0`), on 2026-12-31 by the clock of the run. Each check had at most 4 CPUs.

## Answer

- **Stacking works** on Docker and in a kind pod under `restricted` pod security, as user 1001.
- **The library cache saves about 30% to 37% of the check's time on a node that has the layers.**
  On kind it is 36.7%. **On Docker it is at the 30% line: 29.5% in the planned series, 33.5% in a second series,
  30.1% for both together.** The test project is one small project, so another one can fall on either side.

## What was made

| Part | Content | Compressed size |
|---|---|---|
| Base: Debian | `debian:trixie-20261218-slim` | 29.9 MB |
| Base: tools | git, curl, unzip, CA certificates, user 1001, `/opt/spire/cache` owned by 1001 | 36.8 MB |
| JDK block | Temurin 21.0.13.1+2, sha256 `bb8a93f9...cf6222e` as the Adoptium API gives it | 209.0 MB |
| Maven block | Apache Maven 3.9.16, sha512 `831a8591...5b6f6` as the Apache download site gives it | 9.4 MB |
| Cache layer | the Maven repository after one `mvn -B test` (204 MB of files) | 176.2 MB |

Image without the cache: 285 MB compressed, 555 MB unpacked. With it: 461 MB and 759 MB.

The base and each block were made with `docker buildx build` and pushed to a local `registry:3`. The stacked image and
the image with the cache layer were made by a node script alone: it mounts the blobs into the target repository, writes a
config (layer `diff_ids`, user, `PATH`, `JAVA_HOME`, `MAVEN_ARGS`) and a manifest. No build ran for them. For Docker the
same script wrote a tar (OCI layout plus `manifest.json`) for `docker load`. The registry got the same bytes.

Time to make an image:

| Step | Time |
|---|---|
| Write the stacked config and manifest (blobs mounted), 10 times | 216 to 346 ms |
| Add the cache layer (hash, unpack to hash, upload 176 MB), 6 times | 6.1 to 7.9 s |
| Docker: write the load tar | 2.8 to 4.5 s |
| Docker: `docker load`, empty store / second time | 33 to 36 s / 14 to 19 s |

## The test

- Project: `spring-projects/spring-petclinic` at `3be767b4d6ebde5e331302c546d31a3e6884737c`. Command: `mvn -B test`.
- Each run: a new container or pod, a fresh clone copied in, then the command. Only the command is in "command time".
- "Start" is from create to the first line of the container's script, seen from the host, so it has the client's overhead.
- One warm-up run for each case was dropped, then five runs. The two cases were run in turn.
- Every run had the same test result: 84 tests, 0 failures, 0 errors, 4 skipped (the MySQL and Postgres integration tests,
  which need Docker). Every run ended with exit code 0.
- Lines with "Downloaded from": 1051 in every run without the cache, 0 in every run with it.

## Times

Median (range), seconds.

| Runtime | Layers | Cache | Command | Start | Pull |
|---|---|---|---|---|---|
| Docker | present | no | 83.3 (79.2-91.9) | 1.0 (0.9-7.9) | - |
| Docker | present | yes | 58.7 (57.4-72.6) | 1.0 (0.8-1.0) | - |
| Docker, second series | present | no | 72.8 (70.3-74.6) | 0.9 (0.9-1.0) | - |
| Docker, second series | present | yes | 48.4 (46.2-50.1) | 1.0 (0.8-1.0) | - |
| Docker | pulled | no | 73.3 (71.2-74.8) | 6.5 (6.1-11.2) | 9.9 (9.5-9.9) |
| Docker | pulled | yes | 49.8 (48.7-51.6) | 8.2 (6.5-13.2) | 19.0 (17.4-21.1) |
| kind | present | no | 77.9 (75.8-84.6) | 0.9 (0.7-18.8) | - |
| kind | present | yes | 49.3 (47.5-52.8) | 0.8 (0.8-0.9) | - |
| kind | pulled | no | 82.2 (77.0-85.0) | 0.9 (0.8-5.0) | 9.2 (6.7-29.5) |
| kind | pulled | yes | 55.9 (50.9-65.3) | 1.0 (0.8-1.1) | 13.9 (9.6-18.0) |

Saved command time, `1 - median(with) / median(without)`:

| Runtime, layers | Saved | Run by run |
|---|---|---|
| Docker, present | 29.5% | 32.0, 37.3, 31.1, 24.5, 9.0 |
| Docker, present, second series | 33.5% | 32.6, 28.8, 35.0, 36.5, 35.0 |
| Docker, present, both series (10 runs each) | 30.1% | |
| Docker, pulled | 32.1% | |
| kind, present | 36.7% | |
| kind, pulled | 32.0% | |

The second Docker series was added after the first gave 29.5%. Nothing was changed between them. The same PC gave medians
about 10 seconds apart at different hours, because it does other work too. A difference of a few percent is noise here.

### Raw command times, seconds, runs 1 to 5

| Runtime, layers, cache | 1 | 2 | 3 | 4 | 5 |
|---|---|---|---|---|---|
| Docker present, no | 86.287 | 91.890 | 83.253 | 79.180 | 79.779 |
| Docker present, yes | 58.706 | 57.573 | 57.370 | 59.812 | 72.638 |
| Docker present second, no | 71.775 | 70.301 | 74.643 | 72.751 | 73.021 |
| Docker present second, yes | 48.355 | 50.077 | 48.546 | 46.166 | 47.474 |
| Docker pulled, no | 72.513 | 74.821 | 71.187 | 73.323 | 73.849 |
| Docker pulled, yes | 51.597 | 49.295 | 49.779 | 49.836 | 48.727 |
| kind present, no | 84.613 | 78.579 | 77.291 | 77.856 | 75.771 |
| kind present, yes | 52.806 | 49.300 | 47.495 | 49.254 | 49.666 |
| kind pulled, no | 82.797 | 79.688 | 84.999 | 82.211 | 77.024 |
| kind pulled, yes | 55.938 | 59.196 | 65.336 | 54.286 | 50.940 |

Raw pull times, milliseconds, runs 1 to 5: Docker without cache 9574, 9915, 9937, 9870, 9484; with cache 19030, 21107,
18512, 19179, 17380. kind without cache 29507, 6694, 11344, 8656, 9168; with cache 9634, 17956, 15429, 13900, 13788.

### Pull time from the internet (computed, not measured)

The measured pulls come from a registry on the same PC. At 100 Mbit/s, transfer alone is about 22.8 s for the image
without the cache and 36.9 s with it. The cache layer is 14.1 s of that. The command saves about 23 to 29 s on a node that pulls, so on a node
with nothing the cache still gains about 9 to 15 s. This adds computed and measured numbers and ignores parallel
downloads and unpacking, so read it as a rough size only.

## What matters for the real build

1. **The cache layer must hold its parent folder.** A tar of `opt/spire/cache/maven` alone turned `/opt/spire/cache`
   into a folder of `root` in the image, so user 1001 could not make a second library folder (npm, Gradle) in it. A tar
   that also has the `opt/spire/cache` entry, owned by 1001, fixed it (checked on Docker). The measured runs used the
   image with the fault; Maven writes only below its own folder, so the times are not affected.
2. **A loaded image has no registry digest on Docker.** After `docker load` into the overlay2 store, "run by digest" is
   the image ID, which is the hash of the config. In kind, and after a `docker pull`, it is the manifest digest.
   The containerd image store of Docker was not tried.
3. **A pull test on kind can pass without pulling.** kind's containerd drops compressed layers after unpack, and frees
   the unpacked layers only some time after the container and the image are gone. The first series of "kind pulled" read
   the pull as 0.4 s for that reason. It was thrown away and run again, with a wait until the layer snapshots were gone.
4. **The first container after a pull starts slowly on Docker:** 6 to 13 s, against about 1 s with the layers present.
5. **A base layer can already be on a host.** On Docker the Debian root layer was used by other images of the host, so
   the "pulled" runs did not pull it (30 MB). On kind all layers were pulled.
6. **`MAVEN_ARGS` works with Maven 3.9.16:** the libraries went to `/opt/spire/cache/maven` and `~/.m2` was not made.
   Maven reads `MAVEN_ARGS` from version 3.9.0 on (<https://maven.apache.org/configure.html>). A repository's `./mvnw`
   with an older Maven would ignore it and not see the cache. `MAVEN_OPTS=-Dmaven.repo.local=...` may cover that; it was
   not tried. The test project's own wrapper names Maven 3.10.2; the trial ran `mvn`, not the wrapper.
7. **Packing can be made the same twice.** `tar --sort=name --mtime=@0 --owner=1001 --group=1001 --numeric-owner` with
   `gzip -n` gave the same bytes after unpack and pack again. Two separate fills of Maven will still differ, because Maven
   writes dates into its own files. The fill of this trial had only plain files and folders.
8. **The JDK is 73% of the image without the cache.** It decides the first pull.

## Not tried

`./mvnw` and `./gradlew`; Gradle, Node, Yarn; arm64; a real remote registry and the registry login; a pull Secret; a cluster
with more than one node or with network policies; the internet setting of checks; a fill on the target branch with a
separate prepare step; memory limits; a second project.
