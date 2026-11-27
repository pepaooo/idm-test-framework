# Checking Active Directory

The `ldap.*` steps work with Active Directory in both directions an IdM uses it:

- **AD is a target.** IdM provisions an account into AD; a scenario finds it by `sAMAccountName`,
  checks its attributes, its groups (`memberOf`), that it is enabled, and that the password IdM sent
  logs in.
- **AD is the source.** A scenario creates a complete AD user with a generated password, waits for
  IdM to pick it up and checks the result in IdM; then disables it, enables it or resets its password,
  and checks that IdM reacts.

The step parameters (`find:`, `password:`, `enabled:`, `login:`) are in
[Writing scenarios](../reference/writing-scenarios.md#ldap); the directory settings in the
[configuration reference](../reference/configuration.md#several-directories). This guide is about
proving it works against **your** AD, by hand, with a ready-made check.

## What the automated tests prove, and what they don't

The framework's own tests run these steps against an embedded directory (every build) and against
Samba's Active Directory in a container (when Docker is available). Samba enforces AD's rules for
passwords over LDAPS, account state and login reasons. It is not Windows: your domain's password
policy, lockout policy, certificates and delegated rights can only be proven against your domain.
That is what the check below is for. It never runs in `mvn test`.

## Prepare, once

1. **A test OU**, for example `OU=idmtest,OU=Lab,DC=corp,DC=example`. Every account the check
   creates goes there, and nowhere else.
2. **A service account** with rights delegated on that OU only: create and delete user objects, and
   reset passwords. Don't use a domain administrator.
3. **LDAPS trusted.** If the domain controller's certificate comes from an internal CA, import it:
   `idmtest trust import /path/to/corp-ca.pem`, or `idmtest trust import-server dc01.corp.example:636`
   (see [the runner guide](runner.md#trust-internal-ldaps-and-https-certificates)). Use the host name
   the certificate names.
4. **Your lockout policy.** The check makes one wrong-password attempt on its own throwaway account,
   and any `login:` check makes at most three per step. Make sure your domain locks accounts out after
   more than three (a common policy is five).

## Connect the workspace

In your `idmtest` workspace, add the directory to your profile, for example
`config/application-lab.yml`, and keep the password in `secrets.env`:

```yaml
idm:
  test:
    directories:
      ad:
        type: active-directory
        url: ldaps://dc01.corp.example:636
        base-dn: OU=idmtest,OU=Lab,DC=corp,DC=example
        user-dn: CN=svc-idmtest,OU=Service,DC=corp,DC=example
        password: ${IDM_TEST_AD_PASSWORD}
```

```text
IDM_TEST_AD_PASSWORD=the service account's password
```

The workbench can do the same: on the lab panel, add a directory named `ad` and choose
**Active Directory** as its type. Its **Test connection** binds with the service account.

## Run the check

Copy [`examples/ad-smoke.yaml`](examples/ad-smoke.yaml) into the workspace's `scenarios/` folder,
set `upnSuffix` in it to your domain's UPN suffix, and run it:

```bash
idmtest run --profile lab --scenario ad-smoke
```

Or open it in the workbench and run it there. Before anything connects, the runner refuses the
run if the directory `ad` is missing, still has placeholder settings, has no
`type: active-directory`, or has an `ldap://` URL.

The check:

1. creates `idmtest-EMP<number>` with a generated password, which also enables it;
2. finds it by `sAMAccountName`, and checks it is enabled and its password logs in;
3. disables it, and checks it is disabled;
4. enables it again and resets its password, and checks the new password logs in;
5. checks that a password never set is refused (the one wrong-password attempt);
6. in cleanup, deletes the account, even when a step failed.

The HTML or PDF report is your record that it passed against your AD. Passwords appear nowhere in
it, in `run.log` or in the workbench: they show as `***` or `****`.

Run it again whenever your domain changes: a new password policy, a new certificate, new delegated
rights.

## When it fails

| Message | What it means |
|---|---|
| `the directory refused the password: … check_password_restrictions …` | Your password policy refused the generated password, or the account (AD reports the reason). The generated password has 16 characters with upper and lower case, a digit and a symbol; a stricter policy needs a different one |
| `… needs an encrypted connection — give the directory an ldaps:// URL` | The directory's `url` is `ldap://`. AD takes passwords only over LDAPS |
| `PKIX path building failed` or `No subject alternative names matching …` | The domain controller's certificate isn't trusted, or the URL's host name isn't in it. See *Prepare*, step 3 |
| `insufficient access rights` (`INSUFF_ACCESS_RIGHTS`, `00002098`) | The service account lacks a delegated right on the OU |
| `the account is locked out` | The account hit your lockout policy. The check stops at once rather than try again |
| `found more than one entry with sAMAccountName=…` | The search isn't specific enough; the step names two of the entries it found |

## Limits

- **An old password straight after a reset.** After an administrator resets a password, AD and
  Samba can keep accepting the old one for up to an hour (the "old password allowed period"). So the
  check doesn't assert that the old password is refused, and your scenarios shouldn't either.
- **Groups** are checked on the user (`memberOf`). A group's own `member` list comes back in ranges
  past 1500 members, which the steps don't read.
- **Binary attributes** (`objectGUID`, `objectSid`, `jpegPhoto`) and **Windows dates**
  (`accountExpires`, `pwdLastSet`) can't be read or compared yet (ITF-77).
- **The Global Catalog** (`ldaps://dc:3269`) works for reading; writes go to a domain controller.
- **StartTLS** isn't supported: use `ldaps://`.
