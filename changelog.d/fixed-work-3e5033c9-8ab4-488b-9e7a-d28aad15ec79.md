---
headline: Review repairs now explain when the forge refused a push
---
- The item and repair round report the refusal without exposing remote messages or suggesting someone stopped the repair.
- A temporary forge refusal can trigger two more attempts to push the same review repair. If the result is uncertain, the publisher checks the branch before writing again.
- If retries end and the branch is still at the reviewed head, the finished repair survives a worker restart while the item waits for input. Stop releases the retained build.
- Administrators can choose **Push again** to deliver a retained repair without another build charge. The factory checks current permissions, protected paths and the branch before writing.
- **Recheck and resume** can start a fresh repair on the same commit after a forge refusal with a confirmed unchanged branch, an unclaimed permit expiry or a push gate refusal. Earlier rounds and their charges remain visible.
- After upgrading from 0.3.6, use **Recheck and resume** on the existing item if a forge refusal left a repair marked as stopped. When the recorded refusal and current branch confirm the repair never landed, you can continue without the old workspace or manual cleanup.
