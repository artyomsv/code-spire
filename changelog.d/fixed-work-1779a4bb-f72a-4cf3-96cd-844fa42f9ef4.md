---
headline: A specification or a plan tries again after a short fault
refs: artyomsv/code-spire#829
---
- When a run that writes a specification or a plan ends with a fault that can go away, it starts again after one minute, and once more
  after five minutes. It holds no slot while it waits. Each try can cost money, within the limits of the item. Running out of memory is
  not tried again.
- On Kubernetes a short fault of the image registry no longer ends a run: the app asks up to two times more.
- When an image cannot be read, the run page says what kind of fault it was. It says "missing" only when the registry said so.
- The work item page links each run of the specification and the plan, with its result, the tries used and the time of the next one.
- An item that already waits after such a fault does not start again by itself.
