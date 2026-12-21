---
headline: A plan step that touches a protected path no longer fails the whole work item
refs: artyomsv/code-spire#629
---
- Plan and step prompts now name the repository's protected paths, and the plan decision flags a
  step that names one. Even under `plan: auto` such a plan waits for a person.
- When the push gate refuses a step, the item opens a decision instead of failing: Retry the step
  without the blocked paths, Deliver the accepted steps, or Stop. The decision does not expire.
- Retry is offered only while one build run and one step of the step limit are left for each step
  that remains, and while every step left fits in a build prompt with the current protected paths.
- A supplied task is checked with the protected paths of the policy its registration stores.
- A partial pull request names the refused step, the steps not built, the blocked paths and the
  operator actions. The step list shows the refused step as refused and later steps as omitted.
