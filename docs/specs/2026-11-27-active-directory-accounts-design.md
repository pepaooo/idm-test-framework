# Active Directory accounts in the ldap.* steps: design (ITF-33)

Ticket: ITF-33. Builds on the [multi-directory work](2026-09-28-ldap-directories-design.md)
(named directories, `directory:` on every `ldap.*` step, configurable `objectClass`). Binary
attributes, `objectGUID`/`objectSid` and Windows dates move to ITF-77 (§9).

## 1. Intent

A consultant tests an IdM that talks to Active Directory in one of two directions:

1. **AD is a target.** IdM provisions an account to AD, and the scenario checks it there. The
   scenario knows the account's `sAMAccountName` or `cn`, not always its full DN. It checks
   attributes, group membership (`memberOf`), whether the account is enabled, and that the
   password IdM sent works.
2. **AD is the authoritative source.** The scenario creates a complete AD user, with a password
   and enabled, waits for IdM to pick it up and checks the result in IdM. It then changes the
   account in AD (disable it for a leaver, enable it again, reset its password) and checks that
   IdM reacts.

Today the steps can create a disabled AD user without a password, read and change it by exact DN,
and nothing more. This design covers both directions with the existing `ldap.*` steps.

## 2. Goals, non-goals and anti-goals

**Goals**
- Find an entry by attribute (`find: { sAMAccountName: jdoe }`) instead of `dn:` on
  `ldap.verify`, `ldap.update` and `ldap.delete`. It must match exactly one entry.
- On a directory with `type: active-directory`:
  - `ldap.create` and `ldap.update` take `password:`. It's written to `unicodePwd` the way AD
    requires.
  - `ldap.create` and `ldap.update` take `enabled: true|false`.
  - `ldap.verify` takes `enabled: true|false`.
- `ldap.verify` takes `login:` and proves a password does, or does not, log in as the entry.
  This works on any directory.
- A password never appears in a step message, evidence, a report, the results file, a log or the
  workbench (the ITF-23 rule).
- A password check can't lock the account out (§5.5).
- An optional Samba AD container test proves the behaviour against a real AD implementation.
  Embedded UnboundID tests cover our own logic on every build.
- A ready-made AD check scenario and a guide page let the consultant prove it against their own
  AD by hand (§8).

**Non-goals**
- Binary attributes, `objectGUID`/`objectSid` string forms and Windows FILETIME dates
  (`accountExpires`, `pwdLastSet`, `lastLogonTimestamp`). They go to ITF-77 (§9).
- Paging. Steps never list entries, and `find:` wants exactly one. AD's 1000-entry cap can't bite.
- Group checks from the group's side (`member`). AD returns more than 1500 values in ranges.
  Scenarios check `memberOf` on the user, which already works with `contains:`.
- StartTLS. `ldaps://` stays the only encrypted transport.
- Changing a password as the user (old password plus new). Only the administrator reset is in
  scope, since that is what IdM and a leaver/joiner test do.
- Other `userAccountControl` flags (password never expires, smart card required…) as friendly
  names. They can still be written as the raw number.
- A `type` for eDirectory or OpenLDAP. Directories without `type` behave exactly as today.

**Anti-goals** (failures even if it technically works)
- A password appearing anywhere outside the request to the directory.
- A password sent over plain `ldap://` to an AD directory.
- A scenario that locks out the account it's checking, or a real user's account.
- `enabled:` clearing other `userAccountControl` flags that IdM or AD set.
- `find:` quietly using the first of several matches.
- Any change in behaviour for an eDirectory or OpenLDAP directory that doesn't set `type`.

## 3. Constraints

- The engine stays Spring-free. The LDAP connector keeps using Spring LDAP and JNDI.
- Secrets masking goes by key name (`Secrets.NAMES`). New parameters holding a password are named
  `password` so it applies at any depth.
- The real-environment guards (ITF-31) check settings without connecting.
- The workbench edits directories through `LabSettings`. A new setting appears there, and
  Test connection keeps working.
- Docker is optional. A container test is skipped without Docker, like `ContainerScenarios` and
  the SSH container test. It must run on Apple silicon (arm64) and on amd64.

## 4. Approaches

**How we prove it works**
- **A (chosen):** a Samba AD domain controller in Docker, optional, plus embedded UnboundID
  tests. Samba enforces the behaviour that matters: `unicodePwd` only over LDAPS, a user created
  disabled unless the password arrives in the same request, `userAccountControl` flags, and AD's
  login error codes. UnboundID covers our encoding, flag arithmetic, the one-match rule, the
  lockout limit and masking on every build. Cost: a heavier image and slower startup. It can't
  prove Windows-only behaviour, such as the exact password policy and lockout details.
