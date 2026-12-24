---
headline: A delivery on Docker survives a prune of images and always reports its end
refs: artyomsv/code-spire#677
---
- When the publisher image was no longer on the host, its pull could take longer than the delivery's permit lives, and the item stopped. The run worker
  now pulls the image first, and the delivery goes on after it.
- When every container and network of a build was removed during its delivery, nobody reported the end. It is now reported as unknown, and nothing is
  published a second time.
- Before it sends a build to the bucket, the run worker removes an old upload container only when that container belongs to the same build.
