# Contributing

## Before a pull request

1. Run `mvn verify` in `control-plane/`.
2. Run `pytest` in `worker/` after installing `.[test,telemetry,rabbit]`.
3. Run a deterministic `scripts/e2e_demo.py` scenario for user-facing changes.
4. For concurrency changes, add a failing-before/passing-after test that uses real database transactions where possible.
5. Update `docs/testing.md` with commands actually executed. Do not add invented performance numbers.

## Reliability changes

Preserve task lock ordering, fencing-token validation, database-time lease checks, stable idempotency keys and transactional event/outbox writes. A green unit test with mocks alone is not evidence of crash safety.

## Commits

Use small, focused commits. Do not commit runtime data, virtual environments, real credentials, generated JARs or load-test output containing sensitive task payloads.
