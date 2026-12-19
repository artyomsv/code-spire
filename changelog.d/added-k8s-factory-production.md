---
headline: The chart is ready to run the factory on Kubernetes
---
- With the run worker enabled, the chart now names the agent image by itself: the registry's image at the chart's
  version. Before, a deployment that set none got an image with no version, which Kubernetes runs refuse. An image
  that you set stays.
- The run worker's startup check now looks at storage. Its log names the storage class a build's disk gets. On a
  cluster that has no default storage class it logs a warning: reviews still run there, but `/fix` and builds find no
  disk.
- The chart refuses a quota that has no room for one build and its checks, unless the build lane is off.
- A build's checks now run on network and block storage (Longhorn, a cloud's block storage). Before, the check step
  stopped with "could not check" there, because a new disk of that kind is not empty.
- deploy/README.md gains "Which storage class", "Slow storage" and "Looking after builds on the cluster", and
  docs/HISTORY.md one upgrade note for the whole feature.
