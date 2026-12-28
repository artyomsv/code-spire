---
headline: A review repair can be kept for another push after an internal error of the forge
refs: artyomsv/code-spire#693
---
- When the forge refuses the push of a review repair, the work item and the repair round say so. Before, the round could look as if a person had stopped it.
- When the forge reports an internal error of its rule check, the publisher tries the push up to two more times while its permit is valid. It reads the branch before each try. After a lost connection it only reads the branch and does not push again.
- If the forge still reports this internal error and the branch did not move, the finished repair is kept, also when the run worker starts again. **Stop** releases it. A refusal because of access or a branch rule keeps no repair.
- An administrator can choose **Push again** to deliver a kept repair without a new build. The review mode of the item must be `auto` and the build must still be stored. The factory checks the current permissions, the protected paths and the branch before it pushes.
- **Recheck and resume** can start a new repair on the same commit after a refused push, a lost connection or a permit that no worker took, when it is confirmed that the branch did not move. This is a new build, and it counts as a repair. Earlier rounds and their charges stay visible.
- When a changed policy or a lost build blocks the delivery of a repair, the item now says that the delivery failed. Before, it said that the repair was stopped. In both cases it waits for you.
- New runs describe the errors of a clone, a checkpoint and a push in general words. The run page also hides the message of the forge in most older refused pushes. Other old details can still be shown.
