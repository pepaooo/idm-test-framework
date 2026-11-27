# LDAP tests without mocks of our own connector (ITF-66)

Small change. Ticket: ITF-66.

## Why

CLAUDE.md says: "never mocks of our own code". Two test classes break this rule:

- `LdapStepsTest` (idm-test-engine): 21 tests use `mock(EdirectoryConnector.class)` and one uses
  `spy(connector)`.
- `LdapDirectoriesTest` (idm-connector-ldap): one test, included at Jose's request.

A mock answers in the way the test author expected. It can't catch the connector and the steps
drifting apart. The class already starts an `EmbeddedLdapServer`; the mocked cases should use it too.

## Goals

- No Mockito in either class. Every case runs against `EmbeddedLdapServer`, or against a real
  `EdirectoryConnector` aimed at a closed port.
- Each test keeps proving what it proves today, including "the directory was never called" and
  "the entry was read once".
- The closed-port and rejected-bind tests stay as they are.

## Non-goals

- Production code. No step or connector changes.
- Other modules' tests.

## Approaches

- **Embedded server, with a request counter in `EmbeddedLdapServer` (chosen).** This replaces
  `verify(never())`, `times(1)` and `spy` with what the server actually received.
- **A closed port as the "no I/O" proof.** Any I/O would change the message to a connection
  error. That is weaker: it depends on the step checking its read before it validates, and it
  can't count reads. Used only where the mock injected a failure.
- **A hand-written fake `EdirectoryConnector`.** This is still a stand-in for our own code.
  Rejected.

## Design

1. **`EmbeddedLdapServer` (idm-test-utils)** always installs an `InMemoryOperationInterceptor`
   that counts requests.
   - It exposes `requests()`, the total of every request including binds, and `searches()`.
   - Both are `long` and read without resetting. Tests take the difference before and after the
     step, because the server is shared by the whole class.
   - The interceptor must be added before the server starts, which is why it is always on.
2. **`LdapStepsTest`, by what each mock did:**
   - **Bad input refused before I/O** (userPassword refused, bad matchers or lists, add/remove
     shape, secret overlap, unknown directory, no default, and the Spanish shape and list
     messages): run against the class's directory and assert `requests()` did not change.
     - The unknown-directory and no-default cases need two names. They use two connectors on
       the same server.
   - **Directory data** (checks, rendered values, secret masking, mismatch in Spanish, reads
     once): add the entry to the server directly in the test, then remove it.
     - "Reads once" asserts one search and no other request apart from binds.
     - The secret-masking test needs a secret-named attribute, which the standard schema lacks
       apart from `userPassword`. The class's server starts with the standard schema plus a
       `secretAnswer` attribute type (directory string), on an `extensibleObject` entry, through
       the existing custom-schema overload.
   - **Directory failure** ("connection dropped", "boom", and the Spanish frames): use a
     connector on `ldap://localhost:1`.
     - The tests check the step's own frame, and that the rest of the message is the
       connector's text, unchanged. This follows `testConnectorFramesRenderInSpanish`.
   - **Choosing a directory** (`directory:` selects; default used; directory suffix in
     Spanish): two embedded servers.
     - The selected one has the entry, or gets it after create.
     - The other one received no requests.
   - **Refused update reads once** (today's spy): count searches on the server, and assert no
     modify.
3. **`LdapDirectoriesTest.testOfConnectors`:** real
   `new EdirectoryConnector(new LdapTemplate(new LdapContextSource()))` instances. The test only
   checks the lookup and never connects. `testOfTemplates` already does this.
4. Drop the Mockito imports from both classes. Leave Mockito in the poms if other tests use it.

## Left to the builder

- Helper names: adding a test entry, the request delta, the second server's lifecycle.
- The exact count a step makes, for example whether a lookup is a single search. Confirm it
  against the server, then pin it.
