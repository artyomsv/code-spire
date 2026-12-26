---
headline: The dashboard container no longer reads unhealthy while it works
refs: artyomsv/code-spire#680
---
- On a new Docker the dashboard container could read `unhealthy`, although it served the page. Its health check asked an IPv6 address, and the web server listens on IPv4 only. The check now asks the IPv4 address.
