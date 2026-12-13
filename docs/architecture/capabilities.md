# Capability baseline

Reviewed on **2026-09-25** against Git revision `fb35547c76bfecc0c4b4ca1c7fe71b81745d0729` (after ITF-23). The first baseline was taken on 2026-09-15 at `104e388`; rows changed since then say which ticket delivered them.

**Implemented** means supported by inspected source; execution evidence is recorded separately below. **Approved target** means described by the approved engine design but absent from the current adapter. **Future** means deferred and not delivered. These labels do not claim readiness for a real IdM deployment.

## Capabilities

| Capability | Implementation status | Approved intent | Source evidence | Limitation |
|---|---|---|---|---|
| Java scenario authoring | Implemented | Keep explicit Java workflows alongside YAML | [Java scenarios][scenarios], [test base][base] | Embedded examples simulate provisioning; they do not run a real IdM engine |
| YAML discovery and execution | Implemented | Consultants author data files | [JUnit adapter][adapter] | Discovers sorted `.yaml` files directly in the classpath directory; `-Dscenario=<glob>` selects files (ITF-13). No standalone CLI or packaged-JAR discovery guarantee. A complete authoring reference, checked against the step registry by a test, is in docs/reference/writing-scenarios.md (ITF-10) |
| Test groups (several test cases in one file) | Implemented (ITF-79) | Cover an application's whole lifecycle in one file, each case independent | [group loader][group-loader], [group example][group-example], [design][group-design], [ADR 0010][adr-0010], [guide](../guides/scenario-authoring.md#test-groups-several-test-cases-in-one-file) | `tests:` replaces top-level `steps:` (never both); shared `fixtures`, `setup` and `cleanup`; a case may replace fixtures by name and the whole setup (`setup: []` for none); group cleanup is kept and entries whose names the case never bound are SKIPPED. Expanded into ordinary scenarios when the file is read, so the engine is unchanged. Each case runs alone or with others by `file-glob#case-glob` (JUnit `-Dscenario`, `idmtest run` and `validate --scenario`, the workbench); a pattern that matches nothing fails. A problem in one case fails that case only; a broken file or group fixture fails the file. Counts, JUnit tests, HTML/PDF reports (per-group summary) and the workbench tree work per case; `results.json` adds `group`, `testCase` and a step `section` for group cases only. No state shared between cases, no setup once per group, no data tables |
| YAML action `ldap.create` | Implemented and registered | Create LDAP users | [Create step][create], [adapter][adapter] | DN is relative to configured base; directory schema still constrains attributes |
| YAML assertion `ldap.verify` | Implemented and registered | Assert directory attributes, or existence, with optional polling | [Verify step][verify] | Exactly one of `expect` or `exists`; presence checks do not constitute full nested schema validation. Multi-valued attributes compare as sets in any order, with `contains`/`excludes` and DN-aware values (ITF-38); `ldap.create`/`ldap.update` write lists as several values; count, matches and ignoreCase matchers, and add/remove of single values in ldap.update (ITF-39) |
| Several LDAP directories | Implemented (ITF-34) | Check provisioning into more than one directory (eDirectory, Active Directory, …) | [LdapDirectories][ldap-directories], [LDAP steps][steps] | `idm.test.directories.<name>` and `directory:` on `ldap.*` steps, with a default directory; the older `idm.test.ldap` block is `default`. `ldap.create` takes `objectClass` |
| Active Directory accounts | Implemented (ITF-33) | Check what IdM provisions into AD, and drive AD as IdM's source | [LDAP steps][steps], [EdirectoryConnector][ldap], [Samba AD test][ad-container] | `type: active-directory` on a directory; `find:` by attribute on `ldap.verify`/`ldap.update`/`ldap.delete` (any directory, exactly one match); `password:` (`unicodePwd`, LDAPS only) and `enabled:` (the disabled bit of `userAccountControl`) on create/update; `enabled:` and `login:` on `ldap.verify`, at most 3 wrong-password refusals per step across retries; AD login reasons in words; `random-user` `password`, masked by value everywhere. Proven against Samba AD in an optional container test (not Windows: policy and lockout details differ), plus a manual check for your own AD ([guide][ad-guide]). Binary attributes, `objectGUID`/`objectSid` and FILETIME dates are ITF-77; no paging, no range reads of large groups |
| YAML LDAP, database and SOAP steps | Implemented and registered (ITF-8, ITF-9) | `ldap.update`, `ldap.delete`, `db.execute`, `db.verify`, `roles.grant`, `roles.revoke`, `resources.grant`, `resources.revoke` | [Step sources][steps], [adapter registry][adapter] | `db.verify` is retryable; the others are actions. Database steps run raw SQL against named databases. Set checks (has these, lacks those, exactly these) are written in the query; the authoring guide has recipes (ITF-41) |
| YAML file steps | Implemented and registered (ITF-73) | Drop a CSV for the NetIQ Delimited Text driver and check the files it writes | [File steps][file-steps], [ITF-73 design][files-design] | `file.write`, `file.verify` (retryable), `file.delete` over named folders (`idm.test.files.<name>`) with declared access; never a path in a scenario. `file.verify` reads the newest matching file modified since the scenario started, selects rows with `where:` and asserts `rowCount`/`row` as `db.verify` does. Writes are temp-then-atomic-rename and never overwrite. Local folders and mounted shares only (no SFTP/SMB); one CSV section per file, no fixed-width files. The default suite proves the steps against a scratch folder, not against a real driver |
| YAML command steps | Implemented and registered (ITF-74) | Start a driver with `dxcmd`, wait until it reports running, run a site script | [Command steps][exec-steps], [ITF-74 design][exec-design], [ADR 0008][adr-0008] | `exec.run` (exit code in the definition's `exit-codes`, else a finding) and `exec.verify` (retryable; `exitCode`, `stdout`, `stderr` with `equals`/`contains`/`matches`/`ignoreCase`, output compared with `\r\n` as `\n`) over commands registered by name under `idm.test.commands`; a scenario passes only declared parameters, each matching its pattern in full, and never writes a command line. A definition with `host:` runs on a Linux host over SSH (ITF-75, [ADR 0009][adr-0009]): pinned host key, password or key from `secrets.env`, arguments quoted for POSIX `sh` after a per-host quoting check, remote `timeout`, and Stop ending the remote process; its approval covers the host. No shell here, no stdin, no interactive commands, no Windows hosts. A command runs only once its definition is approved on the machine (`~/.idmtest/command-approvals.json`, by SHA-256 of the definition as written); the JUnit real-environment runner refuses every command. The default suite and CI (Linux, Windows, macOS) prove the steps with `java -version`, not against a real driver |
| YAML REST steps | Implemented and registered (ITF-9) | `rest.request`, `rest.verify` against named targets | [Step sources][steps] | JSON bodies only; every HTTP status is data, and `rest.verify` asserts it. Redirects are not followed |
| YAML `http.request` | Implemented and registered (ITF-22) | Raw string request and response, so REST and SOAP use one step | [HTTP step][http-step], [ITF-22 design][http-design] | Named target plus path only; never fails on HTTP status. `http.verify` checks a response with JavaScript conditions, retryable with `wait:` (ITF-24); checks read the parsed JSON (`response.json`) and XML or SOAP body (`response.xml`, ITF-25); checks can use containsAll, excludesAll and sameMembers, which say what was missing when false (ITF-41) |
| YAML `set` | Implemented engine keyword | Bind derived variables | [Engine][engine], [validator][validator] | Bindings are processed in declaration order; duplicate/shadowing names are rejected by validation |
| YAML `as` | Implemented engine parameter | Capture successful step output | [Engine][engine], [steps][create] | Create captures a DN string; `ldap.verify` captures every attribute except `userPassword` from the same read the check used, with a list for a multi-valued attribute. Requested null captures fail |
| YAML step descriptions | Implemented (ITF-35) | Explain each step in results and failure messages | [Engine][engine] | Optional `description:` on every step and cleanup entry; text with `${…}` resolved, no `js:{}`; recorded per scenario, step and cleanup entry in the JSON results and quoted in failure summaries |
| HTML report | Implemented (ITF-36) | Read and share a run's results | [HtmlReportWriter][report], [ScenarioSupport][support] | One self-contained file per run beside the JSON results, rewritten after each scenario; header with runner, profiles, filter and sanitised endpoints; failed scenarios open; secret-looking parameters masked. Per-step evidence for HTTP/REST, SQL and LDAP steps, masked and size-limited, in the report and the JSON (ITF-37), for the SOAP role and resource steps (ITF-40), and for the file steps, by folder name (ITF-73), and for the command steps: the command line as started and its output, masked (ITF-74) |
| PDF evidence reports | Implemented | Hand over a run's evidence as a file, on demand | [PdfReportWriter][pdf-report], [RunFolder][run-folder], [design][pdf-design] | `idmtest report <run-folder> --pdf summary\|detailed` and, in the workbench, a Download PDF menu and a Runs view of every earlier run. The summary has the header, totals and a line per scenario; the detailed PDF adds steps, evidence and cleanup. Built from `results.json` plus the new `run.json` (an older folder reads with "Not recorded" fields); masked as the HTML report; DejaVu fonts embedded; `en` or `es`; A4 portrait with page numbers. Never written by a run and never into `reports/` by the workbench. Plain PDF, kept PDF/A-ready, not validated as PDF/A |
| Report language | Implemented (ITF-46) | Read the report and messages in English or Spanish | [Messages][messages], [ReportLocale][report-locale], [catalogs][catalogs] | `en` (default) or `es`, from `idm.test.report.locale`, then `IDM_TEST_LOCALE`, then `-Didm.test.locale`; any other value stops the run. Translates report labels, evidence, step, engine, validation and runner messages, and JUnit failure text; the JSON keeps the English `message` and adds `messageKey`/`messageArgs`. Author-written text, external-system errors, logs, step types and YAML keys stay as they are; a few framework texts are still English (see configuration.md) |
| Fixtures | Implemented | Generate or supply scenario data | [Fixture factory][fixtures] | Only `random-user` is registered; `values` are literal overrides, not evaluated expressions |
| `${path}` interpolation | Implemented | Resolve fixture/variable properties | [Interpolator][interpolator] | Traverses maps by dot-separated keys and substitutes strings; it is not JavaScript or typed object capture |
| Whole-value `js:{ ... }` expressions | Implemented | Compute values without connector or host access | [Evaluator][evaluator], [conversion][conversion], [expression tests][expression-tests] | Plain Rhino ES6 (interpreted mode), no host objects; three global list functions (`containsAll`, `excludesAll`, `sameMembers`) implemented in Java, outside the instruction budget, whose notes explain a false check (ITF-41); result must convert to plain values. Regex literals containing structural characters can confuse the outer expression parser |
| Expression restrictions | Implemented controls and tests | Deny Java classes and bound execution | [Evaluator][evaluator], [conversion][conversion] | Default instruction threshold 100,000; recursion depth 700 frames; conversion depth 100, array length/node budgets 1,000,000. These are not a process isolation or hard wall-clock/memory guarantee |
| Up-front validation | Implemented | Find mistakes before long-running steps | [Validator][validator], [adapter validation tests][adapter-tests] | Compiles expressions without evaluating them, and checks the root names they read (ITF-21). Misspelled nested properties and parameter types are caught only at run time; a result containing `undefined` is then an error (ITF-20) |
| Assertion waiting | Implemented | Retry assertions until success or timeout | [Engine][engine], [WaitSpec][wait], [TestExecutor][executor] | Parameters resolve once before polling, except `http.verify`'s `check`, which is evaluated on every attempt against the response (reading scenario names as they were when the step started); actions cannot declare `wait`. Failures waiting cannot change (malformed assertions, unknown targets or databases, credentials the token server rejected or that are misconfigured) end the wait at once (ITF-26). Duration parsing does not enforce positive values |
| First-failure behavior | Implemented | Stop later steps and return diagnostics | [Engine][engine], [engine tests][engine-tests] | Handles runtime exceptions on normal execution paths; does not promise recovery from JVM termination or all `Error` conditions |
| YAML cleanup | Implemented | Run an author-written top-level `cleanup:` block after `steps:`, pass or fail | [Engine][engine], [ITF-19 design][cleanup-design] | No step registers undo; cleanup is explicit YAML. Each entry is SUCCEEDED, FAILED or SKIPPED (unbound capture); a FAILED entry fails the scenario and is reported in structured results |
| Java cleanup | Partially implemented | Test base tracks created resources | [Test base][base] | LDAP/database cleanup exists; role cleanup currently logs intent rather than revoking roles. It is separate from the YAML `cleanup:` block |
| Structured results | Implemented | Separate execution from rendering | [Result model][results], [JSON writer][writer], [adapter][adapter] | JSON masks resolved parameters under secret-looking keys (`***`, at any depth, as the report does); retries expose attempts/time and message rather than a separate last-observation field |
| JUnit integration | Implemented | IDE/Maven execution and test reports | [Adapter][adapter], [parent POM][pom] | One dynamic test per filename; adapter writes accumulated JSON after each result. Result-file I/O failure can still fail the test |
| LDAP Java connector | Implemented | LDAP CRUD and verification | [EdirectoryConnector][ldap] | Tested substrate is embedded UnboundID with selected eDirectory-like schema additions, not complete vendor equivalence |
| JDBC Java connector | Implemented | Named databases, raw SQL, verification | [MultiDatabaseConnector][db], [DB configuration][db-config] | Embedded H2 tests do not establish Oracle/PostgreSQL production compatibility |
| REST Java connector | Implemented | Spring client with thin operations and IdM helpers | [IdmRestConnector][rest], [REST client configuration][rest-config] | JDK `HttpClient` pinned to HTTP/1.1 (ITF-22), shared by production and tests; default 10 s connect and 30 s overall read deadline; each target's `connect-timeout`/`read-timeout` apply (one client per distinct pair, ITF-43) |
| REST authentication | Implemented (ITF-23, ITF-78) | Authenticate from target settings, never from scenario YAML | [RestAuthenticator][authenticator], [ITF-23 design][auth-design], [ITF-78 design][login-design] | Basic, OAuth2 client credentials, or (ITF-78) a token from a login endpoint (`login:` block: token from a header or a JSON body path, renewed once when a proven token gets a `relogin-on` status, a 401 on an unproven token refuses the target for the run). Also through Spring Security's authorized-client manager (cached tokens), or none. A step's own `Authorization` header wins. A token server's 401 is reported as `401 Unauthorized` without its OAuth error code (Spring's default handling). Token-failure messages quote Spring's cause with the client secret and URL credentials masked and the length capped at 300 characters; a malformed token-uri is a configuration error (ITF-27) |
| Delimited file connector | Implemented (ITF-73) | Named, access-controlled folders and delimited text | [DelimitedFileConnector][file-connector] | Apache Commons CSV; names stay inside their folder (separators, `..`, roots and symbolic links leading out are refused; reading never follows links); messages and evidence name the folder, never its path. The real-environment guards check folders without creating anything; the workbench's connection test writes and deletes a probe file in a write folder |
| Command connector | Implemented (ITF-74) | Run a registered command safely | [CommandConnector][exec-connector] | `ProcessBuilder` argument list, never a shell; a parameter fills only an argument that is exactly `{name}`; timeout or a run's Stop ends the process and its descendants; stdout and stderr read on their own threads, capped; on Windows batch files and arguments with `"` are refused. On a host: Apache MINA SSHD, one SSH session per run, proven against an in-process server and a real OpenSSH container (ITF-75). Arguments are visible in the process list while a command runs; evidence masks secret options, secret-named parameters and known secret values |
| SOAP roles | Implemented | WSDL-based role assignment/removal | [Role connector][roles] | Uses generated JAX-WS stubs, not WebServiceTemplate. Sends HTTP basic authentication when `idm.test.soap.username`/`password` are set (ITF-23); `connection-timeout`/`read-timeout` applied (ITF-43) |
| SOAP resources | Implemented Java connector | Resource grants/revokes | [Resource connector][resources], [resource tests][resource-tests] | Conditional on `idm.test.soap.resource-url`; used by `resources.grant`/`resources.revoke`; no default resource endpoint; basic authentication as for roles |
| Dedicated `idm-connector-idm` module | Placeholder | Potential IdM-specific composition | [Module POM][idm-pom] | No main Java sources; existing IdmRestConnector belongs to the REST module |
| Convert existing Java scenarios to YAML | Implemented (ITF-5) | Migrate suitable workflows while retaining Java tier | [Scenario corpus][corpus], [conversion findings][findings] | 21 YAML scenarios (22 with ITF-73's file round trip); the Java workflows remain alongside them |
| Configuration profiles | Implemented templates | Environment-specific settings | [application.yml][config] | `dev`, `test`, and `prod` documents exist. They contain example endpoints, not verified deployed environments |
| Embedded scenario environment | Implemented | Run without Docker or vendor systems | [Test base][base], [schema initializer][schema] | Test base forces `test` profile and dynamically overrides LDAP/role SOAP endpoints; schema initializer targets `test-db`. Spring Boot's own DataSource is excluded (ITF-32); TestSchemaInitializer alone creates the test-db schema |
| Container execution | Implemented, optional (ITF-14) | Run the corpus against real protocol servers | [ContainerScenarios][containers] | OpenLDAP, PostgreSQL and WireMock via Testcontainers; needs Docker and is not part of the default suite. Starts no embedded LDAP or WireMock server (ITF-17) |
| Real-environment runner | Implemented (ITF-12, ITF-15, ITF-23) | Run author scenarios against a real lab | [RealEnvironmentScenarios][real], [its README][real-readme] | Guards refuse a run that would test nothing real, checking only what the selected scenarios use (ITF-30): the embedded profile, an empty directory, and for used repositories an unset or placeholder LDAP/SOAP URL, REST target, database or credential, an in-memory database, or placeholder LDAP bind credentials (ITF-31). Unused repositories are never contacted; no embedded LDAP or WireMock server is started (ITF-17), and Spring Boot creates no embedded H2 database of its own (ITF-32). Database pools open on first use — except the embedded `test-db` (in-memory H2 by default), which is always opened at startup because the scenarios module's schema initializer recreates its schema there, so never point `test-db` at a real database. **Not yet exercised against a real Identity Manager**. It keeps no command approvals, so it refuses every scenario with an `exec.*` step (ITF-74) |
| Runner | Implemented (ITF-55) | Run YAML scenarios from a user-owned workspace, without Maven or an IDE | [Runner][runner], [runner design][runner-design], [guide][runner-guide] | `idmtest init`, `validate`, `run` and `commands list|approve|revoke` (per-machine approval of registered commands, ITF-74) over `scenarios/`, `config/application-<profile>.yml` and `secrets.env`; results JSON, HTML report and `run.log` per run; PostgreSQL, Oracle and SQL Server drivers built in, others from `drivers/`; per-OS ZIPs with a Java 25 runtime built by CI, not signed or published. Not yet exercised against a real Identity Manager |
| Workbench | Implemented (ITF-56) | Edit, validate, connect, run and read findings in one browser screen, on the runner's workspace | [UiCommand][ui], [workbench design][workbench-design], [guide][workbench-guide] | `idmtest ui` on `127.0.0.1` only, behind a per-session token then a per-port `HttpOnly`/`SameSite=Strict` cookie; Host, Origin and Sec-Fetch-Site checked. Start page (recent, create through `InitCommand`, open); Monaco YAML editor with a schema generated from the registered step types and live `ScenarioValidator` problems; explicit Save with a version check (409 on a file changed on disk), browser drafts (not kept for files with a plain-text password), a read-only second tab with Take over; workspace-scoped calls name their workspace (`X-Idmtest-Workspace`, 409 `ui.workspace.switched` when another tab has opened another one); lab panel writing `config/application-<p>.yml` and `secrets.env` with connection tests, a searchable connection list, per-profile connection labels and Delete connection for unused profile-owned blocks; New profile from the commented init template; runs through the same `RunService` as `idmtest run`, live over Server-Sent Events, immediate Stop without cleanup; finding panel and Copy finding. English and Spanish, light and dark. One user, one machine; no Git features (ITF-57). Workbench runs keep Spring web/security DEBUG out of `run.log`. A stopped scenario counts as stopped (its own count, the warning !); it never changes the tree's last-result badge. Not yet exercised against a real Identity Manager. Registered commands are read-only lab entries (`command:<name>`) with **Approve on this machine** (by the hash shown; 409 when the definition changed), a ⚙ tree marker and a pre-run notice; an unapproved command blocks the runs that use it (ITF-74) |
| Failure kinds | Implemented (ITF-56) | Tell a finding (the lab answered, not as expected) from a setup problem (unreachable, credentials refused, invalid scenario or settings) | [ScenarioResult][results], [HTML report][report] | Recorded per failed step as `failureKind` in the results JSON, from the connector's `ErrorType`: `NETWORK_ERROR`, `TIMEOUT`, `AUTHENTICATION_ERROR`, `CONFIGURATION_ERROR`, malformed parameters and unexpected errors are setup problems; everything else, and failed cleanup entries, are findings. Shown in the report, on `idmtest run`'s console and in the workbench (amber vs red) |
| Encrypted values and password rules | Implemented (ITF-78) | Send a password the way an API wants it, generated to the system's rules | [ITF-78 design][login-design], [login-token APIs guide](../guides/login-token-apis.md) | `encrypt('<key>', text)` in any expression: AES/GCM, Base64(nonce ‖ ciphertext ‖ tag), keys from `idm.test.encryption.<name>`; fixture `password:` rules inline or by policy (`idm.test.password-policies.<name>`). Text, result, key and generated password are masked by value; unknown keys and policies are refused before the run |
| Frontend for other users | Future / deferred | Shared server deployment | [ADR 0007][adr-0007] | Several users, sign-in and shared credentials are ADR 0007 Part 3b; Git collaboration is Part 3a (ITF-57) |
| Parallel scenarios and scenario includes | Future / deferred | Explicitly outside current increment | [Design non-goals][design] | Do not infer support from JUnit capabilities |

## Reconciled differences

1. **Orchestration:** the original Java-only principle is scoped to Java tests. YAML scenarios explicitly list their execution order; expressions compute values and steps invoke connectors. This amendment is recorded in design §10.
2. **Expressions:** README's ITF-7 future-work wording is stale. Expressions, `set`, and `as` are present, including in the demonstration scenario. The later implementation plan deliberately removes the helper object proposed in the design; ITF-41 adds only three global list functions.
3. **Runtime independence:** engine main sources do not import Spring; the module still depends on Spring-using core/connector libraries transitively. [The architecture test][independence] checks imports, not a Spring-free dependency graph.
4. **SOAP technology:** current connectors use generated Jakarta/JAX-WS ports. Original WebServiceTemplate examples describe an earlier design.
5. **REST location and authentication:** the REST connector is implemented in `idm-connector-rest`. Since ITF-23 it authenticates from target settings (basic or OAuth2 client credentials) through Spring Security, with no custom token code.
6. **Test environment:** missing required connector beans fail setup instead of silently skipping scenarios. Embedded infrastructure replaces old fixed-port assumptions.
7. **Profiles:** profile templates actually exist, including `IDM_TEST_PROFILE` activation in the YAML. They do not move `BaseIntegrationTest` to real services; `RealEnvironmentScenarios` is the runner for that, and it refuses profile values that are still placeholders.
8. **Cleanup:** YAML teardown (ITF-19) is an explicit, author-written `cleanup:` block, not inferred undo; a FAILED cleanup entry fails the scenario. Java role cleanup is a placeholder. Neither supports a blanket guarantee that all external side effects are removed.

The maintained [specification](../reference/specification.md) incorporates these findings. The README, configuration and running guide have been updated to use the same baseline. Historical design documents retain their original intent.

## Verification evidence

Executed on **2026-09-25** at `fb35547` with `./mvnw clean test` on macOS (the review machine's default JDK was 25; the build targets Java 21). The full reactor completed successfully:

| Module | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| Core | 34 | 0 | 0 | 0 |
| Utils | 51 | 0 | 0 | 0 |
| LDAP | 18 | 0 | 0 | 0 |
| Engine | 302 | 0 | 0 | 0 |
| Database | 21 | 0 | 0 | 0 |
| REST | 36 | 0 | 0 | 0 |
| SOAP | 18 | 0 | 0 | 0 |
| Scenarios | 111 | 0 | 0 | 0 |
| **Total** | **591** | **0** | **0** | **0** |

Counts come from module-local `target/surefire-reports/TEST-*.xml`, not README badges. All 20 corpus scenarios passed (`scenario-results.json` has no FAILED entry), and `ContainerScenarios` passed 20/20 against Docker on the ITF-23 branch. No real IdM or external application environment was tested.

The 2026-09-15 baseline (320 tests, JDK 21.0.11) recorded that sandboxed runs could fail Mockito/Byte Buddy agent attachment in the core context test; running outside the sandbox passed without code changes.

### Documentation example checks (2026-09-15 baseline)

The documented `YamlScenarioTest` command passed on Java 21 on 2026-09-15. The overview/specification's identical minimal YAML example was also inserted temporarily into the scenario resources and executed successfully alongside the bundled example; the temporary source and copied resource were then removed. The Java authoring excerpt is taken from the full-suite-tested provisioning workflow. Illustrative external configuration and slide excerpts are labeled as such, not presented as standalone runnable tests.

All five diagrams rendered from their Mermaid sources. The eight-slide PowerPoint passed package/layout/import checks; the slides and PDF pages were visually reviewed. No production source or test implementation changes were needed.

[adapter]: ../../idm-test-scenarios/src/test/java/com/idm/test/scenarios/engine/YamlScenarioTest.java
[adapter-tests]: ../../idm-test-scenarios/src/test/java/com/idm/test/scenarios/engine/YamlScenarioValidationTest.java
[base]: ../../idm-test-scenarios/src/test/java/com/idm/test/scenarios/base/BaseIntegrationTest.java
[scenarios]: ../../idm-test-scenarios/src/test/java/com/idm/test/scenarios/
[engine]: ../../idm-test-engine/src/main/java/com/idm/test/engine/ScenarioEngine.java
[engine-tests]: ../../idm-test-engine/src/test/java/com/idm/test/engine/ScenarioEngineTest.java
[validator]: ../../idm-test-engine/src/main/java/com/idm/test/engine/ScenarioValidator.java
[create]: ../../idm-test-engine/src/main/java/com/idm/test/engine/steps/LdapCreateStep.java
[verify]: ../../idm-test-engine/src/main/java/com/idm/test/engine/steps/LdapVerifyStep.java
[fixtures]: ../../idm-test-engine/src/main/java/com/idm/test/engine/FixtureFactory.java
[interpolator]: ../../idm-test-engine/src/main/java/com/idm/test/engine/Interpolator.java
[evaluator]: ../../idm-test-engine/src/main/java/com/idm/test/engine/expr/ExpressionEvaluator.java
[conversion]: ../../idm-test-engine/src/main/java/com/idm/test/engine/expr/JsValues.java
[expression-tests]: ../../idm-test-engine/src/test/java/com/idm/test/engine/expr/ExpressionEvaluatorTest.java
[wait]: ../../idm-test-engine/src/main/java/com/idm/test/engine/model/WaitSpec.java
[executor]: ../../idm-test-core/src/main/java/com/idm/test/core/engine/TestExecutor.java
[results]: ../../idm-test-engine/src/main/java/com/idm/test/engine/result/ScenarioResult.java
[writer]: ../../idm-test-engine/src/main/java/com/idm/test/engine/result/JsonResultWriter.java
[report]: ../../idm-test-engine/src/main/java/com/idm/test/engine/result/HtmlReportWriter.java
[support]: ../../idm-test-scenarios/src/test/java/com/idm/test/scenarios/engine/ScenarioSupport.java
[messages]: ../../idm-test-engine/src/main/java/com/idm/test/engine/i18n/Messages.java
[pdf-report]: ../../idm-test-engine/src/main/java/com/idm/test/engine/result/PdfReportWriter.java
[run-folder]: ../../idm-test-engine/src/main/java/com/idm/test/engine/result/RunFolder.java
[pdf-design]: ../specs/2026-11-05-pdf-evidence-reports-design.md
[report-locale]: ../../idm-test-engine/src/main/java/com/idm/test/engine/i18n/ReportLocale.java
[catalogs]: ../../idm-test-engine/src/main/resources/com/idm/test/engine/i18n/
[file-steps]: ../../idm-test-engine/src/main/java/com/idm/test/engine/steps/FileVerifyStep.java
[files-design]: ../specs/2026-11-03-delimited-text-file-steps-design.md
[file-connector]: ../../idm-connector-file/src/main/java/com/idm/test/connector/file/client/DelimitedFileConnector.java
[exec-steps]: ../../idm-test-engine/src/main/java/com/idm/test/engine/steps/ExecSteps.java
[exec-design]: ../specs/2026-11-04-registered-command-steps-design.md
[adr-0008]: decisions/0008-registered-commands-and-machine-approval.md
[adr-0009]: decisions/0009-registered-commands-on-remote-hosts.md
[exec-connector]: ../../idm-connector-exec/src/main/java/com/idm/test/connector/exec/client/CommandConnector.java
[ldap]: ../../idm-connector-ldap/src/main/java/com/idm/test/connector/ldap/client/EdirectoryConnector.java
[ldap-directories]: ../../idm-connector-ldap/src/main/java/com/idm/test/connector/ldap/client/LdapDirectories.java
[ad-container]: ../../idm-test-scenarios/src/test/java/com/idm/test/scenarios/engine/ActiveDirectoryContainerTest.java
[ad-guide]: ../guides/active-directory.md
[db]: ../../idm-connector-database/src/main/java/com/idm/test/connector/database/client/MultiDatabaseConnector.java
[db-config]: ../../idm-connector-database/src/main/java/com/idm/test/connector/database/config/DatabaseConfiguration.java
[rest]: ../../idm-connector-rest/src/main/java/com/idm/test/connector/rest/client/IdmRestConnector.java
[rest-config]: ../../idm-connector-rest/src/main/java/com/idm/test/connector/rest/config/RestClientConfiguration.java
[rest-pom]: ../../idm-connector-rest/pom.xml
[roles]: ../../idm-connector-soap/src/main/java/com/idm/test/connector/soap/client/RoleServiceConnector.java
[resources]: ../../idm-connector-soap/src/main/java/com/idm/test/connector/soap/client/ResourceServiceConnector.java
[resource-tests]: ../../idm-connector-soap/src/test/java/com/idm/test/connector/soap/client/ResourceServiceConnectorTest.java
[idm-pom]: ../../idm-connector-idm/pom.xml
[pom]: ../../pom.xml
[config]: ../../idm-test-scenarios/src/test/resources/application.yml
[schema]: ../../idm-test-scenarios/src/test/java/com/idm/test/scenarios/config/TestSchemaInitializer.java
[independence]: ../../idm-test-engine/src/test/java/com/idm/test/engine/NoSpringDependencyTest.java
[design]: ../specs/2026-09-13-declarative-scenario-engine-design.md
[legacy]: ../history/specification-v2-before-2026-09-15.md
[cleanup-design]: ../specs/2026-09-24-explicit-cleanup-design.md
[steps]: ../../idm-test-engine/src/main/java/com/idm/test/engine/steps/
[http-step]: ../../idm-test-engine/src/main/java/com/idm/test/engine/steps/HttpRequestStep.java
[http-design]: ../specs/2026-09-24-http-request-design.md
[authenticator]: ../../idm-connector-rest/src/main/java/com/idm/test/connector/rest/client/RestAuthenticator.java
[login-design]: ../specs/2026-12-10-rest-login-encryption-passwords-design.md
[auth-design]: ../specs/2026-09-25-http-auth-design.md
[corpus]: ../../idm-test-scenarios/src/test/resources/scenarios/
[findings]: ../reference/scenario-conversion-findings.md
[containers]: ../../idm-test-scenarios/src/test/java/com/idm/test/scenarios/engine/ContainerScenarios.java
[real]: ../../idm-test-scenarios/src/test/java/com/idm/test/scenarios/engine/RealEnvironmentScenarios.java
[real-readme]: ../../idm-test-scenarios/src/test/resources/scenarios-real/README.md
[runner]: ../../idm-test-runner/src/main/java/com/idm/test/runner/IdmTest.java
[runner-design]: ../specs/2026-10-15-end-user-runner-design.md
[runner-guide]: ../guides/runner.md
[ui]: ../../idm-test-runner/src/main/java/com/idm/test/runner/ui/UiCommand.java
[workbench-design]: ../specs/2026-10-19-local-workbench-design.md
[workbench-guide]: ../guides/workbench.md
[adr-0007]: decisions/0007-end-user-runner-and-local-workbench.md
[group-example]: ../../idm-test-scenarios/src/test/resources/scenarios/group-user-lifecycle-in-ldap.yaml
[group-design]: ../specs/2026-12-13-test-groups-in-one-file-design.md
[adr-0010]: decisions/0010-test-groups-expand-at-load.md
[group-loader]: ../../idm-test-engine/src/main/java/com/idm/test/engine/ScenarioFiles.java