- **B:** embedded UnboundID only, with AD behaviour faked. Rejected: it only proves the fake
  agrees with our assumptions.
- **C:** the consultant's own AD only. Rejected as the only proof, because it never runs
  automatically. It's kept as the manual check of §8.

**Where the parameters go**
- **Extend `ldap.*` (chosen).** `directory:`, `wait:`, evidence, `as:`, cleanup and the guards
  already work there.
- **New `ad.*` steps.** Rejected: they would copy most of the LDAP steps and split one directory
  across two step families.

## 5. Design

### 5.1 The directory setting

```yaml
idm:
  test:
    directories:
      ad:
        type: active-directory     # new; omitted = plain LDAP, as today
        url: ldaps://dc01.corp.example:636
        base-dn: OU=idmtest,OU=Lab,DC=corp,DC=example
        user-dn: CN=svc-idmtest,OU=Service,DC=corp,DC=example
        password: ${AD_PASSWORD}
```

- `type` accepts `active-directory`. Any other value fails at startup and names the directory and
  the accepted values. The older `idm.test.ldap` block gains it too, for symmetry.
- On an AD directory, referrals are **ignored** instead of followed. Following AD's referrals
  (`DomainDnsZones`, other domains) can stall on names the test machine can't resolve.
- The Global Catalog is a URL (`ldaps://dc01:3269` or `ldap://dc01:3268`). It works for reading
  today and needs only documentation. Writes fail there, as AD decides.

### 5.2 Finding an entry: `find:`

```yaml
- ldap.verify:
    directory: ad
    find: { sAMAccountName: "${user.userId}" }
    expect: { memberOf: { contains: "CN=Finance,OU=Groups,DC=corp,DC=example" } }
    enabled: true
    wait: { timeout: 2m, poll: 5s }
    as: account
```

- `ldap.verify`, `ldap.update` and `ldap.delete` take exactly one of `dn:` or `find:`. Neither or
  both is a final failure before any I/O. `ldap.create` keeps `dn:` only.
- `find:` is a map of one or more attribute names to string values. The entry must have all of
  them (an AND of equality matches). Values are escaped as filter values, so `*`, `(` and `\` are
  literal. An empty map, a blank value, or a non-string value is a final failure.
- The search runs under the directory's base DN, whole subtree, and asks for at most two entries.
  - No match: a normal failure, so `wait:` keeps trying while IdM catches up. Evidence records
    the search as absent.
  - Exactly one: the step continues with that entry's DN, relative to the base DN, as `dn:` would
    be.
  - Two or more: a final failure naming both DNs. The scenario's search is ambiguous, and
    waiting won't fix it.
- `find:` works on every directory, not only AD.
- Messages and evidence show the DN that was found, plus the `find:` that found it. `as:` already
  captures `dn`, so later steps can use `${account.dn}`.
- `ldap.verify` with `exists: false` and `find:` passes when nothing matches. With
  `exists: true` it passes on exactly one match.

### 5.3 Passwords: `password:` on create and update (AD only)

```yaml
- ldap.create:
    directory: ad
    dn: "CN=${user.firstName} ${user.lastName},OU=Joiners"
    password: "${user.password}"
    attributes:
      objectClass: [top, person, organizationalPerson, user]
      sAMAccountName: "${user.userId}"
      userPrincipalName: "${user.userId}@corp.example"
      givenName: "${user.firstName}"
      sn: "${user.lastName}"
```

- `password:` is a step parameter, not an attribute. The step writes it to `unicodePwd` as
  AD requires: the value in double quotes, encoded as UTF-16LE bytes.
- On create, it's sent in the same add request as the other attributes. On update it's a replace,
  the administrator reset, sent in the same modify request as any other `attributes:`.
- It's refused (final failure, before any I/O) when:
  - the directory isn't `type: active-directory` (on other directories, write `userPassword` as
    an attribute, as today);
  - the directory's URL isn't `ldaps://`;
  - it's empty or not a string;
  - `attributes:` also names `unicodePwd` or `userPassword`.
- When AD refuses it (policy: too short, too simple, recently used), the message says the
  directory refused the password and passes on AD's reason code (for example
  `0000052D: password does not meet the policy`), never the value.
