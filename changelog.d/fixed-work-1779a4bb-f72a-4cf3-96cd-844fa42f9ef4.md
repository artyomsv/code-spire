---
headline: A specification or a plan tries again after a short fault
refs: artyomsv/code-spire#829
---
- When a run that writes a specification or a plan ends with a fault that can go away, the app tries again by itself: the first time
  after about one minute, the second time after about five minutes. Each phase has two such tries. The item holds no slot while it waits.
  Each try can cost money. There is no try when a limit of the item is reached, when the cost of the run is not known, or when the run
  had too little memory.
- On Kubernetes the app asks the image registry up to two times more after a short fault. It waits two seconds in total at most.
- When an image cannot be read, the run page says what kind of fault it was. It says "missing" only when the registry said so.
- The work item page links each run of the specification and the plan, with its result, the tries used and the time of the next one.
- An item that already waits after such a fault does not start again by itself.
