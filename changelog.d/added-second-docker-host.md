---
headline: Run builds on a second Docker host
refs: artyomsv/code-spire#680
---
- A second machine with Docker can run its own run worker and share the work with the first one. deploy/README.md, "A second Docker host", has each step, and also the way back. This was tried with two Docker hosts on one PC, not with two machines, and not with WireGuard or systemd.
- `deploy/compose.worker.yml` starts the run worker of the second host. `deploy/compose.shared.yml` opens the broker and the database of the first host to it, on one private address that you must name in `SPIRE_SHARED_ADDRESS`. A public address, `0.0.0.0` or another address than the one in `deploy/.env` is refused before a port opens. Make the firewall rules of the guide first: without them the containers of the runs reach the broker.
- An installation with one host opens no new port.
- If you already have two hosts, the order of the update counts: docs/HISTORY.md, "Upgrading from v0.6.1".
