# Testing an API that logs in for a token

Some APIs are not OAuth2. You send a username and password to a login endpoint, the answer carries
a token (often in its `Authorization` header), and every later request sends that token. Such APIs
often also want new passwords sent **encrypted**, and accept only passwords that meet their own
rules. This guide sets up all three for a user-management API called `usermgmt` at
`https://api.example.com/api`, and runs the shipped example
[`examples/usermgmt-login.yaml`](examples/usermgmt-login.yaml): create a user, read it back,
delete it.

## 1. The target logs in

In the profile file (`config/application-<profile>.yml`):

```yaml
idm:
  test:
    rest:
      usermgmt:
        base-url: https://api.example.com/api
        login:
          path: /auth-server/login
          username: ${USERMGMT_USER}
          password: ${USERMGMT_PASSWORD}
          relogin-on: [401, 403]   # this API answers 403 when the token expires
```

and in `secrets.env`:

```
USERMGMT_USER=svc-idm-tests
USERMGMT_PASSWORD=…
```

The first request to `usermgmt` posts `{"username": "…", "password": "…"}` to
`/auth-server/login`, takes the token from the response's `Authorization` header, and sends
`Authorization: Bearer <token>` from then on. If the API puts the token in the body instead, say
`{"data": {"accessToken": "…"}}`, set `token-from: body:data.accessToken`. Field names other than
`username`/`password` go in `username-field` and `password-field`. All settings:
[REST API configuration](../reference/configuration.md#rest-api-configuration).

**When the token expires.** Many APIs answer `401`; this one answers `403`, which is also what it
says when the account simply lacks a right. So the runner only renews a token it has seen work:
after a request with the token got an ordinary answer, a `relogin-on` status means "expired", and
the step logs in again and repeats the request once. Its message ends `(logged in again after a
403)`. A `401` on a token that never worked means the credentials are wrong: that target is
refused for the rest of the run, so a wrong password is never retried until the account locks.

In the workbench, pick **Authentication → Login endpoint** on the REST target's form and fill in
the same settings; **Test connection** logs in and reports "Connected · logged in" without showing
the token.

## 2. The encryption key

The API wants the password field as `Base64(nonce ‖ ciphertext ‖ tag)` from AES/GCM with a 12-byte
nonce and a 128-bit tag, the format most Java and JavaScript snippets using `GCMParameterSpec`
produce. Ask its owners for the key, as Base64, and add it:

```yaml
idm:
  test:
    encryption:
      usermgmt:
        key: ${USERMGMT_AES_KEY}
```

```
USERMGMT_AES_KEY=…Base64 of 32 bytes…
```

In a scenario, `js:{ encrypt('usermgmt', user.password) }` gives the encrypted text. In the
workbench, **+ add → Encryption key** named `usermgmt` does the same, and **Test connection**
checks the key without contacting anything. Other nonce or tag sizes:
[encryption keys](../reference/configuration.md#encryption-keys).

## 3. Passwords the API accepts

`generate: random-user` makes a 16-character password with every kind of character. If the API
wants, say, 12 characters with only `@`, `#` or `$` as symbols, name its rules once:

```yaml
idm:
  test:
    password-policies:
      usermgmt: { length: 12, symbolSet: "@#$" }
```

and use them in the fixture: `password: { policy: usermgmt }`. Rules can also be written inline in
the fixture: [fixtures](../reference/writing-scenarios.md#3-fixtures).

## 4. The scenario

```yaml
fixtures:
  user:
    generate: random-user
    password: { policy: usermgmt }
steps:
  - rest.request:
      target: usermgmt
      method: POST
      path: /v1/users
      body:
        username: "${user.userId}"
        password: "js:{ encrypt('usermgmt', user.password) }"
```

The full file is [`examples/usermgmt-login.yaml`](examples/usermgmt-login.yaml); copy it into your
workspace's `scenarios/` and change the paths and fields to the API's. Before anything connects, the
runner checks that `usermgmt` has its login settings, that the key `usermgmt` exists and is valid,
and that the policy `usermgmt` exists.

## What never shows

The login password, the token, the generated password, the text given to `encrypt` and its result
are masked by value (`****`) in messages, evidence, the results file, the reports, `run.log` and the
workbench. The key is never in any of them. Keep the login password and the key in `secrets.env`,
never in a scenario.
