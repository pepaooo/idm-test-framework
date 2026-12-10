# REST login tokens, field encryption and password policies — design (ITF-78)

## Why

Some target applications don't use OAuth. A typical user-management API works like this:

1. `POST /auth-server/login` with `{"username": …, "password": …}` returns `200` with the token in
   the response's `Authorization` header (`Bearer abc123xyz`).
2. Every other operation sends that header.
3. Creating and updating a user takes a `password` field that must be encrypted with AES-256/GCM and
   Base64-encoded, with a key the application's owners hand out separately.
4. The application has its own password policy (the IdM driver keeps it in a driver-set setting).

We need scenarios that check what IdM provisioned into such an application (read users) **and**
scenarios that create and update its users (the application as a source, or setting up state).
Today neither works without writing the application's password into the YAML: a scenario can't read
secrets, and `use-oauth` (Spring Security client credentials) can't drive a custom login endpoint.

Success: a scenario names only the target, the fixture and the key name; credentials, the token, the
AES key and every generated password stay out of the scenario, the reports, `run.log` and the
workbench, and the same three mechanisms work for any API that behaves this way.

**Naming rule:** everything in the repository (code, tests, docs, examples) uses generic names —
`usermgmt`, `api.example.com` — never a customer's application, host or setting names.

## Goals

1. **Login authentication on a REST target**, a third kind beside basic and OAuth2.
2. **`encrypt(keyName, text)`**, a function every `js:{ … }` expression can call.
3. **Password generation with rules**, set in the fixture or as a named policy in the settings.

## Non-goals

