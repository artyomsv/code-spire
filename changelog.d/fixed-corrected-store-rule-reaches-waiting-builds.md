---
headline: A corrected network rule for the build store now reaches the builds that already wait
refs: artyomsv/code-spire#676
---
- On Kubernetes, a delivery that could not read its build store kept the network policy of its first try. After the
  chart's rule for the store was corrected, that delivery still could not reach the store. Each try now gets the rule
  that the run worker has at that moment.
