# Security Notes

AgentRelay executes agent-authored actions and therefore uses a default-deny mindset, but this repository is an engineering MVP rather than a hostile-code sandbox.

## Trust boundaries

- Public API keys map to tenants on the server. A caller cannot select another tenant with a header.
- Worker APIs use a separate shared token and should only be reachable over a private network.
- The database, RabbitMQ and control plane are trusted components. Jobs must not receive their credentials.
- The worker's restricted file workspace protects against basic path traversal; it does not stop malicious native code, kernel exploits or all symlink race conditions.
- The demo calculator evaluates a small AST whitelist, not arbitrary Python.

## Secrets

The values in `.env.example`, `application.yml` and Compose are development credentials only. Do not reuse them in an exposed environment. Do not put real API keys in task payloads, event logs, source control or container images.

## Cancellation and fencing

A fencing token protects control-plane state transitions. It cannot stop an external system from accepting an old request unless that external system also validates the token or an idempotency key. Cancellation cannot roll back a side effect that has already occurred.

## Reporting

For a local learning deployment, use a disposable environment. Do not run resource-exhaustion or sandbox-escape tests on a work or production host. Security issues can be reported privately to the repository owner rather than included in public issues with real secrets or sensitive payloads.
