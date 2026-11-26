# Variable hints for names with a dash (ITF-28)

Small change. Ticket: ITF-28.

## Why

The guards' messages, and the workbench's lab settings, name the environment variable that sets
a property. `RealEnvironmentGuards.variableFor` forms it by upper-casing the property, removing
`-` and turning `.` into `_`. Guard 4's REST and directory hints build the same form by hand.

Checked against Spring Boot 4.1.1's binder, with the key also defined in YAML (which the guards
require):

| Variable for `idm.test.rest.my-app.base-url` | Effect |
|---|---|
| `IDM_TEST_REST_MYAPP_BASEURL` (today's hint) | sets `my-app`, and adds a second entry `myapp` |
| `IDM_TEST_REST_MY_APP_BASE_URL` (every `-` and `.` to `_`) | sets `my-app`, nothing else |
| `IDM_TEST_REST_MY_APP_BASEURL` (mixed) | sets nothing |

OAuth registrations behave the same. The ticket's claim that today's hint sets nothing is wrong;
the real defect is the stray entry. It applies today: database `oracle-hr`. Following the
in-memory refusal's `IDM_TEST_DATABASES_ORACLEHR_JDBCURL` also builds an `oraclehr` pool.

## Goals

- A property whose map key contains `-` gets the all-underscores variable, which sets that key
  and creates no other entry.
- Every other property keeps today's variable, so existing hints and docs stay right.
- Guards and workbench agree, through the one `variableFor`.
- A test fails if a Spring upgrade stops binding the all-underscores form.

## Non-goals

- Suggesting the variable the YAML already references (`HR_DB_URL`). Bigger change; rejected
  as option C.
- Workspace files the workbench already wrote with the old names. A `${…}` reference is an exact
  lookup, so those keep working.

## Approaches

- **A. All-underscores form for dashed keys.** Chosen by Jose.
- **B. Keep today's names, document the stray entry.** Leaves the stray entry.
- **C. Name the variable the YAML references.** Guards see only resolved values; still needs A
  or B for unmapped properties.

## Design

1. `variableFor(property)`: if any segment except the last contains `-`, return the property
   upper-cased with every `-` and `.` replaced by `_`. Otherwise, today's form.
   `idm.test.ldap.user-dn` → `IDM_TEST_LDAP_USERDN` (unchanged);
   `idm.test.databases.oracle-hr.jdbc-url` → `IDM_TEST_DATABASES_ORACLE_HR_JDBC_URL`.
2. Guard 4's REST (`_BASEURL`) and directory (`_URL`) hints call `variableFor` instead of
   building the name.
3. Tests: `variableFor` cases above; guard messages for a dashed REST target, directory,
   database and OAuth registration; a binder test that the hinted variable sets the dashed key
   and adds no entry. The existing `IDM_TEST_REST_MYAPI_BASEURL` assertion becomes
   `IDM_TEST_REST_MY_API_BASE_URL`.
4. `scenarios-real/README.md`: one sentence on the form for names with a dash.

Cost: the all-underscores form is Spring's older ("legacy") environment mapping, present since
Boot 2.0 but not in the reference docs. The binder test turns its removal into a build failure.

Left to the builder: where the binder test lives (it needs Spring Boot on the test classpath).
