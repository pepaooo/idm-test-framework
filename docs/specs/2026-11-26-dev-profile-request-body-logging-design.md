# Dev profile logging no longer prints REST request bodies (ITF-29)

Small change. Ticket: ITF-29.

## Why

`idm-test-scenarios/src/test/resources/application-dev.yml` sets `org.springframework.web.client`
to DEBUG. In Spring Framework 7.0.9, `DefaultRestClient.logBody` writes the whole request body at
DEBUG (`Writing [<body>] as "<type>" with <converter>`), with no truncation. Spring Security
fetches OAuth2 client-credentials tokens through `RestClient`, so a registration switched to
`client_secret_post` would put `client_secret=[<secret>]` in the dev logs. That breaks the rule
that no secret appears in any log.

Nothing leaks today: the registrations use the default `client_secret_basic`, which sends the
secret in a header, and that header is not logged.

## Goals

- No committed profile of `idm-test-scenarios` (default, `dev`, `test`, `prod`) logs REST request
  bodies.
- A test fails if one is turned back on.

## Non-goals

- The `idmtest` runner. A user's `config/*.yml` can raise this logger, but `run.log` and
  `--verbose` output are masked with the `secrets.env` values, so a secret taken from
  `secrets.env` is hidden.
- `idm-connector-rest/src/test/resources/application.yml`, which also sets DEBUG but only ever
  carries the tests' fake secrets.
- Redacting Spring's own log line. Spring has no hook for it.

## Approaches

- **A comment beside the registrations only.** It stops nobody. Rejected.
- **Forcing the level in code.** This would override a developer's deliberate choice. Rejected.
- **Lower the logger in `dev` and pin it with a test.** Chosen by Jose.

## Design

1. In `application-dev.yml`, set `org.springframework.web.client: INFO`. Next to it, add a comment
   saying that DEBUG prints every REST request body, including a `client_secret_post` token
   request's client secret, so it must not be raised in a committed profile.
2. In `ProfileConfigurationTest`, add a test that resolves
   `logging.level.org.springframework.web.client` for `default`, `dev`, `test` and `prod`, and
   expects `INFO` for each. It uses the existing `assertProperties` helper.

Cost: developers using `dev` no longer see request bodies. They can still raise the level
locally for a session, for example with `-Dlogging.level.org.springframework.web.client=DEBUG`.