- The `random-user` generator gains a `password` key: random each run, 16 characters, with upper
  case, lower case, digits and a symbol, so it meets AD's default complexity policy. It's masked
  wherever it appears, because the key is named `password`. This is where scenarios get passwords
  without writing one in the YAML, which keeps the rule "no passwords in scenario YAML".

### 5.4 Account state: `enabled:` (AD only)

- **On `ldap.update`:** `enabled: false` sets the disabled flag (`0x2`) in `userAccountControl`;
  `enabled: true` clears it. The step reads the current value first and changes only that bit,
  so other flags stay as they are. The read and the write are two requests. A change between
  them by someone else is overwritten for the other flags; that race is documented, not
  prevented.
- **On `ldap.create`:** `enabled: true` writes `userAccountControl: 512` (normal account) in the
  add request, and requires `password:` in the same step, because AD refuses an enabled account
  without one. `enabled: false` writes `514`. When `enabled:` is omitted, the account is enabled
  if `password:` is given and left disabled if not. *My call:* a scenario that gives a password
  means to create an account someone can use.
- **On `ldap.verify`:** `enabled: true|false` compares the disabled bit of the entry's
  `userAccountControl`. It's a check like any `expect:` entry: it's retried under `wait:`, shown
  as a check in the evidence (`enabled: expected false, found true`), and allowed alone or beside
  `expect:`.
- `enabled:` together with `userAccountControl` in `attributes:` or `expect:` is a final failure:
  the step can't honour both.
- A non-boolean `enabled:` is a final failure.

### 5.5 Logging in: `login:` on `ldap.verify`

```yaml
- ldap.verify:
    directory: ad
    find: { sAMAccountName: "${user.userId}" }
    login: { password: "${user.password}" }            # must log in
- ldap.verify:
    directory: ad
    find: { sAMAccountName: "${user.userId}" }
    login: { password: "${old.password}", accepted: false }   # must be refused
```

- `login:` takes `password` (required) and `accepted` (optional, default `true`). It opens a
  separate, unpooled connection to the directory's URL and binds as the entry's full DN with that
  password, then closes it.
- On an AD directory, a URL that isn't `ldaps://` is a final failure. On other directories the
  bind follows the URL, as the service account's bind does today.
- `login:` can stand alone (it counts as the step's assertion) or sit beside `expect:` and
  `enabled:`. `ldap.verify` then needs at least one of `expect:`, `exists:`, `enabled:` or
  `login:`, and `exists:` still excludes the others.
- **Order and lockout.** The login is tried only after every other check in the step has passed
  on that attempt. A wrong password counts toward AD's lockout policy, so a step accepts **at most
  3 wrong-password refusals** in total, across all its `wait:` retries. Only refusals that can
  raise AD's bad-password count are counted: `52e`, and on other directories "invalid
  credentials". A successful login and the reasons AD gives only for a right password (533, 773,
  532, 701) are not counted, so `wait:` can keep polling while IdM enables an account or a reset
  reaches AD. After the third wrong-password refusal the step fails finally and says how many it
  made and why it stopped. *My call:* 3 leaves room under a common policy of 5. The limit is documented, together with how to wait for IdM another
  way first (for example `expect:` on an attribute IdM sets in the same sync).
- **What counts as accepted.** AD returns a reason code with a failed bind. The step reports
  them in words and never as raw codes alone:

| AD code | Meaning | `accepted: true` | `accepted: false` |
|---|---|---|---|
| bind succeeds | right password | passes | fails ("the password logged in") |
| `52e` | wrong password | fails, counts an attempt | passes |
| `533` | account disabled | fails: "the account is disabled" | fails: the password wasn't tested |
| `775` | account locked out | fails finally: "the account is locked out" | fails finally, same reason |
| `773` | must change password at next logon | passes, and the message says so | fails ("the password is right") |
| `532` | password expired | passes, and the message says so | fails ("the password is right") |
| `701` | account expired | fails: "the account has expired" | fails: the password wasn't tested |

  "Fails" is a normal failure that `wait:` retries; "fails finally" stops at once. AD only
  returns 533, 773, 532 and 701 when the password is right, so those never count toward the
  limit. *My call:* 773 and 532 count as accepted, because IdM often sets "must change
  at next logon" on purpose, and the password itself is right. On other directories, any bind
  failure other than "invalid credentials" is reported with the directory's message, minus any
  value.
- The evidence records `login: accepted` or `login: refused (<reason>)` and the attempt number,
  never the password.

