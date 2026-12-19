---
headline: The chart is ready to run the factory on Kubernetes
---
- With the run worker enabled, the chart now names the agent image by itself: the registry's image at the chart's
  version. Before, a deployment that set none got an image with no version, which Kubernetes runs refuse. An image
  that you set stays.
- The run worker's startup check now looks at storage. On a cluster that has no default storage class it refuses to
  start and says so (`no_storage_class`), instead of failing at the first build. Its log names the class a build's
  disk gets.
- The chart refuses a quota that has no room for one build and its checks.
- deploy/README.md gains "Which storage class", "Slow storage" and "Looking after builds on the cluster", and
  docs/HISTORY.md one upgrade note for the whole feature.
