---
headline: A repository that pins pnpm 11 can be checked with the tool pnpm 12
---
- When `package.json` names a pnpm 11 version, pnpm 12 downloads that version and runs it. The check stopped with
  `libatomic.so.1: cannot open shared object file`. The image of the check now has this library.
- A ticket that is already prepared keeps its old image. Prepare it again to get the new one.
