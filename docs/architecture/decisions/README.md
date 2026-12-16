# Architecture decisions

These records extract decisions from the approved design and later implementation plan. Recorded dates identify this documentation effort; source documents carry the original provenance. “Accepted” describes the design status, not a claim that every target feature is complete.

- [0001 — Two authoring tiers](0001-two-authoring-tiers.md)
- [0002 — A purpose-built scenario engine](0002-purpose-built-engine.md)
- [0003 — Keep runtime wiring outside the engine](0003-engine-runtime-independence.md)
- [0004 — Assertion retries and registered cleanup](0004-assertion-retries-and-cleanup.md)
- [0005 — Structured results before renderers](0005-structured-results.md)
- [0006 — Restricted expressions for computed values](0006-restricted-expressions.md)
- [0007 — An end-user runner, then a local web workbench](0007-end-user-runner-and-local-workbench.md)
- [0008 — Registered commands, approved on each machine](0008-registered-commands-and-machine-approval.md)
- [0009 — Registered commands on remote hosts, over SSH](0009-registered-commands-on-remote-hosts.md)
- [0010 — Test groups: one file may hold several tests, expanded when it is read](0010-test-groups-expand-at-load.md)
- [0011 — User functions: a shared JavaScript library, approved on each machine](0011-user-functions.md)

When a decision changes, add a new record and mark the previous one superseded, linking both. Include context, decision, recorded alternatives, consequences and source evidence.
