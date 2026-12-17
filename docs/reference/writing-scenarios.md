# Writing scenarios: the reference

Everything a scenario file can contain, and what each step does. For a gentler introduction, start
with the [authoring guide](../guides/scenario-authoring.md); come back here to look things up.

A test (`ScenarioReferenceTest`) checks this page against the framework: every step type has a
section below, and each parameter table lists exactly the parameters that step accepts. If you add
or rename a step parameter, the build tells you to update this page.

## 1. File anatomy

A scenario is one YAML file, and each file runs as its own test.

```yaml
name: Provision a user to eDirectory          # required; shown in test output and results
description: Create the entry and check it    # optional
fixtures:                                     # optional; named test data
  user:
    generate: random-user
steps:                                        # required; run in order, stop at the first failure
  - ldap.create:
      dn: "cn=${user.userId},ou=users"
      as: createdDn
cleanup:                                      # optional; always runs afterwards
  - ldap.delete:
      dn: "${createdDn}"
```

| Key | Required | Meaning |
|---|---|---|
| `name` | yes | the scenario's name, used in test output and results |
| `description` | no | free text |
| `fixtures` | no | named data the steps can reference (see [Fixtures](#3-fixtures)) |
| `steps` | yes | the ordered list of steps; each entry is a map with one key, the step type, whose value holds its parameters |
| `cleanup` | no | steps that run after `steps`, whether they passed or failed (see [Cleanup](#6-cleanup)) |

- **Each entry in `steps` and `cleanup` is a map with exactly one key**, the step type (or
  `set`). Two keys in one entry, or a bare value, is rejected when the file loads.
- **A file can instead be a group of test cases**: top-level `tests:` in place of `steps:`, with
  shared `fixtures`, `setup` and `cleanup`. See [Test groups](../guides/scenario-authoring.md#test-groups-several-test-cases-in-one-file).
  The rest of this page describes one test, which is also what each test case of a group is.
- **Other top-level keys are ignored, not rejected** in a single-test file. A misspelled `cleanp:` or `fixture:` is
  silently skipped, so check the spelling of the five keys above.

**Where files go** (all under `idm-test-scenarios/src/test/resources/`):

| Folder | Run by | Against |
|---|---|---|
| `scenarios/` | `YamlScenarioTest` (the default build) and `ContainerScenarios` | embedded LDAP, H2 and WireMock, or containers |
| `scenarios-real/` | `RealEnvironmentScenarios` | your real lab, configured by profile and environment variables |

Only `.yaml` files directly in the folder are picked up (not subfolders, not `.yml`), in file-name
order. To run one file or a group, add `-Dscenario=<file or glob>` to the command, for example
`-Dscenario='provisioning-*'`; see [running tests](running-tests.md).

## 2. Values

A parameter's value can be:

- **A literal:** text, a number, `true`/`false`, a list, or a map. YAML types are kept, so
  `status: 200` is a number and `exists: true` is a boolean.
  Only lower-case `true`/`false`, `null` (or an empty value) and plain decimal numbers (such as
  `42`, `-7`, `1.5`, `1.0e3`) are typed. Everything else is text, including `yes`/`no`/`on`/`off`,
  `True`/`NULL`, `~`, `+1`, `.5`, `1_000`, leading zeros and `0x`/`0b`, so `country: NO` and
  `employeeId: 0755` keep exactly what you wrote. Quote any value when in doubt.
- **A reference:** `${path}` inside text, for example `"cn=${user.userId},ou=users"`. The path
  walks names and map keys with dots (`${created.body.id}`). References only look things up: no
  arithmetic, conditions or function calls. Quote any value that starts with `${`.
- **An expression:** a whole value written as `"js:{ … }"`, evaluated as JavaScript:

  ```yaml
  displayName: "js:{ user.firstName + ' ' + user.lastName.toUpperCase() }"
  ```

  - The expression must be the **whole** value. `"prefix js:{ … }"` is invalid.
  - Inside the braces, read names directly (`user.lastName`, not `${user.lastName}`).
  - Expressions compute values only: they can't reach Java classes, files, the network or
    connectors, and each runs in a fresh sandbox.
  - For an object literal, wrap it in parentheses: `"js:{ ({label: user.firstName}) }"`.
  - The result may be text, a number, a boolean, a list or a map. If the result contains
    `undefined` anywhere, the step fails, naming where (`result.dn`, `result[1]`). A misspelled
    property such as `user.userid` reads as `undefined`. Write `null` when you mean "no value".
  - An expression that runs too long, or nests or recurses too deeply, is stopped, and its step fails with
    `expression ran too long…` or `expression nested or recursed too deeply…`.
  - The syntax and the names an expression reads are checked when the file loads.
  - Every expression can call three list functions, `containsAll`, `excludesAll` and
    `sameMembers`; see **Checking lists** under [`http.verify`](#httpverify).
  - Every expression can also call `encrypt('<key>', text)`, which returns `text` encrypted with
    the AES/GCM key `idm.test.encryption.<key>` as Base64, for APIs that want a password sent
    encrypted: `password: "js:{ encrypt('usermgmt', user.password) }"`. The text and the result
    are masked by value wherever they appear. An unknown key name, a `null` or `undefined` text or
    the wrong number of arguments fails the step, never showing the text or the key. See
    [encryption keys](configuration.md#encryption-keys).

**Names come from three places:**

| Source | Binds | Example |
|---|---|---|
| `fixtures` | the fixture's name, before any step runs | `user` |
| `set:` | each listed name, in order; a later entry may use an earlier one | `- set: { surname: "js:{ user.lastName }" }` |
| `as:` on a step | the step's result, when the step succeeds | `as: createdDn` |

- A name exists only **after** the step that binds it; a step can't reference a name bound later.
  Names can't be re-bound.
- `cleanup:` is the exception: its entries see every name bound anywhere in `steps:`. If the step
  that binds a name never ran, the cleanup entry that uses it is skipped (see
  [Cleanup](#6-cleanup)).
- `as:` accepts a plain new name (`createdDn`, `granted_roles`): a letter or underscore, then
  letters, digits or underscores. If a step has nothing to capture and you declare `as:`, the step
  fails. Each step's **Captures** line below says what it binds.
- A fixture, `set:` or `as:` name can't reuse a name already bound (it would shadow it), and can't
  be one of the helper functions' names (`containsAll`, `excludesAll`, `sameMembers`, `encrypt`). Both are
  rejected when the file loads.

`set:` is written as a step:

```yaml
- set:
    surname: "js:{ user.lastName.toUpperCase() }"
    greeting: "Hello ${surname}"
```

Resolved values are written to the results file as resolved, except that a value under a key
that looks secret (`password`, `token`, …; see §9) is written as `***`. A value under a key that
**ends with** one of those words (`password`, `accessToken`, `clientSecret`, `X-Api-Key`; not
`passwordRequired` or `tokenType`), whether in `set:`, a step parameter, a fixture or anything a
step captured with `as:` (the token in `${login.body.access_token}`), and every `random-user`
password, is also masked by value (`****`) wherever else it appears, for example in a REST body
field called `newValue` (values of 4 characters or more; numbers too). Keep passwords
and tokens of your systems in target settings, never in scenario YAML; for test accounts, use the
generated `password`.

**Describing steps.** Any step or cleanup entry may say why it exists with `description:`.
It's text, `${…}` references are resolved, and `js:{ … }` is not allowed. It appears in the
results (`*-results.json`) and in a failing step's message, so a reader who never opens the
YAML still knows what the step was for. On `set:`, `description` is the step's description,
not a name to bind. A description is written to the results as resolved, with no masking by name, so never put
secrets in it. A `${…}` that can't be resolved fails the step; in `cleanup:` the description is recorded
as written instead. Reference a field (for example `${user.userId}`) rather than a whole fixture, which
would print as a map.

```yaml
- roles.grant:
    description: "Grant the Finance roles to ${user.userId}"
    user: "cn=${user.userId},ou=users,o=data"
    roles: [ ... ]
```

## 3. Fixtures

A fixture is a named map of test data.

```yaml
fixtures:
  user:
    generate: random-user        # optional generator
    values:                      # literals; these override generated keys
      department: Finance
  config:
    values:                      # a fixture can be literals only
      region: EMEA
```

- **`random-user`** is the only generator. It produces these keys: `userId`, `firstName`,
  `lastName`, `email`, `department`, `jobTitle`, `phoneNumber`, `employeeId` and `password`. Each run
  generates new values, so scenarios don't collide.
- **`password`** is 16 random characters with upper and lower case letters, a digit and a symbol, so
  it meets Active Directory's default complexity policy. It is masked as `****` wherever it appears,
  under any key: in messages, evidence, the results file, the reports, `run.log` and the workbench.
  Use it instead of writing a password in the scenario.
- **`password:`** (with `generate: random-user` only) generates the password to a system's rules
  instead (ITF-78). Give the rules inline, name a policy from the settings, or both, the inline
  keys overriding the policy's:

  ```yaml
  fixtures:
    user:
      generate: random-user
      password: { policy: usermgmt }                          # idm.test.password-policies.usermgmt
    other:
      generate: random-user
      password: { length: 12, symbols: 2, symbolSet: "@#" }   # inline
  ```

  The keys are `length` (4–128, default 16), the minimums `upper`, `lower`, `digits` and
  `symbols` (default 1 each; 0 leaves a class out of the required characters), `symbolSet`
  (default `!#$%&*@^`; printable, no letters, digits or spaces) and `policy`. The minimums can't
  add up to more than `length`. Inline rules are checked when the file loads; a policy name before
  the run. The generated password is masked like any `random-user` password, and
  `values.password` still overrides it.
- **`values`** are literal: `${…}` and `js:{…}` inside them are not evaluated.
- An unknown generator is rejected when the file loads.

## 4. Step reference

Every step is either an **action** (it changes something, and runs once) or an **assertion** (it
checks something, and accepts [`wait:`](#5-waiting) to retry until it passes). Every step accepts
`as:` and `description:`; assertions also accept `wait:`. The tables below list each step's own
parameters.

**How a step can fail.** A failed action stops the scenario. A failed assertion stops it too,
unless `wait:` is set, in which case it is retried until it passes or the wait times out. Some
failures can't be fixed by waiting (a malformed `expect`, an unknown database or target,
misconfigured or rejected credentials). Those end the wait at once, and the message ends with
`(not retried: waiting cannot change this)`.

### LDAP

LDAP DNs are **relative to the directory's base DN** (`base-dn`). With the base
`dc=test,dc=com`, write `cn=jdoe,ou=users`, not the full DN.

**Several directories.** A lab can configure several directories, for example your eDirectory
and an Active Directory that IdM provisions into, each under `idm.test.directories.<name>`. An
`ldap.*` step works in the directory its `directory:` names, or in the **default directory**
when it names none:

- `idm.test.default-directory`, when set;
- otherwise the only directory, when there is just one;
- otherwise `default`, which is what the older `idm.test.ldap` block configures.

A `directory:` that isn't configured, or a step without one when there is no default, fails
at once without retrying (`ldap.verify: unknown directory 'adx'. Configured directories: [ad,
default]`), and the real-environment runner refuses such a scenario before running anything.
With more than one directory configured, step messages name the directory
(`created cn=jdoe,ou=users in directory 'ad'`).

**Finding an entry.** `ldap.verify`, `ldap.update` and `ldap.delete` take `find:` instead of `dn:`
when the scenario knows an attribute, not the DN, for example the `sAMAccountName` IdM gave the
account. Give exactly one of `dn` and `find`.

```yaml
- ldap.verify:
    directory: ad
    find: { sAMAccountName: "${user.userId}" }
    expect:
      memberOf: { contains: "CN=Finance,OU=Groups,DC=corp,DC=example" }
    wait: { timeout: 2m, poll: 5s }
    as: account          # ${account.dn} is the DN it found, relative to the base DN
```

- `find:` maps attribute names to text values; the entry must have all of them. Values are
  literal: `*`, `(` and `\` match themselves.
- The search covers the whole subtree under the base DN.
- No match is a failure that `wait:` retries, so a check can wait for IdM to create the account.
- Two or more matches fail at once and name two of them: make the search match exactly one.
- With `exists: false`, no match passes; with `exists: true`, exactly one match does.
- Messages and evidence show the DN found and the search (`CN=Jane Doe,OU=Joiners (found by
  sAMAccountName=jdoe)`). A secret-named attribute's value in `find:` shows as `***`.

**Active Directory.** A directory with `type: active-directory` in its settings (see
[configuration](configuration.md#several-directories)) also takes:

- `password:` on `ldap.create` and `ldap.update`, written to `unicodePwd` the way AD needs it;
- `enabled: true|false` on `ldap.create`, `ldap.update` and `ldap.verify`, the "disabled" flag of
  `userAccountControl`;
- `login:` on `ldap.verify`, which logs in as the entry. It works on any directory.

Its referrals are ignored rather than followed. A password needs an `ldaps://` URL. Group
membership is checked on the user: `memberOf: { contains: … }`. A group's own `member` list is
returned in ranges past 1500 members, so don't check membership from the group's side. Binary
attributes (`objectGUID`, `objectSid`, `jpegPhoto`) and Windows dates (`accountExpires`,
`pwdLastSet`) are not readable yet (ITF-77). The [Active Directory guide](../guides/active-directory.md)
has a ready check to run against your own AD.

```yaml
- ldap.verify:
    directory: ad
    dn: "CN=${user.firstName} ${user.lastName},OU=Users"
    expect:
      mail: ${user.email}
    wait: { timeout: 5m, poll: 10s }
```

#### `ldap.create`

**Action.** Creates a directory entry.

| Parameter | Required | Meaning |
|---|---|---|
| `dn` | yes | the entry's DN, relative to the base DN |
| `attributes` | no | a map of attribute name to value; the directory's schema decides which attributes are allowed and which are required |
| `directory` | no | the configured directory to work in (`idm.test.directories.<name>`); without it, the default directory. See **Several directories** under LDAP |
| `password` | no | Active Directory only: the account's password, written to `unicodePwd`. Needs an `ldaps://` URL |
| `enabled` | no | Active Directory only: `true` or `false`. Without it, an account created with a `password` is enabled, and one without stays disabled, as AD makes it |

**Captures:** the DN you gave, as text. Capture it and reference it in `cleanup:` to delete the
entry afterwards.

**Object classes:** without an `objectClass` attribute the entry is created as
`top, person, organizationalPerson, inetOrgPerson`. Give `objectClass` (one value or a list) to
use other classes, for example for an Active Directory user:

```yaml
- ldap.create:
    directory: ad
    dn: "CN=${user.firstName} ${user.lastName},OU=Users"
    attributes:
      objectClass: [top, person, organizationalPerson, user]
      sAMAccountName: ${user.userId}
      givenName: ${user.firstName}
      sn: ${user.lastName}
```

Without `password:`, Active Directory creates such an account disabled and without a password.
To create one IdM can pick up, give it a password; it is then enabled in the same request:

```yaml
- ldap.create:
    directory: ad
    dn: "CN=${user.firstName} ${user.lastName},OU=Joiners"
    password: "${user.password}"
    attributes:
      objectClass: [top, person, organizationalPerson, user]
      sAMAccountName: "jd-${user.employeeId}"       # AD allows at most 20 characters
      userPrincipalName: "jd-${user.employeeId}@corp.example"
      givenName: ${user.firstName}
      sn: ${user.lastName}
```

`enabled: true` without `password:` fails at once, because AD refuses an enabled account without
one. `password:` or `enabled:` on a directory without `type: active-directory`, `password:` over
`ldap://`, a password that is not text, `unicodePwd` or `userPassword` among the attributes beside
`password:`, and `userAccountControl` among the attributes beside `enabled:` also fail at once,
before the directory is contacted. When AD's password policy refuses the password, the message
gives AD's reason (`the directory refused the password: … the password is too short …`), never the
password.

**Several values:** give a list to write an attribute with several values, for any attribute
(`ou: [Engineering, Security]`). An empty list, or a list holding `null`, a map or a list, fails
the step.

**Fails when:** the directory refuses the entry, for example because it already exists, violates
the schema or the bind lacks rights.

```yaml
- ldap.create:
    dn: "cn=${user.userId},ou=users"
    attributes:
      cn: ${user.userId}
      sn: ${user.lastName}
      givenName: ${user.firstName}
      mail: ${user.email}
    as: createdDn
```

#### `ldap.update`

**Action.** Replaces the values of the listed attributes on an existing entry.

| Parameter | Required | Meaning |
|---|---|---|
| `dn` | no | the entry's DN, relative to the base DN. Give exactly one of `dn` and `find` |
| `find` | no | attributes that find the entry, instead of `dn`; see **Finding an entry** under LDAP |
| `attributes` | no | a map of attribute name to new value (one value, or a list of several); attributes not listed are left as they are |
| `password` | no | Active Directory only: resets the password (`unicodePwd`), in the same request as `attributes`. Needs an `ldaps://` URL |
| `enabled` | no | Active Directory only: `false` disables the account, `true` enables it. Only the "disabled" flag of `userAccountControl` changes; the other flags stay as they are |
| `directory` | no | the configured directory to work in (`idm.test.directories.<name>`); without it, the default directory. See **Several directories** under LDAP |

Give at least one of `attributes`, `password` and `enabled`.

```yaml
- ldap.update:                 # a leaver: IdM should react to the disabled account
    directory: ad
    find: { sAMAccountName: "jd-${user.employeeId}" }
    enabled: false
```

`enabled:` reads `userAccountControl` and writes it back with one flag changed, in two requests:
a change someone else makes between the two is overwritten. An entry whose `userAccountControl` is
missing, not a number, or has several values fails and is left as it is.

**Captures:** the DN, as text. Nothing is restored automatically: to put old values back,
capture them first with `ldap.verify … as:` and write an `ldap.update` in `cleanup:`.

**Several values:** a list replaces every value of the attribute (`seeAlso: ["cn=a,ou=groups,o=data"]`);
an empty list (`[]`) removes the attribute. To restore an entry, capture it with `ldap.verify … as:`
first: a multi-valued attribute is captured as a list, so writing it back restores every value.
If the attribute was absent when captured, the capture has no such key, so restore it in cleanup
with `[]` (which removes it) instead of a `${…}` reference.

**Adding or removing values:** give an attribute a map with `add` and/or `remove` (each one value
or a list) to change some values and keep the rest, in the same request as any replaced attributes:

```yaml
- ldap.update:
    dn: "${createdDn}"
    attributes:
      groupMembership:
        add: ["cn=VPN,ou=groups,o=data"]
        remove: ["cn=Finance,ou=groups,o=data"]
      title: Engineer
```

Adding a value the entry already has, or removing one it does not have, fails the step and
changes nothing (`cannot add [cn=VPN,ou=groups,o=data] to groupMembership: the entry already has
it`). The named values are matched the way the directory does: ignoring case, and for DNs
also ignoring spacing. For secret-named attributes (`userPassword`,
`unicodePwd`, …) a refused add/remove names the attribute but never its values. `add`/`remove`
only apply to `ldap.update`; `ldap.create` refuses them. An empty `add` or `remove`, unknown keys,
or the same value in both fail the step before the directory is contacted.

**Fails when:** there is nothing to change (no `attributes`, `password` or `enabled`), or a list
holds `null`, a map or a list. It also fails when the directory refuses the change (no such entry, a schema violation, insufficient rights), or refuses an
add/remove as above.

```yaml
- ldap.update:
    dn: "${createdDn}"
    attributes:
      title: Senior Engineer
```

#### `ldap.delete`

**Action.** Deletes an entry.

| Parameter | Required | Meaning |
|---|---|---|
| `dn` | no | the entry's DN, relative to the base DN. Give exactly one of `dn` and `find` |
| `find` | no | attributes that find the entry, instead of `dn`; see **Finding an entry** under LDAP |
| `directory` | no | the configured directory to work in (`idm.test.directories.<name>`); without it, the default directory. See **Several directories** under LDAP |

**Captures:** the DN, as text.

**Fails when:** there is no entry at that DN (`ldap.delete found no entry at …`), or the directory
refuses the delete. A cleanup `ldap.delete` for an entry your steps already deleted therefore
fails; see [Cleanup](#6-cleanup).

```yaml
- ldap.delete:
    dn: "cn=${user.userId},ou=users"
```

#### `ldap.verify`

**Assertion (accepts `wait:`).** Checks an entry's attribute values, or whether it exists.

| Parameter | Required | Meaning |
|---|---|---|
| `dn` | no | the entry's DN, relative to the base DN. Give exactly one of `dn` and `find` |
| `find` | no | attributes that find the entry, instead of `dn`; see **Finding an entry** under LDAP |
| `expect` | no | a map of attribute name to expected value (see **Values** below); only the listed attributes are compared |
| `exists` | no | `true` to assert the entry is present, `false` to assert it is absent. It stands alone: not with `expect`, `enabled` or `login` |
| `enabled` | no | Active Directory only: `true` or `false`, compared with the "disabled" flag of `userAccountControl` |
| `login` | no | `{ password: …, accepted: true }`: logs in as the entry with that password; `accepted: false` expects it to be refused. See **Logging in** below |
| `directory` | no | the configured directory to work in (`idm.test.directories.<name>`); without it, the default directory. See **Several directories** under LDAP |

**Captures:** with `expect`, a map of the entry's attributes, taken from the same read the check used: every
attribute, a list for a multi-valued one (for example `${entry.mail}`). With `exists`, nothing, so
declaring `as:` fails the step.

**Values:** each attribute in `expect` takes one of these forms. The directory's values are
compared as a set, since LDAP keeps no order.

| Form | Passes when |
|---|---|
| a value, `title: Manager` | the attribute has exactly that one value |
| a list, `ou: [Engineering, Security]` | the attribute has exactly these values, in any order |
| `{ contains: [...] }` | every listed value is present; other values are ignored |
| `{ excludes: [...] }` | none of the listed values is present; an absent attribute passes |
| `{ equals: [...] }` | the attribute has exactly these values, in any order (the same as a plain list; use it to add `ignoreCase`) |
| `{ count: 3 }` | the attribute has this many values; an absent attribute has 0 |
| `{ matches: "^jdoe@.*$" }` | each pattern (one, or a list) matches the whole of at least one value; Java regular expressions, case-sensitive unless the pattern sets an inline flag such as `(?i)` |
| `{ ignoreCase: true, … }` | `equals`, `contains` and `excludes` compare text ignoring case (DNs always do) |
| several keys together, e.g. `{ contains: [...], count: 3 }` | every key given holds |

- `contains` and `excludes` take a list or a single value.
- `count` must be a non-negative whole number (not `3.0`, `"3"` or `-1`). An invalid regular expression, an empty
  `matches`, or `ignoreCase` without `equals`/`contains`/`excludes` ends the wait at once like the
  other malformed forms.
- When both sides are DNs, they compare as DNs: `CN=Finance, OU=Groups, O=Data` matches
  `cn=finance,ou=groups,o=data`. Other values compare as text, exactly unless `ignoreCase: true`.
- A value is only a match for an attribute with **one** value: on an entry with two `cn` values,
  `cn: jdoe` fails. Use `cn: { contains: [jdoe] }`.
- `excludes` cannot tell a misspelled attribute name from an absent attribute, so it passes for
  either. Pair it with a `contains` on the same attribute, or another check in the same step.
- `userPassword` and `unicodePwd` cannot be verified: they are never read back from the directory,
  so the step fails at once if `expect` names them; check a password with `login:` instead.
  Messages for other secret-named attributes never show values.

**Logging in.** `login:` opens its own connection to the directory's URL and binds as the entry
with the password given. It runs only after every other check of the step has passed in that
attempt, and a password is never shown.

```yaml
- ldap.verify:                 # the password IdM sent works
    directory: ad
    find: { sAMAccountName: "${user.userId}" }
    enabled: true
    login: { password: "${user.password}" }
    wait: { timeout: 5m, poll: 15s }
```

Each wrong password counts toward the directory's lockout policy, so **a step accepts at most 3
wrong-password refusals**, across all its `wait:` retries. The third fails the step at once and
says why it stopped, which leaves room under a common policy of 5. To wait for IdM, put an `expect:`
on something IdM sets in the same sync beside `login:`: no login is tried until it matches.
Active Directory says why it refused a login, and the step reports it in words:

| AD says | `accepted: true` (the default) | `accepted: false` |
|---|---|---|
| logged in | passes | fails ("the password logged in"); retried |
| wrong password (`52e`) | fails, counts toward the 3; retried | passes |
| account disabled (`533`) | fails ("the password wasn't tested"); retried, not counted | fails, same |
| account locked out (`775`) | fails at once | fails at once |
| must change password at next logon (`773`) | passes, and the message says so | fails; retried |
| password expired (`532`) | passes, and the message says so | fails; retried |
| account expired (`701`) | fails ("the password wasn't tested"); retried, not counted | fails, same |

AD gives the reasons other than "wrong password" only when the password itself is right, so they
never count toward the limit. On another directory, refused credentials count as a wrong password.
On Active Directory, `login:` needs an `ldaps://` URL. Right after an administrator resets a
password, AD and Samba can keep accepting the old one for up to an hour, so don't check that an
old password is refused straight after a reset.

```yaml
- roles.revoke:
    assignments: ["${grant}"]

- ldap.verify:
    dn: "cn=${user.userId},ou=users"
    expect:
      groupMembership:
        contains: ["cn=Employees,ou=groups,o=data"]
        excludes: ["cn=Finance,ou=groups,o=data"]
    wait: { timeout: 5m, poll: 10s }
```

**Fails when:** an attribute differs, `enabled` or `login` doesn't hold, or the entry is present or
absent contrary to `exists`. These are retried under `wait:`, except as the login table says.
Giving none of `expect`/`exists`/`enabled`/`login`, `exists` with any of the others, an empty `expect`,
a non-boolean `exists`, an `expect` value of `null` (usually a misspelled attribute name), or a
malformed value form (an empty list; a map with keys other than `equals`, `contains`, `excludes`,
`count`, `matches` and `ignoreCase`, or with none of them; an empty `equals`, `contains`,
`excludes` or `matches`; a `count` that is not a whole number; an invalid regular expression;
`ignoreCase` without `equals`/`contains`/`excludes`; a `null`, map or list inside a list; the same
value in both `contains` and `excludes`) ends the wait at once.

```yaml
- ldap.verify:
    dn: "${createdDn}"
    expect:
      mail: ${user.email}
    wait: { timeout: 2m, poll: 5s }

- ldap.verify:
    dn: "cn=${user.userId},ou=users"
    exists: false
    wait: true
```

### Databases

Databases are named in configuration (`idm.test.databases.<name>`). A step names one with
`database:`. SQL is run as written; use `?` placeholders with `params:` rather than pasting values
into the SQL.

#### `db.execute`

**Action.** Runs one `INSERT`, `UPDATE` or `DELETE`.

| Parameter | Required | Meaning |
|---|---|---|
| `database` | yes | the configured database name, for example `sap` |
| `statement` | yes | the SQL statement, with `?` for each parameter |
| `params` | no | a list of values bound to the `?` placeholders, in order |

**Captures:** the number of rows affected. Zero rows affected is still success, which makes a
cleanup `DELETE … WHERE` safe even when the steps already removed the rows.

**Fails when:** the database isn't configured, can't be reached, or rejects the SQL.

```yaml
- db.execute:
    database: sap
    statement: "INSERT INTO sap_users (username, status) VALUES (?, ?)"
    params: ["${user.userId}", "PENDING"]
```

#### `db.verify`

**Assertion (accepts `wait:`).** Runs a query and checks the result.

| Parameter | Required | Meaning |
|---|---|---|
| `database` | yes | the configured database name |
| `query` | yes | the SQL query, with `?` for each parameter |
| `expect` | yes | a map with `rowCount` (the number of rows expected) and/or `row` (a map of column name to value, which needs the query to return exactly one row) |
| `params` | no | a list of values bound to the `?` placeholders, in order |

**Captures:** the returned rows, as a list of maps from column name to value.

**Fails when:** the row count or a column value differs, or the query fails (for example a table
that provisioning hasn't created yet). These are retried under `wait:`. An unknown database, or a
malformed `expect` (empty, unknown keys, an empty `row`, or a `null` expected value, usually a
misspelled column), ends the wait at once. Numbers compare by value, so `1` matches `1.0`, and
`"200"` matches `200`.

```yaml
- db.verify:
    database: sap
    query: "SELECT status FROM sap_users WHERE username = ?"
    params: ["${user.userId}"]
    expect:
      row: { status: ACTIVE }
    wait: { timeout: 5m, poll: 10s }

- db.verify:
    database: sap
    query: "SELECT 1 FROM sap_users WHERE username = ?"
    params: ["${user.userId}"]
    expect: { rowCount: 0 }
```

**Checking several rows.** Put the condition in the query: the database compares with its own
rules (collation, case, types) and returns only what the check needs.

| To check that the user… | Query | `expect` |
|---|---|---|
| has READ and WRITE (others allowed) | `SELECT COUNT(DISTINCT permission) AS n FROM user_permission WHERE username = ? AND permission IN ('READ', 'WRITE')` | `row: { n: 2 }` |
| does not have ADMIN | `SELECT 1 FROM user_permission WHERE username = ? AND permission = 'ADMIN'` | `rowCount: 0` |
| has exactly READ and WRITE | `SELECT COUNT(DISTINCT permission) AS total, COUNT(DISTINCT CASE WHEN permission IN ('READ', 'WRITE') THEN permission END) AS wanted FROM user_permission WHERE username = ?` | `row: { total: 2, wanted: 2 }` |
| has three groups | `SELECT COUNT(*) AS n FROM user_group WHERE username = ?` | `row: { n: 3 }` |
| has a mail address like `jdoe@…` | `SELECT 1 FROM users WHERE username = ? AND mail LIKE 'jdoe@%'` | `rowCount: 1` |

`row:` matches column names ignoring case, so `n` matches a database that returns `N`.
`COUNT(DISTINCT …)` keeps duplicate rows (READ twice, no WRITE) from passing.

### Files (delimited text)

For scenarios around the NetIQ Identity Manager Driver for Delimited Text: drop a CSV where the
driver reads, or check the file it writes. A step names a **folder** declared in the settings under
`idm.test.files` (see [Targets and configuration](#7-targets-and-configuration)) and a **file name
inside it**; it never takes a path. A name with `/`, `\`, `:`, `..` or leading or trailing blanks
is rejected when the scenario is validated (or, when built from `${...}`, when the step runs). Each
folder declares what scenarios may do there (`access: read`, `write` or `read-write`; `read` when
not given), and the steps hold to it.

The format (delimiter, quote, encoding, line ending, header row) comes from the folder's settings;
a step can override it for one call with the parameters below. It can never change the folder's
path, access, temporary suffix or clock skew.

#### `file.write`

**Action.** Writes a delimited file: the header (unless `header: false`), then one line per row.

| Parameter | Required | Meaning |
|---|---|---|
| `folder` | yes | the configured folder name; it must allow `write` |
| `file` | yes | the file name inside the folder; it must not exist yet |
| `rows` | yes | a list of maps of column name to value, literal or from a fixture; may be empty when `columns` is given (a file with only a header) |
| `columns` | no | the header, in order; when absent, the first row's keys, in order |
| `delimiter` | no | one character, for example `";"` or a tab; default from the folder (`,`) |
| `quote` | no | one character, different from the delimiter; default from the folder (`"`) |
| `encoding` | no | a charset such as `UTF-8` or `ISO-8859-1`; default from the folder (`UTF-8`) |
| `lineEnding` | no | `CRLF` or `LF`; default from the folder (`CRLF`) |
| `header` | no | `true` or `false`: whether to write the header row; default from the folder (`true`) |

**Captures:** `{ folder, name, rows, size }`: the folder name, the file name, the number of data rows
and the size in bytes.

**Fails when:** the folder is unknown, missing or does not allow `write`; the file already exists (it
is never overwritten); a row has a key that is not one of the columns (a typo is never dropped); a
value is a list or map; or a value cannot be written in the encoding. All of these are setup problems.
A missing value or `null` writes an empty field; numbers and booleans are written as their YAML text.

The file is written under a temporary name in the same folder and then renamed in one atomic step, so
a driver polling the folder never reads half a file. Remove it with a `file.delete` in `cleanup:`.

```yaml
- file.write:
    folder: hr-in
    file: "hr-${user.userId}.csv"
    rows:
      - employeeId: "${user.userId}"
        givenName: "${user.firstName}"
        surname: "${user.lastName}"
        email: "${user.email}"
    as: written
```

#### `file.verify`

**Assertion (accepts `wait:`).** Reads a delimited file and checks its rows.

| Parameter | Required | Meaning |
|---|---|---|
| `folder` | yes | the configured folder name; it must allow `read` |
| `file` | yes | an exact file name or a glob such as `hr-out-*.csv` (`*`, `?`, `[...]`, `{a,b}`), matching names in the folder only |
| `expect` | yes | a map with `rowCount` (the number of rows selected) and/or `row` (a map of column name to value, which needs exactly one row selected) |
| `where` | no | a map of column name to value that selects the rows to check; without it, every row is selected |
| `delimiter` | no | one character; default from the folder |
| `quote` | no | one character; default from the folder |
| `encoding` | no | a charset; default from the folder |
| `header` | no | must be `true` (the default): rows are matched by column name |

**Which file:** only files modified since the scenario started count (less the folder's
`clock-skew`, 5 seconds by default, for a share whose clock differs), so a file left by an earlier run
can never make the step pass. Temporary files, subfolders and symbolic links are ignored. Of the files
that count, the newest is read; of two equally new, the later name.

**Captures:** `{ name, rows }`: the file read and the selected rows, as maps of column name to value.

**Fails when:** no file matches yet (the message says how many older matches it ignored), the file does
not parse yet (the driver may still be writing it), the folder cannot be read for the moment, or the
selected rows differ from `expect`. These are retried under `wait:`. An unknown or missing folder, one
that does not allow `read`, a malformed `expect` or `where` (empty, unknown keys, a `null` value, usually
a misspelled column), and a `where` column the file does not have end the wait at once. Column names
match ignoring case, and values compare as in `db.verify`: `1` matches `"1"`.

```yaml
- file.verify:
    folder: hr-out
    file: "hr-out-*.csv"
    where: { employeeId: "${user.userId}" }
    expect:
      rowCount: 1
      row: { status: provisioned }
    wait: { timeout: 2m, poll: 5s }
```

#### `file.delete`

**Action.** Deletes one file, usually in `cleanup:`.

| Parameter | Required | Meaning |
|---|---|---|
| `folder` | yes | the configured folder name; it must allow `write` |
| `file` | yes | one exact file name (a pattern is rejected) |

**Captures:** `true` when a file was deleted, `false` when it was already absent.

**Fails when:** the folder is unknown, missing or does not allow `write`, or the name is a directory.
A file that is already absent is a success: the driver usually moves or deletes its input itself.

```yaml
cleanup:
  - file.delete:
      folder: hr-in
      file: "${written.name}"
```

### Commands (registered)

For what only a command can do: `dxcmd` to start a driver or read its state, a service restart, a
site script that prepares data. A step names a **command registered** in the settings under
`idm.test.commands` (see [Targets and configuration](#7-targets-and-configuration)) and passes
**parameters**; it never gives an executable or a command line. A command runs without a shell, with
a timeout and capped output, and **only once its definition is approved on the machine that runs it**
(`idmtest commands approve`, or the workbench's lab panel): a definition that is new or changed since
its approval is refused before any step runs (ADR 0008).

A definition may name a **host**: the command then runs on that server over SSH, with the host key
pinned in the settings, and its approval also covers the host (ADR 0009). Scenarios do not change:
they name the command and pass its parameters either way. The step's evidence names the host
(`on host 'idm-server'`), never its address.

Each parameter fills one argument of the definition that is exactly `{name}`, after its value matched
the pattern the definition declares for it, in full; it is always exactly one argument. On Windows a
value with a double quote is refused, because Windows would not pass it as written.

#### `exec.run`

**Action.** Runs a registered command.

| Parameter | Required | Meaning |
|---|---|---|
| `command` | yes | the registered command's name |
| `params` | no | a map of parameter name to value (text, a number or true/false), each matching the pattern its definition declares |

**Captures:** `{ exitCode, stdout, stderr, durationMillis }`.

**Fails when:** the exit code is not one of the definition's `exit-codes` (a finding, with the output
as evidence), or the command times out (a setup problem; it is stopped with the processes it started).
An unknown or unapproved command, an unknown or missing parameter, a value that does not match its
pattern, and an executable that cannot be started are setup problems, and nothing runs. Usable in
`cleanup:`, for example to stop a driver the scenario started.

```yaml
- exec.run:
    command: driver-start
    params: { driver: "cn=HR,cn=Driver Set,o=system" }
    as: started
```

#### `exec.verify`

**Assertion (accepts `wait:`).** Runs a registered command on each attempt and checks its result.

| Parameter | Required | Meaning |
|---|---|---|
| `command` | yes | the registered command's name |
| `expect` | yes | a map with `exitCode` (a number or a list of them), `stdout` and/or `stderr`; each output takes `equals`, `contains` or `matches`, and optionally `ignoreCase: true` |
| `params` | no | a map of parameter name to value, as for `exec.run` |

Output is compared with `\r\n` read as `\n` and trailing line breaks removed, so one check works on
every operating system. As in `ldap.verify`, `matches` must match the whole output (start a pattern
with `(?s)` to span lines) and is case-sensitive unless it starts with `(?i)`; `ignoreCase` applies to
`equals` and `contains`.

**Captures:** `{ exitCode, stdout, stderr, durationMillis }` of the attempt that passed.

**Fails when:** an expectation is not met, or the command times out; both are retried under `wait:`.
A malformed `expect` (empty, unknown keys, a `null` value, an invalid pattern, `ignoreCase` without
`equals` or `contains`), an unknown or unapproved command and a bad parameter end the wait at once.

```yaml
- exec.verify:
    command: driver-state
    params: { driver: "cn=HR,cn=Driver Set,o=system" }
    expect:
      exitCode: 0
      stdout: { equals: "2" }      # dxcmd -getstate prints 2 for a running driver
    wait: { timeout: 2m, poll: 5s }
```

### User functions

For what the built-in steps cannot compute: a naming rule, the next free id, a date in a site's format. A
function is a top-level `function name(...) {}` in a `.js` file under the workspace's `functions/` folder (sub-folders
allowed; `lib/` holds JARs and dot-files are ignored). Its name is then known in every `js:{ … }`, and may not be
rebound by a fixture, `set:` or `as:`.

- A function that uses **only JavaScript** is pure: it runs anywhere, with no approval, like any expression.
- A function that **uses Java** (`java.time.LocalDate`, a JDBC call from a JAR in `functions/lib/`, …) or reads
  `settings` runs as trusted code, **only once the library, as it is now, is approved on this machine**
  (`idmtest functions approve`, or the workbench). The `js:{ }` text itself never gets Java: it always runs in the
  restricted evaluator, and a call to a library function goes through a bridge, so its arguments and its result
  must be plain data (text, numbers, true/false, null, lists and maps of those).
- Changing any file, JAR, the allow-list or the function settings changes the library's hash and withdraws the
  approval. A run whose scenarios contain `function.call` is refused up front, exit code `2`, when the library is
  not approved.
- **Trusted places:** `set:` values and the parameters of action (non-retryable) steps in `setup:`, `steps:` and
  `cleanup:`, and `function.call`. Each is evaluated once, before the action.
  **Pure places:** every parameter of an assertion (retryable) step, deferred checks (they repeat on each `wait`
  poll) and descriptions. A description that would need a trusted call fails its step and never runs the function.
- With the library not approved, trusted places fall back to pure evaluation: a function that only computes still
  works, one that uses Java fails with `` `name` uses Java; the function library is not approved on this machine
  (`idmtest functions approve`) ``. In an assertion it fails with `` `name` uses Java, which an assertion cannot
  call. Call it in `set:` or `function.call` before this step and check the captured value. ``
- Java classes must be on the allow-list (`idm.test.functions.java-classes`; the default and the settings are in
  the [configuration reference](configuration.md#user-functions)); a call that runs longer than
  `idm.test.functions.timeout` (60s by default) is stopped and fails as a setup problem.
- **Fixtures** cannot hold expressions or function calls (their values are literal). Bind the value in `setup:`
  with `set:` and refer to the variable: `set: { employeeId: "js:{ nextEmployeeId('HR', user.lastName) }" }`.
- Masking: values of `settings` that are `${NAME}` references, and literals under secret-looking keys, are masked
  everywhere, and so is each reference's own value inside a longer setting (`Bearer ${TOKEN}` masks TOKEN's value too); a `function.call` argument is masked by the name of the library function's parameter (`password`,
  `token`, …).
- The allow-list is a guardrail, not a sandbox; approval is the wall. See
  [ADR 0011](../architecture/decisions/0011-user-functions.md).

#### `function.call`

**Action.** Calls a library function as a step, so its result and evidence show in the report.

| Parameter | Required | Meaning |
|---|---|---|
| `function` | yes | the library function's name |
| `args` | no | a list of arguments, plain data only (text, numbers, true/false, lists, maps); `${…}` and `js:{ … }` work inside it |
| `timeout` | no | how long the call may run, such as `30s`, `2m` or `1h`; the settings' default otherwise |

**Captures:** the value the function returns (`as:` on a function that returns nothing fails the step).

**Fails when:** the function throws (a finding). A timeout, an earlier call that is still running, a Java class that
is not allowed, a returned Java object, an unknown function, an argument that is not plain data and a library that
is not approved are setup problems. Not retryable. Usable in `cleanup:`, without `as:`.

```yaml
- function.call:
    function: startYear
    args: [ "HR-" ]
    as: tag
```

### SOAP: roles and resources

These steps call the Identity Manager Role and Resource services. Unlike the LDAP steps, they take
**full DNs, exactly as Identity Manager knows them** (for example `cn=jdoe,ou=users,o=data`), not
DNs relative to a base. A successful grant means Identity Manager **accepted the request**. The
resulting account or entitlement appears later, when workflows and drivers run, so check for it
with an assertion and `wait:`.

#### `roles.grant`

**Action.** Requests one or more role assignments for a user.

| Parameter | Required | Meaning |
|---|---|---|
| `user` | yes | the user's full DN |
| `roles` | yes | a list of role definition DNs (full DNs) |
| `reason` | no | text recorded as the request's reason |

**Captures:** the list of assignment DNs Identity Manager returns. Pass them to `roles.revoke`.

**Fails when:** `roles` is empty, the service rejects the request, or it accepts the request but
returns no assignment DNs. If no Role service is configured (`idm.test.soap.url`), the step fails
without calling anything.

```yaml
- roles.grant:
    user: "cn=${user.userId},ou=users,o=data"
    roles: ["cn=SAP_USER,cn=Level10,cn=RoleDefs,cn=RoleConfig,cn=AppConfig,cn=User Application Driver,cn=driverset1,o=system"]
    reason: Automated test
    as: assignments
```

#### `roles.revoke`

**Action.** Removes role assignments.

| Parameter | Required | Meaning |
|---|---|---|
| `assignments` | yes | a list of assignment DNs, usually the value captured from `roles.grant` |

**Captures:** the list of assignment DNs the service reports as removed.

**Fails when:** `assignments` is empty, or the service rejects the request. If no Role service is
configured, the step fails without calling anything. It takes assignment DNs, not a user and a
role, because that is what the service removes.

```yaml
cleanup:
  - roles.revoke:
      assignments: "${assignments}"
```

#### `resources.grant`

**Action.** Requests a resource for a user.

| Parameter | Required | Meaning |
|---|---|---|
| `user` | yes | the user's full DN |
| `resource` | yes | the resource definition's full DN |
| `reason` | no | text recorded as the request's reason |

**Captures:** the request identifier Identity Manager returns (empty text if it returns none).

**Fails when:** the service rejects the request. If no Resource service is configured
(`idm.test.soap.resource-url`), the step fails without calling anything. Nothing is revoked
automatically: write a `resources.revoke` in `cleanup:`.

```yaml
- resources.grant:
    user: "cn=${user.userId},ou=users,o=data"
    resource: "cn=SAP_ACCESS,cn=ResourceDefs,cn=RoleConfig,cn=AppConfig,cn=User Application Driver,cn=driverset1,o=system"
    reason: Automated test
```

#### `resources.revoke`

**Action.** Requests the removal of a resource from a user.

| Parameter | Required | Meaning |
|---|---|---|
| `user` | yes | the user's full DN |
| `resource` | yes | the resource definition's full DN |
| `reason` | no | text recorded as the request's reason |

**Captures:** the request identifier (empty text if none).

**Fails when:** the service rejects the request, or no Resource service is configured.

```yaml
cleanup:
  - resources.revoke:
      user: "cn=${user.userId},ou=users,o=data"
      resource: "cn=SAP_ACCESS,cn=ResourceDefs,cn=RoleConfig,cn=AppConfig,cn=User Application Driver,cn=driverset1,o=system"
```

### REST (JSON)

REST steps address a **named target**: `idm.test.rest.<target>.base-url` plus the step's `path`.
There is no absolute URL, so the same scenario runs in every environment. Targets authenticate
from their own settings; see [Targets and configuration](#7-targets-and-configuration). Any
HTTP status is data: a `404` is a valid outcome to capture or assert, not a transport failure.
Redirects are not followed.

#### `rest.request`

**Action.** Sends one JSON request.

| Parameter | Required | Meaning |
|---|---|---|
| `target` | yes | the configured target name, for example `idm` |
| `method` | yes | `GET`, `POST`, `PUT`, `PATCH`, `DELETE`, `HEAD` or `OPTIONS` |
| `path` | yes | appended to the target's base URL, for example `/users/${user.userId}` |
| `body` | no | the JSON body, written as YAML (a map, list or value); give `body` or `bodyFrom`, not both |
| `bodyFrom` | no | a reference to a map to send as the body, for example `"${user}"`; give `body` or `bodyFrom`, not both |
| `headers` | no | a map of header name to value; an `Authorization` header here replaces the target's own authentication |

**Captures:** `{status, headers, body}`. The status is a number, header names are lower-case, and
the body is parsed JSON (maps and lists) when the response is `application/json` or `+json`,
otherwise plain text, and empty when there is no body. Example: `${created.body.id}`.

**Fails when:** the target is unknown or has no base URL, its credentials are misconfigured or
rejected by the token server, the method isn't supported, both `body` and `bodyFrom` are given, or
the server can't be reached. An HTTP error status is **not** a failure.

```yaml
- rest.request:
    target: idm
    method: POST
    path: /users
    bodyFrom: "${user}"
    as: created
```

#### `rest.verify`

**Assertion (accepts `wait:`).** Sends a request and checks the status and/or the JSON body.

| Parameter | Required | Meaning |
|---|---|---|
| `target` | yes | the configured target name |
| `path` | yes | appended to the target's base URL |
| `expect` | yes | a map with `status` (the expected HTTP status) and/or `body` (a map of fields that must match; only the listed fields are compared, nested maps are compared field by field) |
| `method` | no | the HTTP method; defaults to `GET` |
| `headers` | no | a map of header name to value; an `Authorization` header here replaces the target's own authentication |

**Captures:** `{status, headers, body}`, as for `rest.request`.

**Fails when:** the status or a listed body field differs, or the server can't be reached. These
are retried under `wait:`. That includes an API answering `401` or `403`, because access often
appears once a role grant has propagated. An unknown target, a malformed `expect` (empty, unknown
keys, an empty or `null` field) or misconfigured or rejected credentials end the wait at once.

**How `body` compares:** each listed field must be present with the given value; nested maps are
compared field by field, so you list only what matters. Values compare like `db.verify` (`1`
matches `1.0`, `"200"` matches `200`). A **list** field must equal the response's list exactly,
in the same order. To check part of a list, or a list in any order, use `http.verify` with
`containsAll` or `sameMembers` (see **Checking lists** there).

```yaml
- rest.verify:
    target: idm
    path: "/users/${user.userId}"
    expect:
      status: 200
      body: { department: Finance, manager: { id: "${managerId}" } }
    wait: { timeout: 2m, poll: 5s }
```

### Raw HTTP (any body, REST or SOAP)

#### `http.request`

**Action.** Sends a request whose body is exactly the text you write, and captures the response as
text. The same step calls a JSON API or a SOAP service: a SOAP call is a `POST` whose body is the
envelope, with a `SOAPAction` header.

| Parameter | Required | Meaning |
|---|---|---|
| `target` | yes | the configured target name; a SOAP service is configured as a target too |
| `method` | yes | `GET`, `POST`, `PUT`, `PATCH`, `DELETE`, `HEAD` or `OPTIONS`, in any letter case |
| `path` | yes | appended to the target's base URL |
| `headers` | no | a map of header name to value; an `Authorization` header here replaces the target's own authentication |
| `body` | no | the body, which **must be text** (usually a YAML block with `|`); `${…}` and `js:{…}` work inside it. To send a JSON object built from a map, use `rest.request` |

**Captures:** `{status, headers, body}`. The status is a number, header names are lower-case
(`resp.headers['content-type'][0]`), and the body is **always text**, `""` when empty. Read JSON
with `js:{ JSON.parse(resp.body).id }`.

**Defaults:** with a body and no `Content-Type` header, it is sent as
`text/plain; charset=UTF-8`. Without an `Accept` header, it sends `Accept: */*`. Nothing else is
added.

**Fails when:** the target is unknown, the method isn't supported, `body` isn't text, `headers`
isn't a map, credentials are misconfigured or rejected, or the server can't be reached. **Any HTTP
status is a successful step**, and the status appears in the step message and the results.

```yaml
- http.request:
    target: roleservice
    method: POST
    path: /IDMProv/role/service
    headers:
      Content-Type: "text/xml; charset=UTF-8"
      SOAPAction: "http://www.novell.com/role/service/getUserRequest"
    body: |
      <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
        <soapenv:Body>...${user.userId}...</soapenv:Body>
      </soapenv:Envelope>
    as: resp
```

#### `http.verify`

**Assertion (accepts `wait:`).** Sends a request like `http.request`, then checks the response with
JavaScript conditions. Under `wait:`, the request and the checks repeat until every check is true or
the wait times out.

| Parameter | Required | Meaning |
|---|---|---|
| `target` | yes | the configured target name |
| `method` | yes | `GET`, `POST`, `PUT`, `PATCH`, `DELETE`, `HEAD` or `OPTIONS`, in any letter case |
| `path` | yes | appended to the target's base URL |
| `check` | yes | one `js:{ … }` condition, or a list of them; each must return `true` or `false`, and all must be `true` |
| `headers` | no | a map of header name to value, as for `http.request` |
| `body` | no | the body as text, as for `http.request` |

Each check can read **`response`**:

| Key | Value |
|---|---|
| `response.status` | the HTTP status, a number |
| `response.headers` | header names in lower case, each with a list of values: `response.headers['content-type'][0]` |
| `response.body` | the body as text, `""` when empty |
| `response.json` | the body parsed, when the response is JSON (`application/json` or `…+json`); otherwise `null` |
| `response.xml` | the body parsed, when the response is XML (`text/xml`, `application/xml` or `…+xml`, which includes SOAP 1.2's `application/soap+xml`); otherwise `null`. See **Reading XML** below |

Checks may also read every name available at this point in the scenario, such as `user.userId`,
directly — inside `js:{ … }`, names are read as-is (`user.userId`), not as `${user.userId}`;
`${…}` interpolation does not run inside a check.

**Reading XML.** `response.xml` turns the body into names you can follow with dots:

- **Start at the root element:** `response.xml.Envelope.Body…`.
- **Elements are named without their namespace prefix:** `<soapenv:Body>` is `Body` and
  `<ns2:status>` is `status`, whatever prefix the server uses.
- **An element holding only text is that text:** `<name>Ana</name>` is `'Ana'`, and an empty
  element is `''`.
- **Attributes are `'@name'`:** `user['@id']`. When an element has attributes or child elements,
  its own text is `'#text'`: `status['#text']`.
- **An element that appears once is a single value; one that repeats is a list:** `role[1]`.
  When a check may see one or several, `[].concat(user.role)` is always a list:
  `[].concat(user.role).includes('HR')`.
- **Every value is text:** compare with `'42'`, or convert with `Number(user['@id'])`.
- **A body with a DOCTYPE, or nested more than 90 elements deep, is refused** as not
  well-formed, so a response can't make the check read files or expand entities.

```xml
<user id="42">
  <status code="1">ACTIVE</status>
  <name>Ana</name>
  <role>Admin</role>
  <role>HR</role>
  <manager/>
</user>
```

reads as

```js
{ user: { '@id': '42',
          status: { '@code': '1', '#text': 'ACTIVE' },
          name: 'Ana',
          role: ['Admin', 'HR'],
          manager: '' } }
```

**Checking lists.** Three functions make list checks short, and say what was wrong when they fail:

| Function | True when |
|---|---|
| `containsAll(list, values)` | every one of `values` is in `list` (others allowed) |
| `excludesAll(list, values)` | none of `values` is in `list` |
| `sameMembers(list, values)` | both hold the same values, in any order |

- Either argument may be one value or a list. A missing list (`null`, `undefined`) is empty, so
  `excludesAll(response.json.groups, 'Finance')` passes when there are no groups.
- A missing values argument (`null`, `undefined`, usually a misspelled name such as
  `expected.grups`) is an error, not an empty list, so the check cannot pass by comparing nothing:
  `check 1 of 1 failed: … containsAll: the values to look for are undefined`.
- Lists of thousands of values are fine: the functions do not count against an expression's
  run-time limit.
- Values compare as text, so `42` matches `'42'`; case matters (lower-case both sides with
  `.toLowerCase()` to ignore it). Objects compare by content, whatever their key order.
- A failing check says why: `check 1 of 1 is false: js:{ … } — containsAll: missing [VPN]`.
  The note shows the compared values; inside an object, values under secret-looking keys
  (`password`, `token`, …) show as `***`.
- The names work in every `js:{ … }`, and are reserved: no fixture, `set:` or `as:` may use them.

```yaml
- http.verify:
    target: idm
    method: GET
    path: "/users/${user.userId}/groups"
    check:
      - "js:{ containsAll(response.json.groups, ['HR', 'VPN']) }"
      - "js:{ excludesAll(response.json.groups, 'Finance') }"
    wait: { timeout: 2m, poll: 5s }

- http.verify:
    target: idm
    method: GET
    path: "/users/${user.userId}.xml"
    check: "js:{ sameMembers(response.xml.user.role, ['Admin', 'HR']) }"
```

**Captures:** the `response` map of the passing attempt.

**Fails when:**
- a check is `false`: the message names it (`check 2 of 3 is false: …`) with the status and the
  start of the body. Retried under `wait:`.
- a check throws, for example `response.json.department` while `response.json` is still `null`.
  Retried under `wait:`.
- when a failing check reads `response.xml` and it is `null`, the message ends with the reason,
  for example `(response.xml is null: Content-Type is text/html)` or
  `(response.xml is null: the body is not well-formed XML at line 3, column 7: …)`. This is
  retried like any failing check.
- a check returns something other than `true`/`false`: the message shows what it returned. This
  ends the wait at once, because it is a mistake in the check.
- the server can't be reached. Retried.
- the target is unknown, credentials are misconfigured or rejected, the method isn't supported,
  `body` isn't text or `headers` isn't a map. These end the wait at once.

Any HTTP status can be checked. A `404` is only a failure if a check says so.

```yaml
- http.verify:
    target: idm
    method: GET
    path: "/users/${user.userId}"
    check:
      - "js:{ response.status === 200 }"
      - "js:{ response.json.department === 'Finance' }"
    wait: { timeout: 2m, poll: 5s }

- http.verify:
    target: roleservice
    method: POST
    path: /IDMProv/role/service
    headers:
      Content-Type: "text/xml; charset=UTF-8"
      SOAPAction: "http://www.novell.com/role/service/getUserRequest"
    body: |
      <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
        <soapenv:Body>...${user.userId}...</soapenv:Body>
      </soapenv:Envelope>
    check:
      - "js:{ response.status === 200 }"
      - "js:{ response.xml.Envelope.Body.getUserResponse.user.status === 'ACTIVE' }"
    wait: true
```

## 5. Waiting

Provisioning is asynchronous, so assertions can retry. Only assertions (`ldap.verify`,
`db.verify`, `rest.verify`, `http.verify`) accept `wait:`; on an action it is rejected when the file loads.

| Form | Meaning |
|---|---|
| no `wait:`, or `wait: false` | check once |
| `wait: true` | retry with the configured defaults |
| `wait: { timeout: 30s, poll: 2s }` | retry every `poll` until it passes or `timeout` expires |

- **Durations** are a positive whole number with `s`, `m` or `h` (`30s`, `5m`, `1h`).
- **`timeout` and `poll` may each be left out** of the map; the missing one takes its configured
  default (`wait: { timeout: 10m }` polls at the default interval).
- **The defaults for `wait: true`** come from `idm.test.executor.default-timeout-seconds` and
  `default-poll-interval-seconds`: 60 s / 1 s in the `test` profile, 5 min / 5 s otherwise, unless
  your environment overrides them.
- **Parameters are resolved once,** before the first attempt; each attempt repeats the same
  check — except `http.verify`'s `check`, which is evaluated fresh on every attempt against that
  attempt's `response` (reading scenario names as they stood when the step started).
- **Failures that waiting can't fix end the wait at once**, as each step's **Fails when** paragraph
  says. The message then ends with `(not retried: waiting cannot change this)`.
- **When the wait times out,** the step fails with the last result it saw, followed by
  `(last observed value after retrying)`. The results record the number of attempts and the time
  waited.

## 6. Cleanup

Nothing is undone automatically. Write teardown yourself, in a top-level `cleanup:` block:

```yaml
steps:
  - ldap.create:
      dn: "cn=${user.userId},ou=users"
      attributes: { cn: "${user.userId}", sn: "${user.lastName}" }
      as: createdDn

cleanup:
  - ldap.delete:
      dn: "${createdDn}"
```

- Cleanup runs **after the steps, whether they passed or failed**, in the order written, and every
  entry is attempted even if an earlier one fails.
- Entries must be **actions**: no assertions, no `wait:`, no `as:`.
- Entries see **every name bound anywhere** in `steps:`.
- Each entry ends in one of three ways:
  - **SUCCEEDED:** the step succeeded.
  - **FAILED:** the step failed, or a value couldn't be resolved for a reason other than a name
    that was never bound. **A FAILED cleanup entry fails the scenario**, even if every step passed.
  - **SKIPPED:** it references a name whose step never ran (for example `${createdDn}` when
    `ldap.create` failed before binding it). SKIPPED never fails the scenario.
- **The idiom:** capture with `as:` in `steps:`, and reference that capture in `cleanup:`. The
  cleanup then runs only if the thing was actually created.
- Don't clean up what your steps already removed. For example, an `ldap.delete` in `cleanup:` for
  an entry a step already deleted fails, because there is nothing to delete.

## 7. Targets and configuration

Scenarios name things. Configuration says where they are. The details live in the configuration
reference; this section says where to look.

- **REST and HTTP targets:** `target: idm` means `idm.test.rest.idm.base-url`. A target
  authenticates with its own settings (basic authentication, an OAuth2 client-credentials
  token, or a token from a login endpoint), never with values in the scenario. A step's own `Authorization` header replaces the
  target's for that request only, which is how you test bad credentials. See
  [REST API configuration](configuration.md#rest-api-configuration).
- **Databases:** `database: sap` means `idm.test.databases.sap`. See
  [database configuration](configuration.md#database-configuration).
- **LDAP:** `directory: ad` means `idm.test.directories.ad`; without `directory:`, the default
  directory (the older `idm.test.ldap.*` block is the directory `default`). LDAP steps take DNs
  relative to that directory's `base-dn`. See [LDAP configuration](configuration.md#ldap-configuration).
- **SOAP:** `idm.test.soap.url` (roles) and `idm.test.soap.resource-url` (resources), with the SOAP
  username and password. SOAP steps take full DNs.
- **Folders:** `folder: hr-in` means `idm.test.files.hr-in`: its path, what scenarios may do there
  and the file format. See [delimited text folders](configuration.md#delimited-text-folders).
- **Commands:** `command: driver-state` means `idm.test.commands.driver-state`: its executable,
  arguments, parameter patterns and limits, and it runs only once approved on the machine. See
  [registered commands](configuration.md#registered-commands).
- **TLS** (`ldaps://`, `https://`): the servers' CA must be in the test JVM's truststore. See
  [TLS certificates](configuration.md#tls-certificates-ldaps-https).
- **A real lab:** what to set for each repository your scenarios use, and what the real-environment
  runner refuses before running, are in the
  [real-environment README](../../idm-test-scenarios/src/test/resources/scenarios-real/README.md).

**Every setting that affects a scenario, at a glance.** All live under `idm.test` in
`application.yml` (or a profile file), and each can be set from the environment with Spring's
naming (`idm.test.soap.resource-url` → `IDM_TEST_SOAP_RESOURCE_URL`). Details and examples are in
the [configuration reference](configuration.md).

| Setting | Used by | Meaning |
|---|---|---|
| `ldap.url`, `ldap.base-dn`, `ldap.user-dn`, `ldap.password` | `ldap.*` | the directory named `default`; DNs in steps are relative to `base-dn`. Blank user DN and password bind anonymously |
| `ldap.pooled`, `ldap.min-idle`, `ldap.max-active`, `ldap.max-total`, `ldap.max-wait` | `ldap.*` | connection pooling for that directory |
| `directories.<name>.*` (same keys as `ldap.*`) | `ldap.*` with `directory: <name>` | further directories, such as Active Directory |
| `default-directory` | `ldap.*` without `directory:` | which directory those steps use |
| `databases.<name>.jdbc-url`, `username`, `password`, `driver-class-name` | `db.*` with `database: <name>` | a named database |
| `databases.<name>.max-pool-size`, `min-idle`, `connection-timeout`, `idle-timeout`, `max-lifetime` | `db.*` | its connection pool (milliseconds for the times) |
| `soap.url` | `roles.*` | the Role service endpoint |
| `soap.resource-url` | `resources.*` | the Resource service endpoint |
| `soap.username`, `soap.password` | `roles.*`, `resources.*` | HTTP Basic credentials; set both or neither |
| `soap.connection-timeout`, `soap.read-timeout` | `roles.*`, `resources.*` | milliseconds to connect and to wait for data from the service (10 000 / 30 000); a call that exceeds them fails its step |
| `rest.<target>.base-url` | `rest.*`, `http.*` with `target: <target>` | the target's base URL; the step's `path` is appended |
| `rest.<target>.username`, `password` | `rest.*`, `http.*` | Basic authentication for that target |
| `rest.<target>.use-oauth`, `oauth-client-name` | `rest.*`, `http.*` | an OAuth2 client-credentials token from that `spring.security.oauth2.client.registration` entry |
| `rest.<target>.login.*` | `rest.*`, `http.*` | a token from a login endpoint, renewed when it expires; see [login-token APIs](configuration.md#rest-api-configuration) |
| `encryption.<name>.key`, `nonce-length`, `tag-length` | `encrypt('<name>', …)` in expressions | an AES/GCM key |
| `password-policies.<name>.*` | fixtures with `password: { policy: <name> }` | password rules for generated passwords |
| `rest.<target>.connect-timeout`, `read-timeout` | `rest.*`, `http.*` | milliseconds to connect and to wait for the response (10 000 / 30 000); a slow response fails the attempt |
| `files.<folder>.*` | `file.*` with `folder: <folder>` | a folder: its path, access and file format |
| `commands.<name>.*` | `exec.*` with `command: <name>` | a registered command: executable, arguments, parameters, environment, limits |
| `executor.default-timeout-seconds`, `executor.default-poll-interval-seconds` | `wait: true`, and a `wait:` map that leaves `timeout` or `poll` out | the default wait |
| `report.locale` | runners | `en` (default) or `es`; the report's language, read once per run. See [Report language](configuration.md#report-language) |

Not settable from a scenario, by design: URLs, credentials, timeouts and pool sizes, folder paths, and
executables or command lines. The command line
chooses what runs: `-Dtest=<runner>` and `-Dscenario=<file or glob>`; see
[running tests](running-tests.md).

## 8. What validation rejects at load

Every file is checked before any step runs, so a typo fails in seconds rather than after minutes of
waiting. Each message names the file and the step. Real examples:

| Mistake | Message |
|---|---|
| unknown step type | `demo.yaml, step 1 (ldap.creat): unknown step type. Available: [db.execute, db.verify, http.request, …]` |
| missing required parameter | `demo.yaml, step 1 (ldap.create): missing required parameter 'dn'` |
| unknown parameter (often a typo) | `demo.yaml, step 1 (ldap.create): unknown parameter 'atributes'. ldap.create accepts: [as, attributes, description, directory, dn]` |
| a reference to a name not bound yet, in `${…}` or `js:{…}` | `demo.yaml, step 1 (ldap.create): references '${usr...}' but nothing named 'usr' has been declared or bound at this point` |
| an expression that doesn't compile | `demo.yaml, step 1 (ldap.create): invalid expression js:{  1 +  }: Unexpected end of file (expression#1)` |
| unknown generator | `demo.yaml: fixture 'user' uses unknown generator 'random-person'. Available: [random-user]` |
| a malformed `wait:` | `demo.yaml, step 1 (ldap.verify): invalid 'wait': Unknown duration unit 'x' in '30x'. Use s, m or h.` |
| `wait:` on an action | `demo.yaml, step 1 (ldap.create): 'wait' is only valid on assertions, and this step is an action` |
| an assertion in `cleanup:` | `demo.yaml: cleanup entry 1 (ldap.verify): cleanup entries must be actions; ldap.verify is an assertion and tears nothing down` |
| `as:` (or `wait:`) in `cleanup:` | `demo.yaml: cleanup entry 1 (ldap.delete): 'as' is not allowed on a cleanup entry` |
| a `description` that isn't text | `demo.yaml, step 2 (roles.grant): 'description' must be text` |
| a `description` that is a `js:{…}` expression | `demo.yaml, step 2 (roles.grant): 'description' must be text; js:{ … } is not allowed here` |
| missing `name` | `demo.yaml: 'name' is required` |
| a `check:` that isn't `js:{ … }`, or an empty list | `demo.yaml, step 1 (http.verify): 'check' must be js:{ … } expressions; got "status is 200"` |
| an entry with two step types, or no map | `demo.yaml: step 2 must be a map with exactly one step type, …` |
| a scenario with no steps | `demo.yaml: a scenario needs at least one step` |
| an `as:` that isn't a plain name | `demo.yaml, step 1 (ldap.create): 'as: ${x}' is not a valid name — as: must be a literal identifier …` |
| a `set:` or `as:` name already bound | `demo.yaml, step 3 (ldap.create): as: 'user' shadows an existing name — 'user' is already bound by a fixture, an earlier as:, or an earlier set: entry` |
| a fixture, `set:` or `as:` named like a list function | `demo.yaml, step 2 (set): set: 'containsAll' is a built-in helper name; choose another` |
| a `set:` with nothing to bind | `demo.yaml, step 1 (set): a set: step needs at least one name to bind` |
| `set:` in `cleanup:` | `demo.yaml: cleanup entry 1 (set): set: is not allowed in cleanup — nothing runs after cleanup to read a binding` |
| an expression nested too deeply to compile | `demo.yaml, step 1 (ldap.create): invalid expression js:{ … }: it is nested too deeply` |
| a file name that would leave its folder | `demo.yaml, step 1 (file.write): 'file: ../hr.csv' is not a plain file name: it must not contain /, \, :, .. or leading or trailing blanks, because a file stays inside its named folder` |
| a pattern where one exact file is needed | `demo.yaml: cleanup entry 1 (file.delete): 'file: *.csv' is a pattern; this step needs one exact file name` |

Some mistakes can only be found when the step runs: a misspelled property on a bound name
(`${user.userid}`), a value of the wrong shape (`expect` as text instead of a map), or a DN the
directory rejects. Those fail the step with a message naming the cause.

## 9. Results

Each run writes a JSON results file in `idm-test-scenarios/target/`:

| File | Written by |
|---|---|
| `scenario-results.json` | `YamlScenarioTest` (the embedded run) |
| `real-environment-results.json` | `RealEnvironmentScenarios` and `ContainerScenarios` |
| `multi-directory-results.json` | `MultiDirectoryScenarioTest` |

Each record is one scenario: a single-test file, or one test case of a group file. A test case's
record also has `group` (the group's name) and `testCase` (the case's name), and each of its steps
has `section`: `setup` for a step from the group's or the case's setup, `steps` for the case's own.
Single-test files have none of these three fields, so their records are unchanged.

**The HTML report.** Beside each results file, the run writes a report you can open in any
browser, attach or e-mail: `scenario-report.html`, `real-environment-report.html` or
`multi-directory-report.html`. It is one file with nothing loaded from outside, and it is
rewritten after every scenario, so an interrupted run still has one.

- **Header:** the runner, start time, duration, active profiles, the `-Dscenario` filter, and the
  endpoints the selected scenarios use. User names and passwords in URLs are removed, and
  credential-looking URL parameters are shown as `***`.
- **Summary:** scenarios, passed, failed, findings, setup problems, time in scenarios (the sum of the scenario durations); Expand all, Collapse all, Only failed.
- **Each scenario:** open when it failed. Each step shows its description, duration (attempts and
  time waited for `wait:` steps), message and parameters; cleanup entries follow with their
  status. A failed step or cleanup entry carries a **Finding** (amber) or **Setup problem** (red)
  badge; see *Findings and setup problems* below. Parameter values under keys containing `password`, `passwd`, `pwd`, `secret`, `token`,
  `authorization`, `credential`, `apikey`, `api_key`, `api-key` or `cookie` (matched anywhere in the
  key, case-insensitive, at any depth) are shown as `***` in the report, and written as `***` in the
  JSON results too, in steps and cleanup entries alike.
  Masking by name also hides, by value (`****`), every value under a key that ends with one of
  these words (not `passwordRequired` or `tokenType`), including inside a response, entry or rows
  a step captured with `as:`, every `random-user` password, the text and result of every `encrypt(…)` call, and a login target's
  token and login password, wherever they appear, also JSON-escaped (a `"` or `\` in a password
  appears as `\"` or `\\` in JSON text): a password sent under an ordinary key such as
  `newValue` is masked too. Any other secret written into a description, a message, or a value under
  an ordinary key appears as written — keep secrets in target and database settings.
- **Group files:** the test cases of a group appear together under the file, with a passed /
  failed / total summary for the group; steps that came from a setup carry a **setup** tag.
- **Printing** or saving as PDF expands every scenario.

**Evidence.** Under each step the report shows what the step sent and received, in an
**Evidence** section that is open on a failed step. The JSON results hold the same evidence under
the step's `evidence` key (`"kind": "http"`, `"sql"` or `"ldap"`).

| Step | Evidence |
|---|---|
| `http.request`, `http.verify`, `rest.request`, `rest.verify` | method, URL, request headers and body, status, response headers and body, time; on a connection error, the request and the error |
| `roles.grant`, `roles.revoke`, `resources.grant`, `resources.revoke` | the endpoint, the `SOAPAction`, the request and response envelopes, the status and the time, shown like an HTTP exchange; on a SOAP fault, the fault envelope; when the service could not be reached, or answered with an error that is not a SOAP message, the request and the error |
| `db.verify` | the SQL, its parameters and the rows returned |
| `db.execute` | the SQL, its parameters and the number of rows changed |
| `ldap.create`, `ldap.update` | the DN and the attributes written; a password as `unicodePwd: ***`, and the `userAccountControl` written |
| `ldap.delete` | the DN, and that the entry was absent when there was none |
| `ldap.verify` | with `expect`, `enabled` or `login`, every attribute read (passwords never), and a check for each, `login` saying how it ended and which wrong-password attempt it was; with `exists`, whether the entry was there; that the entry was absent when there was none. With `find:`, the search that found the entry, or that found none |

- **Last attempt only:** a step with `wait:` keeps the evidence of its last attempt.
- **Nothing sent, nothing shown:** a malformed parameter or an unknown target, database or
  directory records no evidence, nor does a cleanup entry.
- **Masking**, before anything is recorded, using the same names as the parameter masking above:
  headers with such names (`Authorization`, `Cookie`, `Set-Cookie`, `X-Api-Key`, …); values under
  such keys in JSON bodies; such elements and attributes in XML or SOAP bodies (including CDATA and
  child elements); such `name=value` pairs in form bodies; `Location` and `Content-Location`
  header values and connection error text (URL credentials and secret query values); such LDAP
  attributes (`userPassword`, `unicodePwd`); database columns with such names; and SQL parameters
  bound to such a column in `INSERT … (cols) VALUES (?, …)` or `col = ?` / `<>` / `!=` / `LIKE ?`.
  Any other SQL parameter is shown as given, so don't put a secret in `params` of a statement
  written another way, and a secret inside free text appears as written. Secrets carried as
  name/value pairs are not masked either, for example an XDS
  `<attr attr-name="nspmDistributionPassword"><value>…</value></attr>` or JSON
  `{"name": "password", "value": "…"}`, because masking goes by the element or key name, not by a
  sibling's value. The Role and Resource service credentials (sent as an HTTP header) are never recorded.
- **Size limits:** bodies are cut at 16 384 characters, at most 20 rows are kept (the report
  says how many more there were), each database value is cut at 1 024 characters, and an LDAP
  attribute shows at most 20 values.

Each scenario record has:
- its source file, status, duration and `description` (null when none)
- every step: its type, its `description` (null when none), the **resolved** parameters
  (values under secret-looking keys written as `***`, as in the report), success, message, and for a waited step the number of attempts and the time waited
- on a failed step, `failureKind`: `FINDING` or `SETUP` (absent on a passing step)
- on a step that waited, `waitHistory`: the attempts whose message changed (the first always), each
  `{attempt, elapsedMillis, message}`, at most 50, messages cut at 300 characters
- on `ldap.verify`, `db.verify`, `rest.verify` and `http.verify`, `checks`: one
  `{name, expected, found, matched}` per comparison, matched ones included; `found` is null when the
  value was absent, and a check under a secret-looking name shows `••••`
- every cleanup entry: its type, its `description` (null when none), resolved parameters (masked the same way), status
  (SUCCEEDED, FAILED or SKIPPED), message, and `failureKind` when it failed
- when the run was stopped during this scenario (the workbench's Stop): `stopped: true` and
  `skippedCleanup`, the cleanup entries that did not run, SKIPPED, with the values they would have
  used

**Findings and setup problems.** Every failure is one or the other:
- **Finding:** the system answered, but not as the scenario expects: a verify mismatch, an action
  the system rejected, an HTTP error from the IdM, a SOAP fault. Failed cleanup entries are findings
  too (something may be left in the lab). A finding is a fact about the lab, not a bug in the
  scenario.
- **Setup problem:** the step could not do its job: the system was unreachable (connection refused,
  timeout before an answer, TLS), the credentials were refused, a parameter was malformed, or an
  unexpected error happened. Fix the settings or the scenario.

The rule comes from the connector's error type: `NETWORK_ERROR`, `TIMEOUT`,
`AUTHENTICATION_ERROR` and `CONFIGURATION_ERROR` are setup problems; every other failure is a
finding. A scenario the workbench's Stop interrupted (`stopped: true`, with no step failed before the
stop) is neither: it counts as stopped, in its own tile of `report.html` ("Stopped") and in the
workbench; one whose step had already failed counts by that failure. `idmtest run` appends
` · finding` or ` · setup problem` to a failed scenario's line, and the
[workbench](../guides/workbench.md) shows findings in amber and setup problems in red.

A failing scenario's summary starts with the file and the step:

```text
provisioning.yaml, step 3 (ldap.verify): ldap.verify expected cn=jdoe,ou=users to be present but it was absent (last observed value after retrying)
```

A step that has a `description` shows it after the type:

```text
demo.yaml, step 3 (roles.grant: "Grant the Finance roles to test.user.179…"): <message>
```

- `(last observed value after retrying)`: the assertion never passed before the timeout; the
  message is the last attempt's result.
- `(not retried: waiting cannot change this)`: the failure can't be fixed by waiting, so the wait
  ended at once.
- If a step failed, it leads the summary, and any FAILED cleanup entries are listed after it.

JUnit's own reports are in each module's `target/surefire-reports/`.

## 10. A worked example

A realistic end-to-end scenario: create the directory entry, request a role, then wait for the SAP
account, the Identity Manager REST view and the directory to show the result, and tear it all
down.

```yaml
name: Provision an employee end to end
description: Create the directory entry, grant a role, and check the SAP account, the IdM REST view and the directory
fixtures:
  user:
    generate: random-user
    values:
      department: Finance
steps:
  - set:
      displayName: "js:{ user.firstName + ' ' + user.lastName.toUpperCase() }"

  - ldap.create:
      description: "Create ${user.userId} in the directory"
      dn: "cn=${user.userId},ou=users"
      attributes:
        cn: ${user.userId}
        sn: ${user.lastName}
        givenName: ${user.firstName}
        mail: ${user.email}
        description: ${displayName}
      as: createdDn

  - roles.grant:
      description: Request the SAP role for the new user
      user: "cn=${user.userId},ou=users,o=data"
      roles:
        - "cn=SAP_USER,cn=Level10,cn=RoleDefs,cn=RoleConfig,cn=AppConfig,cn=User Application Driver,cn=driverset1,o=system"
      reason: Automated provisioning test
      as: assignments

  - db.verify:
      description: Wait for the SAP account to become active
      database: sap
      query: "SELECT status FROM sap_users WHERE username = ?"
      params: ["${user.userId}"]
      expect:
        row: { status: ACTIVE }
      wait: { timeout: 5m, poll: 10s }

  - rest.verify:
      target: idm
      path: "/users/${user.userId}"
      expect:
        status: 200
        body: { department: Finance }
      wait: { timeout: 2m, poll: 5s }

  - ldap.verify:
      dn: "${createdDn}"
      expect:
        mail: ${user.email}
        description: ${displayName}
      wait: true

cleanup:
  - roles.revoke:
      assignments: "${assignments}"
  - ldap.delete:
      description: Remove the test entry
      dn: "${createdDn}"
```

What each part does:

1. **`fixtures`** generates a fresh user; `department: Finance` overrides the generated
   department.
2. **`set`** computes a display name with an expression, bound as `displayName` for later steps.
3. **`ldap.create`** creates the entry. Its DN is **relative to the base DN**, and the DN is
   captured as `createdDn`.
4. **`roles.grant`** requests the SAP role. SOAP steps take **full DNs**: `…,o=data` and the role
   DN here are examples, so replace them with your tree's. The assignment DNs are captured for
   cleanup.
5. **`db.verify`** waits up to 5 minutes for the SAP driver to create an active account.
6. **`rest.verify`** waits for Identity Manager's REST API to show the user in Finance.
7. **`ldap.verify`** checks the entry still carries the mail address and display name, with the
   default wait.
8. **`cleanup`** revokes the role and deletes the entry. If `roles.grant` never ran, its revoke is
   SKIPPED rather than failing.

To run it against your lab, put the file in `scenarios-real/` and configure the `idm` REST target,
the `sap` database, LDAP and the SOAP Role service. See
[Targets and configuration](#7-targets-and-configuration).
