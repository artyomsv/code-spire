---
headline: A new installation uses the ports of the guide
refs: artyomsv/code-spire#680
---
- `deploy/.env.example` set the ports of the dashboard and of the bundled Keycloak twice. The second pair, 34800 and 34867, is for the test stack and won. So a plain copy put Keycloak on another port than its address in the same file, and nobody could sign in. The second pair is now switched off. A `deploy/.env` that you have already does not change.