- Decrypting, other ciphers, other key formats than Base64.
- Tokens in cookies, OAuth flows other than client credentials, refresh tokens.
- Login steps in scenarios, or scenarios reading secrets.
- Proactive token expiry handling (a JWT's `exp`): a `401` triggers the re-login.
- Checking a generated password against the target's policy over the network.
- Editing named password policies in the workbench (they are written in the profile file).

## Anti-goals

- A secret (login password, token, AES key, plain or encrypted generated password) in any
  response, event, log, report, results file or DOM. This binds every part below.
- A request sent with half-configured credentials.
- The engine depending on Spring.
- Hammering a login endpoint or locking out the service account: see the 401 rules below.

## Approaches

**Login.** (A, picked) a `login:` block on the REST target, used by every `rest.*` and `http.*` step;
(B) login steps in each scenario plus a way to read secrets: rejected, every scenario repeats the
login and passwords would enter scenarios.

**Encryption.** (A, picked) an `encrypt('<key>', value)` expression function with keys in the
settings, usable in any step; (B) a target setting that encrypts named JSON fields automatically:
rejected, hidden from the scenario and JSON-only.

**Password rules.** Both picked: (A) rules inline in the fixture, (B) a named policy in the settings
that the fixture refers to.

## 1. Login authentication

### Settings

```yaml
idm:
  test:
    rest:
      usermgmt:
        base-url: https://api.example.com/api
        login:
          path: /auth-server/login        # appended to base-url; required
          username: ${USERMGMT_USER}      # required
          password: ${USERMGMT_PASSWORD}  # required, from secrets.env
          username-field: username        # JSON field names in the login body; these defaults
          password-field: password
          token-from: header:Authorization   # default; or body:<dot.path>, e.g. body:data.accessToken
          token-prefix: Bearer            # added (with a space) when the token doesn't start with it
          relogin-on: [401]               # default; the statuses that mean "the token expired", e.g. [401, 403]
```

- The login request is `POST <base-url><path>`, `Content-Type: application/json`,
  `Accept: application/json`, body `{"<username-field>": "<username>", "<password-field>": "<password>"}`.
- **Token from a header:** the first value of that header (case-insensitive name). **From the body:**
  the JSON response, followed down a dot path of object keys; the value must be a non-empty string.
- **Header sent:** `Authorization: <token-prefix> <token>`, unless the token already starts with
  `<token-prefix> ` (case-insensitive) — a header that already says `Bearer …` is sent as-is.
  `token-prefix: ""` sends the token bare.
- `login` together with `use-oauth: true` or with `username`/`password` on the target is a
  configuration error. A `login` block missing `path`, `username` or `password`, or with a
  `token-from` that is neither `header:<name>` nor `body:<path>`, is a configuration error. These
  fail the step before anything is sent, like today's half-configured basic credentials.

### Behaviour

- **When:** at the first request to the target in a run (not at startup, so a run that never
  touches the target never logs in).
- **Cache:** one token per target, kept for the lifetime of the authenticator (one run). Concurrent
  first requests log in once; when several requests get a `401` together, only the one whose token
  is still the cached one drops it, so they share one re-login.
- **Expiry = a token that worked stops working.** `relogin-on` lists the statuses that may mean an
  expired token (default `[401]`; some applications answer `403`). A token is **proven** once any
  request with it got a status not in `relogin-on`.
- **A `relogin-on` status on a proven token:** the token is dropped, the framework logs in once more
  and repeats the request once. Whatever the repeat gets is what the step sees, judged by the rules
  below for an unproven token.
- **A `relogin-on` status on an unproven token** (it never worked):
  - `401` is final: the step fails with `AUTHENTICATION_ERROR` ("the target accepted the login but
    refused its token"), which ends a `wait:`. The target is then **marked refused for the rest of
    the run**: later steps on it fail at once with the same reason, without logging in again. This
    caps failed logins per target per run at two, so a wrong account never reaches a lockout
    threshold.
  - Any other status (e.g. `403`) is handed to the step as an ordinary status, with no login: it may
    be a real rights denial, and `rest.verify` keeps waiting for the rights to propagate, without
    logging in on every poll.
- A status not in `relogin-on` never triggers a login; `403` by default is about rights, as today.
- **Login failures:** a 4xx login answer is `AUTHENTICATION_ERROR`, final, and also marks the
  target refused for the run. A 5xx, timeout or unreachable server is `SERVER_ERROR` / `TIMEOUT` /
  `NETWORK_ERROR` (retried under `wait:`, the next attempt logs in again), as
  `RestAuthenticator.tokenFailureType` does for OAuth. A 2xx without the token where `token-from`
  says is `AUTHENTICATION_ERROR` naming the header or path, never the body. Messages name the
  target, the login path and the status; never the body, header values, username, or password.
- **A step's own `Authorization` header** still replaces the target's authentication (no login).
- Timeouts: the target's `connect-timeout` / `read-timeout` apply to the login request too.
- **Evidence:** the step records only the exchange whose response it acts on (after a re-login,
  the repeated request). The login exchange and a dropped `401` record nothing; the step message
  says "logged in again after a 401" when that happened.

### Where it lives

`RestAuthenticator` gains the login kind (same class, same `Authorization`/`OperationResult`
contract), using the JDK HTTP client the connector already uses — no Spring Security, since this
isn't OAuth. The steps already get the header through one shared path (`RestAuthorization.apply`);
the re-login sits on that shared path, below evidence recording.

### Masking

- The login password joins the run's `SecretValues` (masked by value everywhere), as does every
  token obtained, from the moment it is received (the engine side adds it when it applies the
  header; the connector can't see the engine).
- Evidence shows the `Authorization` header masked, as today.
- Anything that prints settings must not show `login.password`.

### Runner and workbench

- **Pre-run guards** (`RealEnvironmentGuards`): a target used by the scenarios with a `login`
  block must have `path`, `username`, `password` set and not left as placeholders, just as basic
  credentials are checked today.
- **Lab panel** (`SystemForm` / `fieldTemplates.ts`): a REST target gets an authentication choice
  (none / basic / OAuth2 / login). Choosing *login* shows `login.path`, `login.username`,
  `login.password` (a secret field, saved to `secrets.env` like other passwords) and the four
  optional fields (`relogin-on` included) with their defaults shown. **Test connection** performs the login and reports
  only success, the status, or the problem — never the token.

## 2. `encrypt(keyName, text)`

### Settings

```yaml
idm:
  test:
    encryption:
      usermgmt:
        key: ${USERMGMT_AES_KEY}   # Base64 of 16, 24 or 32 bytes; from secrets.env
        nonce-length: 12           # bytes; default 12
        tag-length: 128            # bits; default 128 (one of 96, 104, 112, 120, 128)
```

### Behaviour

- `AES/GCM/NoPadding` (JDK provider), a fresh `SecureRandom` nonce per call, no additional
  authenticated data, text encoded as UTF-8. The key is **Base64-decoded**; its length picks
  AES-128/192/256.
- Returns `Base64(nonce ‖ ciphertext ‖ tag)`, standard Base64 with padding. This matches the
  reference IdM integration script the user supplied: it Base64-decodes the key, uses a 12-byte
  `SecureRandom` nonce and a 128-bit tag, no AAD, and writes nonce then `doFinal`'s output
  (ciphertext with the tag appended).
- Callable from every `js:{ … }`: `password: "js:{ encrypt('usermgmt', user.password) }"`. Defined
  as a Java function object in the expression scope like `containsAll`, never exposing a Java class.
- The name `encrypt` is reserved like the list helpers.
- **Errors** (the expression fails, the step fails with this message, never the text or key):
  unknown key name (listing the configured names), a key that isn't Base64 or isn't 16/24/32 bytes,
  a text that is `null`/`undefined`, wrong number of arguments.
- **Masking:** the key is never in any message. The **input** and the **result** of every call are
  added to the run's `SecretValues`, so the ciphertext is masked by value like a password wherever
  it appears (it is password-equivalent for whoever has the key).
- Validation: a scenario calling `encrypt('<name>', …)` with a literal name that isn't configured
  is reported before the run (pre-run guard), like an unknown REST target.
- The engine stays Spring-free: the runner/wiring builds the key set from the settings and hands
  it to the engine (as `EngineFactory` does for other collaborators).

### Workbench

The lab panel gets an **Encryption keys** section: name, key (secret, to `secrets.env`), and the two
optional lengths. The key is never sent back to the browser.

## 3. Password rules

### Properties

| Property | Meaning | Default |
|---|---|---|
| `length` | total characters | 16 |
| `upper`, `lower`, `digits` | minimum of each kind; `0` means that kind may still appear but isn't required | 1 each |
| `symbols` | minimum number of symbols; `0` means **no symbols at all** | 1 |
| `symbolSet` | the symbols allowed | `!#$%&*@^` |
| `policy` | fixture only: a named policy from the settings; the other properties given beside it override it | — |

No properties at all = today's password, unchanged.

### Where they are written

```yaml
# B — named, in the settings (the profile file; not edited in the workbench)
idm:
  test:
    password-policies:
      usermgmt: { length: 12, symbolSet: "@#$" }
```

```yaml
fixtures:
  user:
    generate: random-user
    password: { policy: usermgmt }                        # B
  other:
    generate: random-user
    password: { length: 12, symbols: 2, symbolSet: "@#" } # A
  third:
    generate: random-user
    password: { policy: usermgmt, length: 14 }            # B with an override
```

- `password:` is a new optional key of a fixture, only with `generate: random-user`.
- It produces the fixture's `password` key; `values.password` still overrides it, as today.

### Validation (at load time for inline rules, before the run for named policies)

- `length` 4–128; each minimum ≥ 0; `upper + lower + digits + symbols ≤ length`; `symbolSet`
  non-empty when `symbols ≥ 1`, printable ASCII, no letters, digits or spaces.
- All minimums `0` and `symbols: 0` still generate from letters and digits.
- Unknown property, unknown policy name, non-integer numbers: rejected with the fixture's name.

### Generation

Reuse `TestDataGenerator`'s approach: the required characters first, then fill from every allowed
class, shuffle with `SecureRandom`. Every generated password, whatever its rules, joins
`SecretValues` (`MIN_LENGTH` 4 still applies, so length 4 is the minimum).

## Constraints

- Java 25, Spring Boot 4.1.1, Jackson 3; engine Spring-free; JDK crypto only (no new dependency).
- No secret in any response, event, log, report, results file or DOM.
- No customer application, host or setting name anywhere in the repository.
- Integration tests against real HTTP (WireMock/embedded server), never mocks of our own code.
- Docs to update: `configuration.md` (login, encryption, password-policies), `writing-scenarios.md`
  (`encrypt`, fixture `password:`), `capabilities.md`, `CLAUDE.md` connector line, a short generic
  example in `docs/guides/`.

## Left to the builder

- The exact class split (a login-token helper beside `RestAuthenticator`, a `PasswordRules` record,
  an encryption key set) and how the keys reach the expression evaluator through `EngineFactory`.
- How the nested `login.*` keys are named in `secrets.env`.
- Message wording and their `_es` translations.
- Test layout, including a GCM round-trip test that decrypts with the same key to prove the layout.