### 5.6 Masking

- **By key name, as today:** `password:` on create/update and `login.password` are named
  `password`, so key-name masking replaces them with `***`. That covers the results file, the
  report, the run panel and the failing-step copy.
- **By value (chosen with Jose on 2026-11-27):** a password can travel under any key. For
  example, the scenario sends it to IdM in a REST body field `newValue`, a SQL text or a command
  argument. So every password made or used during a run is masked by its value, wherever it
  appears, as values from `secrets.env` already are. That includes:
  - every value the `random-user` generator puts under `password`;
  - every resolved value written to `password:` or `login.password`.

  **Where it applies:**
  - the step messages, evidence and checks;
  - the results file, the report and the PDF;
  - `run.log`;
  - the workbench's run events and panel;
  - the failing-step copy.

  **How it works:**
  - The engine (Spring-free) keeps a per-run set of secret values, filled when a fixture is
    generated and when one of those parameters is resolved. It applies the set wherever it
    already masks by key.
  - It hands the set to the runner, so `SecretMask` (fixed today when the run starts) also
    masks values added during the run.
  - Values shorter than 4 characters are not masked by value, as `SecretMask.MIN_LENGTH`
    already does for `secrets.env`. A value is replaced with `****`, as `SecretMask` does.
  - A test sends a generated password under a non-secret key (`newValue`) and asserts it is
    masked in every one of these outputs.
- The connector never puts the value, or the encoded `unicodePwd` bytes, in an exception message,
  a log line or `OperationResult.message`. A test sets a known password, makes every path fail
  (refused by policy, wrong URL type, connection drop, bind refused) and asserts the value
  appears in none of the outputs.
- `unicodePwd` joins `userPassword` as an attribute `ldap.verify` refuses to compare and
  `readAttributes` never returns.

### 5.7 Guards and workbench

- **Guards:**
  - An AD directory used by a selected scenario that writes `password:` or checks `login:` must
    have an `ldaps://` URL, or the run is refused before anything starts.
  - An unknown `type` is refused, naming the directory.
  - Nothing connects.
  - To know which directories receive `password:` or `login:`, `ScenarioNeeds` records it per
    directory, as it records which directories are used.
  - *My call:* `idmtest validate` and the workbench's validation stay unaware of directory types.
    `password:` or `enabled:` on a directory without `type` is refused when the step runs, as a
    final failure before any I/O, and by the guard when the directory is named literally.
- **Workbench:** the directory form gains a **Type** choice (*LDAP* or *Active Directory*), saved
  as `type`. Test connection is unchanged: it binds with the service account. The lab templates
  gain an AD directory template with `type: active-directory` and an `ldaps://` URL placeholder.

### 5.8 Documentation

- `writing-scenarios.md`:
  - `find:`, `password:`, `enabled:` and `login:` with examples;
  - the lockout limit;
  - the table of AD reasons;
  - replace "not supported yet (ITF-33)";
  - the `random-user` `password` key.
- `configuration.md`: `type`, the Global Catalog ports, LDAPS required for passwords.
- New guide `docs/guides/active-directory.md`: the manual check of §8.
- `capabilities.md`.

## 6. Testing

- **Embedded (every build):** UnboundID in-memory server with the AD attributes the tests need
  added to its schema (`sAMAccountName`, `userPrincipalName`, `unicodePwd`,
  `userAccountControl`, `memberOf`). These tests prove our side only:
  - `find:` with zero, one and two matches, and escaped values;
  - the exact `unicodePwd` bytes sent;
  - flipping only bit `0x2`;
  - the refusals before any I/O;
  - the attempt limit;
  - the masking test of §5.6.

  UnboundID doesn't behave like AD for passwords or account state, and nothing in these tests
  claims it does. The AD reason table is tested by feeding the connector's mapping the messages
  AD returns.
- **Samba AD container (optional, Docker):** a scenario-level test like the SSH container test,
  skipped without Docker. It covers:
  - creating an enabled user with a password over LDAPS;
  - finding it by `sAMAccountName`;
  - `enabled: true`;
  - logging in;
  - disabling it, then checking `enabled: false` and that login reports "disabled";
  - enabling it and resetting the password, then checking the new password is accepted and a
    password never set is refused (changed during implementation: Samba kept accepting the old
    password after an administrator reset, for its "old password allowed period", so that check
    would fail on a healthy domain);
  - creating with a too-simple password and checking the refusal names the policy without the
    value;
  - `memberOf` after adding the user to a group;
  - deleting it.

  Samba is AD-compatible but not Windows. Lockout counting and policy details can differ, so the
  attempt limit is proven only by the embedded test.
