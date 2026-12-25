---
headline: A corrected network rule for the build store now reaches the builds that already wait
refs: artyomsv/code-spire#676
---
- On Kubernetes, a delivery that could not read its build store kept the network policy of its first try. After the
  chart's rule for the store was corrected, that delivery still could not reach the store. A next try that reads the
  store now replaces a policy that differs from the rule of the run worker. When the old policy does not go within 20
  seconds, nothing is published with it, and the delivery is tried again later.
