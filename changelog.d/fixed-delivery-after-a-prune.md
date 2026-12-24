---
headline: A delivery on Docker reports its end also when its build was pruned
refs: artyomsv/code-spire#677
---
- When every container and network of a build was removed during its delivery, nobody reported the end. It is now reported as unknown, and nothing is
  published a second time. A delivery that had not started is ended too, so what is left of its build can be removed later.
- Before it sends a build to the bucket, the run worker removes an old upload container only when that container belongs to the same build.