- **Image: `smblds/smblds`, pinned by digest** (chosen with Jose on 2026-11-27).
  - **What it is:** Samba's AD domain controller, cut down to the LDAP service: no Kerberos, DNS
    or SMB. That's all the `ldap.*` steps use.
  - **The checks on 2026-11-27**, digest
    `sha256:7505040ac156d968f58b6ad55633cfc0abbee21521405fc8a66b77999f165492`, Samba 4.23.8,
    arm64:
    - it started in about 6 s without `--privileged` or extra capabilities;
    - over LDAPS on 636 (self-signed certificate) it created an enabled user with `unicodePwd`
      and `userAccountControl: 512` in one add;
    - a simple bind as that user worked;
    - a wrong password was refused with `data 52e`, and a disabled account with `data 533`;
    - a too-short password was refused with `0000052D` and the policy's reason.
  - **Settings:** `REALM`, `DOMAIN` and `ADMINPASS`. The administrator is
    `CN=Administrator,CN=Users,<base>`.
  - **Image facts:**
    - multi-arch, including arm64 and amd64;
    - GPL-3.0;
    - about 57 MB to download;
    - one maintainer, rebuilt daily;
    - only a `latest` tag, which is why it's pinned by digest.
  - **Gaps:** it doesn't document lockout. Its default domain has no lockout threshold, so the
    attempt limit is proven by the embedded test only. The test trusts the container's
    self-signed certificate, which it reads from the container, or uses a test-only trust-all
    context.
  - **Fallback, if the pinned image stops working:** build an equivalent image from a Dockerfile
    in the repository (Alpine's `samba-dc` package), as the SSH container test does.

## 7. Compatibility

- Directories without `type` behave exactly as today: referrals followed, no new parameters
  accepted except `find:` and `login:`, which add behaviour only when used.
- `dn:` stops being unconditionally required on verify, update and delete. The validator's
  required-parameter check becomes "exactly one of `dn` or `find`" for those three steps.
- Scenarios that already create AD users through `objectClass` keep working. They are still
  created disabled without a password, as before.

## 8. The manual AD check

A scenario shipped as `docs/guides/examples/ad-smoke.yaml` and explained in
`docs/guides/active-directory.md`. It's run by hand with `idmtest run` or from the workbench, or
through `RealEnvironmentScenarios` when copied into `scenarios-real/`. It never runs in
`mvn test`.

- **Prepare:**
  - a test OU;
  - a service account with rights delegated on that OU only (create, delete, reset password);
  - LDAPS trusted (`idmtest trust refresh` or a truststore);
  - the domain's lockout threshold known to be above 3.
- **Steps:**
  1. Create `idmtest-<random>` with a generated password, enabled.
  2. Find it by `sAMAccountName`, then check `enabled: true` and `login:`.
  3. Disable it, then check `enabled: false`.
  4. Enable it and reset the password, then check the new password is accepted.
  5. Check that a password never set is refused: not the old one, which AD and Samba can keep
     accepting for up to an hour after a reset.
- **Cleanup:** deletes the account even when a step fails.

The PDF evidence report is the record.

## 9. Follow-up ticket

ITF-77 takes:
- binary attributes in general (`jpegPhoto`, `userCertificate`: base64 in YAML, shown as base64
  or `<N bytes>`);
- the `objectGUID` and `objectSid` string forms;
- Windows FILETIME dates (`accountExpires`, `pwdLastSet`, `lastLogonTimestamp`), shown and
  compared in a readable form.

It uses `type: active-directory` to know which attributes are binary. Today JNDI returns
`objectGUID` and `objectSid` as scrambled text unless the connection declares them binary, so
neither can be captured or compared yet.

## 10. Left to the builder

- Class names and where the AD logic sits inside `idm-connector-ldap`. For example: a
  `DirectoryType`, an `AdPassword` encoder, an `AccountControl` bit helper, a `LoginCheck`.
- How a step counts login attempts across `wait:` retries (per step occurrence in a run).
- The exact message texts, in English and Spanish, within the meanings of §5.
- How the container test provisions its OU and group, and trusts the certificate (§6).
- Where the per-run secret-value set lives and how it reaches `SecretMask` and the SSE events
  (§5.6).
- How the UnboundID schema additions are loaded.
