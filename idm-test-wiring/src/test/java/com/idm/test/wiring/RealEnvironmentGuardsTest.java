package com.idm.test.wiring;

import com.idm.test.connector.database.config.DatabaseProperties;
import com.idm.test.connector.exec.client.CommandConnector;
import com.idm.test.connector.exec.client.CommandDefinition;
import com.idm.test.connector.exec.client.RegisteredCommand;
import com.idm.test.connector.file.client.DelimitedFileConnector;
import com.idm.test.engine.spi.CommandApproval;
import com.idm.test.connector.file.client.FolderAccess;
import com.idm.test.connector.file.client.FolderSettings;
import com.idm.test.connector.rest.config.RestProperties;
import com.idm.test.connector.soap.config.SoapProperties;
import com.idm.test.engine.ScenarioLoader;
import com.idm.test.engine.functions.FunctionEnvironment;
import com.idm.test.engine.functions.FunctionLibrary;
import com.idm.test.engine.functions.JavaClassList;
import com.idm.test.engine.model.Scenario;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The guards in {@link RealEnvironmentGuards} exist to stop a run that tests nothing real
 * from reporting green. Each one is checked here without a Spring context, so these run in
 * every build even though the runner itself does not.
 * <p>
 * {@link #testRealTargetPasses()} is the positive control. Without it, every refusal below
 * would still pass if the guards simply refused everything.
 */
@DisplayName("Real-environment runner guards")
class RealEnvironmentGuardsTest {

    private static final String REAL_LDAP = "ldap://edir.example.org:389";
    private static final String REAL_SOAP = "https://idm.example.org:8543/IDMProv/role/service";
    /** No library and no approval: the scenarios of these tests call no function. */
    private static final FunctionEnvironment PURE = FunctionEnvironment.pureOnly(FunctionLibrary.empty());

    /** What the existing guard-2 tests assumed: LDAP and the Role service are used. */
    private static final ScenarioNeeds LDAP_AND_ROLES = new ScenarioNeeds(Set.of(ScenarioNeeds.DEFAULT_DIRECTORY), Set.of(), true, false, Set.of());
    private static final ScenarioNeeds NOTHING = new ScenarioNeeds(Set.of(), Set.of(), false, false, Set.of());
    private static final ScenarioNeeds LDAP_ONLY = new ScenarioNeeds(Set.of(ScenarioNeeds.DEFAULT_DIRECTORY), Set.of(), false, false, Set.of());

    private static final ScenarioNeeds AD_ONLY = new ScenarioNeeds(Set.of("ad"), Set.of(), false, false, Set.of());
    private static final ScenarioNeeds DEFAULT_ONLY =
            new ScenarioNeeds(Set.of(ScenarioNeeds.DEFAULT_DIRECTORY), Set.of(), false, false, Set.of());

    private static MockEnvironment target(String ldapUrl, String soapUrl, String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        if (ldapUrl != null) {
            environment.setProperty("idm.test.ldap.url", ldapUrl);
        }
        if (soapUrl != null) {
            environment.setProperty("idm.test.soap.url", soapUrl);
        }
        return environment;
    }

    private static MockEnvironment ldapTarget(String userDn, String password) {
        MockEnvironment environment = target(REAL_LDAP, null, "dev");
        if (userDn != null) {
            environment.setProperty("idm.test.ldap.user-dn", userDn);
        }
        if (password != null) {
            environment.setProperty("idm.test.ldap.password", password);
        }
        return environment;
    }

    @Test
    @DisplayName("A named, non-embedded target passes")
    void testRealTargetPasses() {
        assertThatCode(() -> RealEnvironmentGuards.requireRealTarget(target(REAL_LDAP, REAL_SOAP, "dev"), LDAP_AND_ROLES))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("The embedded 'test' profile is refused")
    void testEmbeddedProfileRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(target(REAL_LDAP, REAL_SOAP, "test"), LDAP_AND_ROLES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'test'")
                .hasMessageContaining("IDM_TEST_PROFILE");
    }

    @Test
    @DisplayName("The embedded 'test' profile is refused even alongside another profile")
    void testEmbeddedProfileRefusedAmongOthers() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(target(REAL_LDAP, REAL_SOAP, "dev", "test"), LDAP_AND_ROLES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'test'");
    }

    @Test
    @DisplayName("An unset LDAP URL is refused")
    void testUnsetLdapUrlRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(target(null, REAL_SOAP, "dev"), LDAP_AND_ROLES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idm.test.ldap.url")
                .hasMessageContaining("IDM_TEST_LDAP_URL");
    }

    @Test
    @DisplayName("A blank LDAP URL is refused")
    void testBlankLdapUrlRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(target("  ", REAL_SOAP, "dev"), LDAP_AND_ROLES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idm.test.ldap.url");
    }

    @Test
    @DisplayName("The LDAP URL placeholder from application.yml is refused")
    void testLdapPlaceholderRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(
                target(RealEnvironmentGuards.LDAP_URL_PLACEHOLDER, REAL_SOAP, "dev"), LDAP_AND_ROLES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idm.test.ldap.url")
                .hasMessageContaining("placeholder")
                .hasMessageContaining("IDM_TEST_LDAP_URL");
    }

    @Test
    @DisplayName("An unset SOAP URL is refused")
    void testUnsetSoapUrlRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(target(REAL_LDAP, null, "dev"), LDAP_AND_ROLES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idm.test.soap.url")
                .hasMessageContaining("IDM_TEST_SOAP_URL");
    }

    @Test
    @DisplayName("The SOAP URL placeholder from application.yml is refused")
    void testSoapPlaceholderRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(
                target(REAL_LDAP, RealEnvironmentGuards.SOAP_URL_PLACEHOLDER, "dev"), LDAP_AND_ROLES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idm.test.soap.url")
                .hasMessageContaining("placeholder")
                .hasMessageContaining("IDM_TEST_SOAP_URL");
    }

    private static DatabaseProperties databases(String name, String url, String user, String password) {
        DatabaseProperties.DatabaseConfig config = new DatabaseProperties.DatabaseConfig();
        config.setJdbcUrl(url);
        config.setUsername(user);
        config.setPassword(password);
        DatabaseProperties properties = new DatabaseProperties();
        properties.setDatabases(Map.of(name, config));
        return properties;
    }

    @Test
    @DisplayName("Guard 2 ignores LDAP and SOAP URLs that no selected scenario uses, even placeholders or unset")
    void testUnusedEndpointsIgnored() {
        assertThatCode(() -> RealEnvironmentGuards.requireRealTarget(
                target(RealEnvironmentGuards.LDAP_URL_PLACEHOLDER, null, "dev"), NOTHING))
                .doesNotThrowAnyException();
        assertThatCode(() -> RealEnvironmentGuards.requireRealTarget(
                target(null, RealEnvironmentGuards.SOAP_URL_PLACEHOLDER, "dev"),
                new ScenarioNeeds(Set.of(), Set.of(), false, false, Set.of("idm"))))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Guard 1 still refuses the embedded profile when nothing is used")
    void testEmbeddedRefusedEvenWithNoNeeds() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(target(null, null, "test"), NOTHING))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'test'");
    }

    @Test
    @DisplayName("Guard 2 checks the LDAP URL only when ldap.* is used, and the SOAP URL only when roles.* is")
    void testEndpointsCheckedOnlyWhenUsed() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(target(null, REAL_SOAP, "dev"),
                new ScenarioNeeds(Set.of(ScenarioNeeds.DEFAULT_DIRECTORY), Set.of(), false, false, Set.of())))
                .hasMessageContaining("IDM_TEST_LDAP_URL");
        assertThatCode(() -> RealEnvironmentGuards.requireRealTarget(target(REAL_LDAP, null, "dev"),
                new ScenarioNeeds(Set.of(ScenarioNeeds.DEFAULT_DIRECTORY), Set.of(), false, false, Set.of())))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(target(null, null, "dev"),
                new ScenarioNeeds(Set.of(), Set.of(), true, false, Set.of())))
                .hasMessageContaining("IDM_TEST_SOAP_URL");
    }

    @Test
    @DisplayName("Guard 2 requires the resource URL only when resources.* is used")
    void testResourceUrlOnlyWhenUsed() {
        ScenarioNeeds resources = new ScenarioNeeds(Set.of(), Set.of(), false, true, Set.of());
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(target(null, null, "dev"), resources))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idm.test.soap.resource-url")
                .hasMessageContaining("IDM_TEST_SOAP_RESOURCEURL");

        MockEnvironment configured = target(null, null, "dev");
        configured.setProperty("idm.test.soap.resource-url", "https://idm.example.org/IDMProv/resource/service");
        assertThatCode(() -> RealEnvironmentGuards.requireRealTarget(configured, resources))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("The DB guard refuses a used database that is not configured, listing the configured ones")
    void testUnconfiguredDatabaseRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireDatabases(Set.of("hr"),
                databases("sap", "jdbc:postgresql://db.example.org/sap", "svc", "real")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'hr'")
                .hasMessageContaining("[sap]");
    }

    @Test
    @DisplayName("The DB guard refuses a blank or placeholder URL and placeholder credentials, never echoing a credential")
    void testDatabasePlaceholdersRefused() {
        RealEnvironmentGuards.DatabasePlaceholder sap = RealEnvironmentGuards.DATABASE_PLACEHOLDERS.get("sap");

        assertThatThrownBy(() -> RealEnvironmentGuards.requireDatabases(Set.of("sap"),
                databases("sap", " ", "svc", "real")))
                .hasMessageContaining("IDM_TEST_DATABASES_SAP_JDBCURL");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireDatabases(Set.of("sap"),
                databases("sap", sap.jdbcUrl(), "svc", "real")))
                .hasMessageContaining("idm.test.databases.sap.jdbc-url")
                .hasMessageContaining("placeholder");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireDatabases(Set.of("sap"),
                databases("sap", "jdbc:postgresql://db.example.org/sap", sap.username(), "real")))
                .hasMessageContaining("IDM_TEST_DATABASES_SAP_USERNAME");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireDatabases(Set.of("sap"),
                databases("sap", "jdbc:postgresql://db.example.org/sap", "svc", sap.password())))
                .hasMessageContaining("IDM_TEST_DATABASES_SAP_PASSWORD")
                .hasMessageNotContaining(sap.password());
    }

    @Test
    @DisplayName("The DB guard passes a real configuration and ignores databases no scenario uses")
    void testDatabaseGuardPasses() {
        DatabaseProperties placeholders = databases("sap",
                RealEnvironmentGuards.DATABASE_PLACEHOLDERS.get("sap").jdbcUrl(), "sapuser", "sappass");
        assertThatCode(() -> RealEnvironmentGuards.requireDatabases(Set.of(), placeholders))
                .doesNotThrowAnyException();
        assertThatCode(() -> RealEnvironmentGuards.requireDatabases(Set.of("sap"),
                databases("sap", "jdbc:postgresql://db.example.org/sap", "svc", "real")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("The DB guard refuses each in-memory database a scenario uses, naming the prefix but never the URL")
    void testInMemoryDatabasesRefused() {
        Map<String, String> urls = Map.of(
                "jdbc:h2:mem:x", "jdbc:h2:mem:",
                "JDBC:H2:MEM:x", "jdbc:h2:mem:",
                "jdbc:hsqldb:mem:x", "jdbc:hsqldb:mem:",
                "jdbc:derby:memory:x;create=true", "jdbc:derby:memory:");
        urls.forEach((url, prefix) -> assertThatThrownBy(() -> RealEnvironmentGuards.requireDatabases(
                Set.of("hr"), databases("hr", url, "svc", "real")))
                .as(url)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("idm.test.databases.hr.jdbc-url points at an in-memory database (" + prefix
                        + "), which exists only inside this test run, so nothing another system provisioned"
                        + " could be checked there. Point it at a real database: set IDM_TEST_DATABASES_HR_JDBCURL."));
    }

    @Test
    @DisplayName("An in-memory URL's own password parameter never reaches the message")
    void testInMemoryUrlNotEchoed() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireDatabases(Set.of("hr"),
                databases("hr", "jdbc:h2:mem:x;PASSWORD=hunter2", "svc", "real")))
                .hasMessageNotContaining("hunter2")
                .hasMessageNotContaining("jdbc:h2:mem:x");
    }

    @Test
    @DisplayName("File-based, networked and real database URLs pass; an unused in-memory database passes")
    void testNonMemoryDatabasesPass() {
        for (String url : List.of("jdbc:h2:file:/tmp/x", "jdbc:h2:tcp://db.example.org/x",
                "jdbc:postgresql://db.example.org:5432/hr")) {
            assertThatCode(() -> RealEnvironmentGuards.requireDatabases(Set.of("hr"),
                    databases("hr", url, "svc", "real"))).as(url).doesNotThrowAnyException();
        }
        assertThatCode(() -> RealEnvironmentGuards.requireDatabases(Set.of(),
                databases("test-db", "jdbc:h2:mem:testdb", "sa", ""))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("When ldap.* is used, the placeholder bind DN and password are refused, never echoing the password")
    void testLdapBindPlaceholdersRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(
                ldapTarget(RealEnvironmentGuards.LDAP_USER_DN_PLACEHOLDER, "real-pass"), LDAP_ONLY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idm.test.ldap.user-dn")
                .hasMessageContaining("IDM_TEST_LDAP_USERDN");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(
                ldapTarget("cn=svc,dc=example,dc=org", RealEnvironmentGuards.LDAP_PASSWORD_PLACEHOLDER), LDAP_ONLY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idm.test.ldap.password")
                .hasMessageContaining("IDM_TEST_LDAP_PASSWORD")
                .hasMessageNotContaining(RealEnvironmentGuards.LDAP_PASSWORD_PLACEHOLDER);
    }

    @Test
    @DisplayName("LDAP bind placeholders pass when ldap.* is not used; blank or unset ones pass when it is")
    void testLdapBindChecksConditional() {
        MockEnvironment placeholders = ldapTarget(RealEnvironmentGuards.LDAP_USER_DN_PLACEHOLDER,
                RealEnvironmentGuards.LDAP_PASSWORD_PLACEHOLDER);
        assertThatCode(() -> RealEnvironmentGuards.requireRealTarget(placeholders, NOTHING))
                .doesNotThrowAnyException();
        assertThatCode(() -> RealEnvironmentGuards.requireRealTarget(ldapTarget(null, null), LDAP_ONLY))
                .doesNotThrowAnyException();
        assertThatCode(() -> RealEnvironmentGuards.requireRealTarget(ldapTarget("", ""), LDAP_ONLY))
                .doesNotThrowAnyException();
        assertThatCode(() -> RealEnvironmentGuards.requireRealTarget(
                ldapTarget("cn=svc,dc=example,dc=org", "real-pass"), LDAP_ONLY))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("An empty scenario directory is refused")
    void testEmptyScenarioDirectoryRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireScenarios(List.of(), RealEnvironmentGuards.DEFAULT_SCENARIO_DIR))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("scenarios-real");
    }

    @Test
    @DisplayName("The empty-directory message names the directory that was actually searched")
    void testEmptyScenarioDirectoryMessageNamesDirectory() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireScenarios(List.of(), "some-other-dir"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("src/test/resources/some-other-dir");
    }

    @Test
    @DisplayName("A scenario directory with at least one file passes")
    void testNonEmptyScenarioDirectoryPasses() {
        assertThatCode(() -> RealEnvironmentGuards.requireScenarios(List.of("create-user.yaml"), RealEnvironmentGuards.DEFAULT_SCENARIO_DIR))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Guard 4 collects the literal targets of rest.* steps, and nothing else")
    void testRestTargetsCollected() {
        Scenario scenario = scenario("""
                name: rest targets
                steps:
                  - rest.request:
                      target: idm
                      method: GET
                      path: /users
                  - rest.verify:
                      target: sap
                      path: /accounts/1
                      expect:
                        status: 200
                  - roles.grant:
                      target: hr
                  - rest.request:
                      target: "${chosen}"
                      method: GET
                      path: /x
                  - rest.request:
                      target: idm
                      method: GET
                      path: /again
                """);

        // idm and sap from both REST step types, once each; hr is not a REST step; the
        // expression target is only known at run time.
        assertThat(RealEnvironmentGuards.restTargets(List.of(scenario))).containsExactly("idm", "sap");
    }

    @Test
    @DisplayName("Scenarios with no REST steps use no REST targets")
    void testNoRestTargetsWithoutRestSteps() {
        Scenario scenario = scenario("""
                name: ldap only
                steps:
                  - ldap.create:
                      dn: cn=x,ou=users
                      attributes:
                        cn: x
                """);

        assertThat(RealEnvironmentGuards.restTargets(List.of(scenario))).isEmpty();
    }

    @Test
    @DisplayName("Guard 4 refuses a REST target that is not configured")
    void testUnknownRestTargetRefused() {
        RestProperties properties = restTarget("idm", "https://idm.example.org/IDMProv");

        assertThatThrownBy(() -> RealEnvironmentGuards.requireRestTargets(Set.of("sapp"), properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'sapp'")
                .hasMessageContaining("not configured")
                .hasMessageContaining("[idm]");
    }

    @Test
    @DisplayName("Guard 4 refuses a blank REST base-url")
    void testBlankRestBaseUrlRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRestTargets(Set.of("idm"), restTarget("idm", "  ")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idm.test.rest.idm.base-url is not set")
                .hasMessageContaining("IDM_TEST_REST_IDM_BASEURL");
    }

    @Test
    @DisplayName("Guard 4 refuses a missing REST base-url")
    void testMissingRestBaseUrlRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRestTargets(Set.of("idm"), restTarget("idm", null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idm.test.rest.idm.base-url is not set");
    }

    @Test
    @DisplayName("Guard 4 refuses each REST target's application.yml placeholder")
    void testRestPlaceholdersRefused() {
        assertThat(RealEnvironmentGuards.REST_URL_PLACEHOLDERS).hasSize(4);

        RealEnvironmentGuards.REST_URL_PLACEHOLDERS.forEach((target, placeholder) ->
                assertThatThrownBy(() -> RealEnvironmentGuards.requireRestTargets(
                        Set.of(target), restTarget(target, placeholder)))
                        .as("target %s", target)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("placeholder")
                        .hasMessageContaining("IDM_TEST_REST_" + target.toUpperCase(Locale.ROOT) + "_BASEURL"));
    }

    @Test
    @DisplayName("Guard 4 accepts a REST target with a real base-url")
    void testRealRestBaseUrlPasses() {
        assertThatCode(() -> RealEnvironmentGuards.requireRestTargets(
                Set.of("idm"), restTarget("idm", "https://idm.example.org/IDMProv")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("A run that uses no REST target makes no REST demand, even with every placeholder configured")
    void testNoRestTargetsNoDemand() {
        RestProperties properties = new RestProperties();
        RealEnvironmentGuards.REST_URL_PLACEHOLDERS.forEach((target, placeholder) ->
                properties.getRest().putAll(restTarget(target, placeholder).getRest()));

        assertThatCode(() -> RealEnvironmentGuards.requireRestTargets(Set.of(), properties))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Guard 4's variable for a hyphenated target turns every hyphen and dot into an underscore")
    void testHyphenatedRestTargetMessage() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRestTargets(
                Set.of("my-api"), restTarget("my-api", "  ")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("IDM_TEST_REST_MY_API_BASE_URL");
    }

    @Test
    @DisplayName("A property whose name has a hyphen before its last part gets the all-underscores variable")
    void testVariableForDashedKey() {
        assertThat(RealEnvironmentGuards.variableFor("idm.test.ldap.user-dn")).isEqualTo("IDM_TEST_LDAP_USERDN");
        assertThat(RealEnvironmentGuards.variableFor("idm.test.rest.idm.base-url")).isEqualTo("IDM_TEST_REST_IDM_BASEURL");
        assertThat(RealEnvironmentGuards.variableFor("idm.test.databases.oracle-hr.jdbc-url"))
                .isEqualTo("IDM_TEST_DATABASES_ORACLE_HR_JDBC_URL");
        assertThat(RealEnvironmentGuards.variableFor("idm.test.directories.my-ad.url"))
                .isEqualTo("IDM_TEST_DIRECTORIES_MY_AD_URL");
        assertThat(RealEnvironmentGuards.variableFor("spring.security.oauth2.client.registration.my-app.client-id"))
                .isEqualTo("SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_MY_APP_CLIENT_ID");
    }

    @Test
    @DisplayName("Guards name the binding variable for a hyphenated database, directory and OAuth registration")
    void testDashedNamesHintBindingVariable() {
        refuses(() -> RealEnvironmentGuards.requireDatabases(
                        Set.of("oracle-hr"), databases("oracle-hr", "jdbc:h2:mem:x", "svc", "real")),
                "IDM_TEST_DATABASES_ORACLE_HR_JDBC_URL");
        refuses(() -> RealEnvironmentGuards.requireRealTarget(
                        directoriesTarget("idm.test.directories.my-ad.base-dn", "dc=corp"),
                        new ScenarioNeeds(Set.of("my-ad"), Set.of(), false, false, Set.of())),
                "idm.test.directories.my-ad.url", "IDM_TEST_DIRECTORIES_MY_AD_URL");
        RestProperties oauth = credentialed("sap", c -> { c.setUseOauth(true); c.setOauthClientName("my-app"); });
        refuses(() -> RealEnvironmentGuards.requireCredentials(Set.of("sap"), false, oauth, NO_SOAP,
                        new MockEnvironment()),
                "SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_MY_APP_CLIENT_ID");
        refuses(() -> RealEnvironmentGuards.requireCredentials(Set.of("sap"), false, oauth, NO_SOAP,
                        registration("my-app", "real-id", null)),
                "SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_MY_APP_CLIENT_SECRET");
    }

    @Test
    @DisplayName("Guard 4 also collects REST targets used in cleanup")
    void testRestTargetsCollectedFromCleanup() {
        Scenario scenario = scenario("""
                name: rest in cleanup
                steps:
                  - ldap.create:
                      dn: cn=x,ou=users
                cleanup:
                  - rest.request:
                      target: servicenow
                      method: DELETE
                      path: /records/1
                """);

        assertThat(RealEnvironmentGuards.restTargets(List.of(scenario))).containsExactly("servicenow");
    }

    @Test
    @DisplayName("Guard 4 also collects http.request targets")
    void testHttpTargetsCollected() {
        Scenario scenario = scenario("""
                name: http target
                steps:
                  - http.request:
                      target: roleservice
                      method: POST
                      path: /IDMProv/role/service
                      body: "<Envelope/>"
                """);

        assertThat(RealEnvironmentGuards.restTargets(List.of(scenario))).containsExactly("roleservice");
    }

    @Test
    @DisplayName("Guard 4 collects a non-string REST target as its String.valueOf form")
    void testNonStringRestTargetCollected() {
        Scenario scenario = scenario("""
                name: numeric target
                steps:
                  - rest.request:
                      target: 7
                      method: GET
                      path: /x
                """);

        assertThat(RealEnvironmentGuards.restTargets(List.of(scenario))).containsExactly("7");
    }

    @Test
    @DisplayName("Guard 5 lets real basic credentials, an unauthenticated target, and a real OAuth client through")
    void testRealCredentialsPass() {
        assertThatCode(() -> RealEnvironmentGuards.requireCredentials(Set.of("idm"), false,
                credentialed("idm", c -> { c.setUsername("svc-real"); c.setPassword("real-pass"); }),
                NO_SOAP, new MockEnvironment())).doesNotThrowAnyException();
        assertThatCode(() -> RealEnvironmentGuards.requireCredentials(Set.of("open"), false,
                credentialed("open", c -> { }), NO_SOAP, new MockEnvironment())).doesNotThrowAnyException();
        assertThatCode(() -> RealEnvironmentGuards.requireCredentials(Set.of("sap"), false,
                credentialed("sap", c -> { c.setUseOauth(true); c.setOauthClientName("sap"); }),
                NO_SOAP, registration("sap", "real-id", "real-secret"))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Guard 5 refuses the REST credential placeholders, naming the variable and not the value")
    void testRestCredentialPlaceholdersRefused() {
        RealEnvironmentGuards.Credentials placeholder = RealEnvironmentGuards.REST_CREDENTIAL_PLACEHOLDERS.get("idm");

        refuses(() -> RealEnvironmentGuards.requireCredentials(Set.of("idm"), false,
                        credentialed("idm", c -> { c.setUsername(placeholder.username()); c.setPassword("real-pass"); }),
                        NO_SOAP, new MockEnvironment()),
                "idm.test.rest.idm.username", "IDM_TEST_REST_IDM_USERNAME");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireCredentials(Set.of("idm"), false,
                credentialed("idm", c -> { c.setUsername("svc-real"); c.setPassword(placeholder.password()); }),
                NO_SOAP, new MockEnvironment()))
                .hasMessageContaining("IDM_TEST_REST_IDM_PASSWORD")
                .hasMessageNotContaining(placeholder.password());
    }

    @Test
    @DisplayName("Guard 5 refuses a REST username without a password and the reverse, without the value")
    void testRestHalfCredentialsRefused() {
        refuses(() -> RealEnvironmentGuards.requireCredentials(Set.of("idm"), false,
                        credentialed("idm", c -> c.setUsername("svc-real")), NO_SOAP, new MockEnvironment()),
                "IDM_TEST_REST_IDM_PASSWORD");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireCredentials(Set.of("idm"), false,
                credentialed("idm", c -> c.setPassword("real-pass")), NO_SOAP, new MockEnvironment()))
                .hasMessageContaining("IDM_TEST_REST_IDM_USERNAME")
                .hasMessageNotContaining("real-pass");
    }

    @Test
    @DisplayName("Guard 5 refuses use-oauth without a name, or naming an unknown registration")
    void testOAuthRegistrationRefused() {
        refuses(() -> RealEnvironmentGuards.requireCredentials(Set.of("sap"), false,
                        credentialed("sap", c -> c.setUseOauth(true)), NO_SOAP, new MockEnvironment()),
                "idm.test.rest.sap.oauth-client-name", "IDM_TEST_REST_SAP_OAUTHCLIENTNAME");
        refuses(() -> RealEnvironmentGuards.requireCredentials(Set.of("sap"), false,
                        credentialed("sap", c -> { c.setUseOauth(true); c.setOauthClientName("nope"); }),
                        NO_SOAP, new MockEnvironment()),
                "'nope'", "SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_NOPE_CLIENTID");
    }

    @Test
    @DisplayName("Guard 5 refuses each OAuth client placeholder")
    void testOAuthPlaceholdersRefused() {
        assertThat(RealEnvironmentGuards.OAUTH_CLIENT_PLACEHOLDERS).containsOnlyKeys("sap", "workday", "servicenow");
        RealEnvironmentGuards.OAUTH_CLIENT_PLACEHOLDERS.forEach((name, placeholder) -> {
            String variable = "SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_" + name.toUpperCase(Locale.ROOT);
            RestProperties target = credentialed(name, c -> { c.setUseOauth(true); c.setOauthClientName(name); });
            refuses(() -> RealEnvironmentGuards.requireCredentials(Set.of(name), false, target, NO_SOAP,
                    registration(name, placeholder.username(), "real-secret")), variable + "_CLIENTID");
            assertThatThrownBy(() -> RealEnvironmentGuards.requireCredentials(Set.of(name), false, target, NO_SOAP,
                    registration(name, "real-id", placeholder.password())))
                    .hasMessageContaining(variable + "_CLIENTSECRET")
                    .hasMessageNotContaining(placeholder.password());
        });
    }

    @Test
    @DisplayName("Guard 5 checks SOAP credentials only when roles.* or resources.* are used")
    void testSoapCredentialsOnlyWhenUsed() {
        RealEnvironmentGuards.Credentials placeholder = RealEnvironmentGuards.SOAP_CREDENTIAL_PLACEHOLDER;
        SoapProperties placeholders = soap(placeholder.username(), placeholder.password());

        assertThatCode(() -> RealEnvironmentGuards.requireCredentials(Set.of(), false,
                new RestProperties(), placeholders, new MockEnvironment())).doesNotThrowAnyException();
        refuses(() -> RealEnvironmentGuards.requireCredentials(Set.of(), true,
                        new RestProperties(), placeholders, new MockEnvironment()),
                "IDM_TEST_SOAP_USERNAME");
        refuses(() -> RealEnvironmentGuards.requireCredentials(Set.of(), true,
                        new RestProperties(), soap("svc-real", null), new MockEnvironment()),
                "IDM_TEST_SOAP_PASSWORD");
        assertThatCode(() -> RealEnvironmentGuards.requireCredentials(Set.of(), true,
                new RestProperties(), soap("svc-real", "real-pass"), new MockEnvironment())).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("usesSoap sees roles.* and resources.* in steps and in cleanup, and nothing else")
    void testUsesSoap() {
        assertThat(RealEnvironmentGuards.usesSoap(List.of(scenario("""
                name: ldap only
                steps:
                  - ldap.delete:
                      dn: cn=x,ou=users
                """)))).isFalse();
        assertThat(RealEnvironmentGuards.usesSoap(List.of(scenario("""
                name: grant
                steps:
                  - roles.grant:
                      user: cn=x,ou=users
                      roles: [cn=r,ou=roles]
                """)))).isTrue();
        assertThat(RealEnvironmentGuards.usesSoap(List.of(scenario("""
                name: cleanup revoke
                steps:
                  - ldap.delete:
                      dn: cn=x,ou=users
                cleanup:
                  - resources.revoke:
                      user: cn=x,ou=users
                      resource: cn=res,ou=resources
                """)))).isTrue();
    }

    @Test
    @DisplayName("A configured named directory passes")
    void testNamedDirectoryPasses() {
        assertThatCode(() -> RealEnvironmentGuards.requireRealTarget(
                directoriesTarget("idm.test.directories.ad.url", "ldaps://dc01.example.org:636"), AD_ONLY))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("A named directory without a url, or with the placeholder, is refused")
    void testNamedDirectoryUrl() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(
                directoriesTarget("idm.test.directories.ad.base-dn", "dc=corp"), AD_ONLY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idm.test.directories.ad.url")
                .hasMessageContaining("IDM_TEST_DIRECTORIES_AD_URL");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(
                directoriesTarget("idm.test.directories.ad.url", "ldap://localhost:389"), AD_ONLY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idm.test.directories.ad.url")
                .hasMessageContaining("placeholder");
    }

    @Test
    @DisplayName("A named directory's placeholder bind DN or password is refused")
    void testNamedDirectoryCredentials() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(directoriesTarget(
                "idm.test.directories.ad.url", "ldaps://dc01.example.org:636",
                "idm.test.directories.ad.user-dn", "cn=admin,dc=company,dc=com"), AD_ONLY))
                .hasMessageContaining("idm.test.directories.ad.user-dn");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(directoriesTarget(
                "idm.test.directories.ad.url", "ldaps://dc01.example.org:636",
                "idm.test.directories.ad.password", "secret"), AD_ONLY))
                .hasMessageContaining("idm.test.directories.ad.password");
    }

    @Test
    @DisplayName("A directory the scenarios use but nobody configured is refused")
    void testUnconfiguredDirectory() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(directoriesTarget(
                "idm.test.directories.ad.url", "ldaps://dc01.example.org:636"),
                new ScenarioNeeds(Set.of("adx"), Set.of(), false, false, Set.of())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Scenarios use directory 'adx', which is not configured. Configured directories: [ad, default]");
    }

    @Test
    @DisplayName("A step without directory: is refused when there is no default")
    void testNoDefaultDirectory() {
        MockEnvironment environment = target(null, null, "dev");
        environment.setProperty("idm.test.directories.ad.url", "ldaps://dc01.example.org:636");
        environment.setProperty("idm.test.directories.edir.url", "ldaps://edir.example.org:636");

        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(environment, DEFAULT_ONLY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Scenarios use an ldap.* step without directory:, and there is no default directory."
                        + " Set idm.test.default-directory, or name a directory on each step."
                        + " Configured directories: [ad, edir]");
    }

    @Test
    @DisplayName("A step without directory: that falls back to the old block says how to pick a named directory")
    void testOldBlockDefaultHint() {
        MockEnvironment environment = target(RealEnvironmentGuards.LDAP_URL_PLACEHOLDER, null, "dev");
        environment.setProperty("idm.test.directories.ad.url", "ldaps://dc01.example.org:636");

        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(environment, DEFAULT_ONLY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("IDM_TEST_LDAP_URL")
                .hasMessageContaining("set idm.test.default-directory")
                .hasMessageContaining("[ad]");
    }

    @Test
    @DisplayName("The candidate directories: the named ones, plus the old block when none is named or its URL is set")
    void testDirectoryCandidates() {
        assertThat(RealEnvironmentGuards.directoryCandidates(Set.of(), null)).containsExactly("default");
        assertThat(RealEnvironmentGuards.directoryCandidates(Set.of("edirectory", "ad"), null))
                .containsExactly("ad", "edirectory");
        assertThat(RealEnvironmentGuards.directoryCandidates(Set.of("edirectory", "ad"), " "))
                .containsExactly("ad", "edirectory");
        assertThat(RealEnvironmentGuards.directoryCandidates(Set.of("edirectory", "ad"), "ldap://old.test:389"))
                .containsExactly("ad", "default", "edirectory");
    }

    @Test
    @DisplayName("default-directory decides what a step without directory: is checked against")
    void testDefaultDirectorySetting() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(directoriesTarget(
                "idm.test.default-directory", "ad",
                "idm.test.directories.ad.url", "ldap://localhost:389"), DEFAULT_ONLY))
                .hasMessageContaining("idm.test.directories.ad.url");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireRealTarget(directoriesTarget(
                "idm.test.default-directory", "nope",
                "idm.test.directories.ad.url", "ldaps://dc01.example.org:636"), DEFAULT_ONLY))
                .hasMessageContaining("idm.test.default-directory is 'nope'");
    }

    @Test
    @DisplayName("Directories no scenario uses are not checked")
    void testUnusedDirectoryNotChecked() {
        assertThatCode(() -> RealEnvironmentGuards.requireRealTarget(
                directoriesTarget("idm.test.directories.ad.url", "ldap://localhost:389"), DEFAULT_ONLY))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Guard messages are in the run's language: Spanish when the run is in Spanish")
    void testGuardMessageInSpanish() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireDatabases(Set.of("hr"),
                databases("sap", "jdbc:postgresql://db.example.org/sap", "svc", "real"), Locale.of("es")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Los escenarios usan la base de datos 'hr', que no está configurada en idm.test.databases."
                        + " Bases de datos configuradas: [sap]");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireNotEmbedded(target(REAL_LDAP, REAL_SOAP, "test"),
                Locale.of("es")))
                .hasMessage("Los perfiles activos [test] incluyen 'test', la configuración de pruebas embebida."
                        + " Defina IDM_TEST_PROFILE con el nombre del perfil de su entorno real, por ejemplo"
                        + " IDM_TEST_PROFILE=dev.");
    }

    private static Scenario scenario(String yaml) {
        return ScenarioLoader.load(new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)), "inline.yaml");
    }

    private static RestProperties restTarget(String target, String baseUrl) {
        RestProperties properties = new RestProperties();
        RestProperties.RestApiConfig config = new RestProperties.RestApiConfig();
        config.setBaseUrl(baseUrl);
        properties.getRest().put(target, config);
        return properties;
    }

    private static RestProperties credentialed(String target, Consumer<RestProperties.RestApiConfig> settings) {
        RestProperties properties = restTarget(target, "https://api.example.org");
        settings.accept(properties.getRest().get(target));
        return properties;
    }

    private static SoapProperties soap(String username, String password) {
        SoapProperties soap = new SoapProperties();
        soap.setUsername(username);
        soap.setPassword(password);
        return soap;
    }

    private static final SoapProperties NO_SOAP = soap(null, null);

    private static MockEnvironment registration(String name, String clientId, String secret) {
        MockEnvironment environment = new MockEnvironment();
        String prefix = "spring.security.oauth2.client.registration." + name + ".";
        if (clientId != null) {
            environment.setProperty(prefix + "client-id", clientId);
        }
        if (secret != null) {
            environment.setProperty(prefix + "client-secret", secret);
        }
        return environment;
    }

    private static void refuses(Runnable guard, String... fragments) {
        assertThatThrownBy(guard::run).isInstanceOf(IllegalStateException.class)
                .satisfies(e -> assertThat(e.getMessage()).contains(fragments));
    }

    /** A dev target with the old block pointing at a real directory, plus the given named-directory properties. */
    private static MockEnvironment directoriesTarget(String... keyValues) {
        MockEnvironment environment = target(REAL_LDAP, null, "dev");
        for (int i = 0; i < keyValues.length; i += 2) {
            environment.setProperty(keyValues[i], keyValues[i + 1]);
        }
        return environment;
    }

    @Test
    @DisplayName("check on a folder source with no scenarios refuses, naming the folder")
    void testCheckRefusesEmptyFolder(@TempDir Path folder) {
        DirectoryScenarioSource source = new DirectoryScenarioSource(folder);

        assertThatThrownBy(() -> RealEnvironmentGuards.check(target(REAL_LDAP, REAL_SOAP, "dev"), source, List.of(),
                Locale.ENGLISH, new RestProperties(), new DatabaseProperties(), new SoapProperties(),
                new DelimitedFileConnector(Map.of()),
                new CommandConnector(Map.of(), null), CommandApproval.NONE, PURE))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessage("No .yaml scenarios found in " + source.describe() + ". Add a scenario there.");
    }

    @Test
    @DisplayName("checkSelected demands only what the selected test case uses, not its sibling's database")
    void testCheckSelectedIgnoresUnselectedCase(@TempDir Path folder) throws IOException {
        Files.writeString(folder.resolve("group.yaml"), """
                name: grp
                tests:
                  - name: ldap only
                    steps:
                      - ldap.verify: { dn: "cn=a,ou=users", expect: { sn: A } }
                  - name: needs db
                    steps:
                      - db.verify:
                          database: appa
                          query: "SELECT 1"
                          expect: { rowCount: 1 }
                """);
        DirectoryScenarioSource source = new DirectoryScenarioSource(folder);
        var selection = ScenarioSelection.load(source, List.of("group.yaml#ldap only"),
                EngineFactory.validator(StepRegistry.forValidation()));
        var everything = ScenarioSelection.load(source, List.of(),
                EngineFactory.validator(StepRegistry.forValidation()));

        assertThatCode(() -> RealEnvironmentGuards.checkSelected(target(REAL_LDAP, REAL_SOAP, "dev"), source,
                selection.runnable(), Locale.ENGLISH, new RestProperties(), new DatabaseProperties(),
                new SoapProperties(), new DelimitedFileConnector(Map.of()),
                new CommandConnector(Map.of(), null), CommandApproval.NONE, PURE))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> RealEnvironmentGuards.checkSelected(target(REAL_LDAP, REAL_SOAP, "dev"), source,
                everything.runnable(), Locale.ENGLISH, new RestProperties(), new DatabaseProperties(),
                new SoapProperties(), new DelimitedFileConnector(Map.of()),
                new CommandConnector(Map.of(), null), CommandApproval.NONE, PURE))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageContaining("appa");
    }

    @Test
    @DisplayName("check refuses an unset LDAP url for the selected scenario of a folder source")
    void testCheckRefusesUnsetLdapUrl(@TempDir Path folder) throws IOException {
        Files.writeString(folder.resolve("one.yaml"), """
                name: one
                steps:
                  - ldap.create:
                      dn: cn=x,ou=users
                      attributes:
                        cn: x
                """);
        DirectoryScenarioSource source = new DirectoryScenarioSource(folder);

        assertThatThrownBy(() -> RealEnvironmentGuards.check(target(null, null, "dev"), source, List.of("one.yaml"),
                Locale.ENGLISH, new RestProperties(), new DatabaseProperties(), new SoapProperties(),
                new DelimitedFileConnector(Map.of()),
                new CommandConnector(Map.of(), null), CommandApproval.NONE, PURE))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageContaining("idm.test.ldap.url is not set")
                .hasMessageContaining("IDM_TEST_LDAP_URL");
    }

    // ------------------------------------------------------------------
    // Folders
    // ------------------------------------------------------------------

    private static ScenarioNeeds folders(Set<String> read, Set<String> write) {
        return new ScenarioNeeds(Set.of(), Set.of(), false, false, Set.of(), read, write);
    }

    @Test
    @DisplayName("Folders: passes when each folder exists and allows what the scenarios do there")
    void testFoldersPass(@TempDir Path root) throws IOException {
        Path in = Files.createDirectory(root.resolve("in"));
        Path out = Files.createDirectory(root.resolve("out"));
        DelimitedFileConnector files = new DelimitedFileConnector(Map.of(
                "hr-in", FolderSettings.of(in.toString(), FolderAccess.WRITE),
                "hr-out", FolderSettings.of(out.toString(), FolderAccess.READ)));

        assertThatCode(() -> RealEnvironmentGuards.requireFolders(folders(Set.of("hr-out"), Set.of("hr-in")), files,
                Locale.ENGLISH)).doesNotThrowAnyException();
        assertThat(Files.list(in)).as("the guard creates nothing in a watched folder").isEmpty();
        assertThatCode(() -> RealEnvironmentGuards.requireFolders(NOTHING, null, Locale.ENGLISH))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Folders: refuses an undeclared folder, naming the configured ones")
    void testFoldersUnknown(@TempDir Path root) {
        DelimitedFileConnector files = new DelimitedFileConnector(Map.of(
                "hr-in", FolderSettings.of(root.toString(), FolderAccess.WRITE)));

        assertThatThrownBy(() -> RealEnvironmentGuards.requireFolders(folders(Set.of("hr-out"), Set.of()), files,
                Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessage("Scenarios use folder 'hr-out', which is not configured under idm.test.files. "
                        + "Configured folders: [hr-in]");
    }

    @Test
    @DisplayName("Folders: refuses a missing folder and one whose declared access is too weak")
    void testFoldersUnusable(@TempDir Path root) {
        DelimitedFileConnector files = new DelimitedFileConnector(Map.of(
                "gone", FolderSettings.of(root.resolve("gone").toString(), FolderAccess.READ_WRITE),
                "out", FolderSettings.of(root.toString(), FolderAccess.READ),
                "in", FolderSettings.of(root.toString(), FolderAccess.WRITE)));

        assertThatThrownBy(() -> RealEnvironmentGuards.requireFolders(folders(Set.of("gone"), Set.of()), files,
                Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessage("Scenarios use folder 'gone', which cannot be used: Folder 'gone' does not exist")
                .hasMessageNotContaining(root.toString());
        assertThatThrownBy(() -> RealEnvironmentGuards.requireFolders(folders(Set.of(), Set.of("out")), files,
                Locale.ENGLISH))
                .hasMessage("Scenarios use folder 'out', which cannot be used: Folder 'out' is declared with "
                        + "access 'read', which does not allow write");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireFolders(folders(Set.of("in"), Set.of()), files,
                Locale.ENGLISH))
                .hasMessageContaining("Folder 'in' is declared with access 'write', which does not allow read");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireFolders(folders(Set.of("gone"), Set.of()), files,
                Locale.forLanguageTag("es")))
                .hasMessage("Los escenarios usan la carpeta 'gone', que no se puede usar: La carpeta 'gone' no existe");
    }

    @Test
    @DisplayName("check runs the folder guard on the selected scenarios")
    void testCheckRefusesUnknownFolder(@TempDir Path folder) throws IOException {
        Files.writeString(folder.resolve("files.yaml"), """
                name: files
                steps:
                  - file.verify:
                      folder: hr-out
                      file: "*.csv"
                      expect: { rowCount: 1 }
                """);
        DirectoryScenarioSource source = new DirectoryScenarioSource(folder);

        assertThatThrownBy(() -> RealEnvironmentGuards.check(target(REAL_LDAP, REAL_SOAP, "dev"), source,
                List.of("files.yaml"), Locale.ENGLISH, new RestProperties(), new DatabaseProperties(),
                new SoapProperties(), new DelimitedFileConnector(Map.of()),
                new CommandConnector(Map.of(), null), CommandApproval.NONE, PURE))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageContaining("Scenarios use folder 'hr-out', which is not configured under idm.test.files");
    }
    // ------------------------------------------------------------------
    // Commands
    // ------------------------------------------------------------------

    private static CommandConnector commands(String... names) {
        Map<String, RegisteredCommand> registered = new java.util.LinkedHashMap<>();
        for (String name : names) {
            CommandDefinition definition = new CommandDefinition("tool-" + name, List.of(), Map.of(), null, null,
                    null, null, null, null);
            registered.put(name, RegisteredCommand.of(definition, definition));
        }
        return new CommandConnector(registered, null);
    }

    private static final String HOST_KEY =
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIPEtvLILSVo+9v/GfuL1fR6vi3DGgCgUeRdwijih1ZAs fixture";

    /** One remote command 'state' on host 'lab', whose resolved credential is {@code password} or {@code keyFile}. */
    private static CommandConnector remote(String hostName, boolean declared, String password, String keyFile,
                                           boolean badHost) {
        com.idm.test.connector.exec.client.HostDefinition resolved = new com.idm.test.connector.exec.client.HostDefinition(
                "localhost", 1, "idmtest", badHost ? null : HOST_KEY, password, keyFile, null, null);
        com.idm.test.connector.exec.client.HostDefinition written = new com.idm.test.connector.exec.client.HostDefinition(
                "localhost", 1, "idmtest", badHost ? null : HOST_KEY, password == null ? null : "${IDM_SSH_PASSWORD}",
                keyFile == null ? null : "${IDM_SSH_KEY}", null, null);
        com.idm.test.connector.exec.client.RegisteredHost host = com.idm.test.connector.exec.client.RegisteredHost
                .of("lab", resolved, written, java.util.Optional.empty());
        CommandDefinition definition = new CommandDefinition("/opt/dxcmd", List.of(), Map.of(), null, null, null, null,
                null, null, hostName);
        return new CommandConnector(Map.of("state", RegisteredCommand.of(definition, definition, declared ? host : null)),
                Map.of("lab", host), null);
    }

    private static final CommandApproval ALL = (name, hash) -> true;

    @Test
    @DisplayName("Commands: refuses a remote command whose host is not declared, naming the declared hosts")
    void testRemoteCommandUnknownHost() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireCommands(Set.of("state"),
                remote("nowhere", false, "pw", null, false), ALL, Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessage("Command 'state' runs on host 'nowhere', which is not declared under idm.test.hosts. "
                        + "Declared hosts: [lab]");
    }

    @Test
    @DisplayName("Commands: refuses a remote command whose host breaks a rule, without connecting")
    void testRemoteCommandBadHost() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireCommands(Set.of("state"),
                remote("lab", true, "pw", null, true), ALL, Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageContaining("Host 'lab' is not usable: host-key is required");
    }

    @Test
    @DisplayName("Commands: refuses a host whose credential does not resolve, naming the setting, never a value")
    void testRemoteCredentialMustResolve() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireCommands(Set.of("state"),
                remote("lab", true, " ", null, false), ALL, Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessage("Host 'lab' needs idm.test.hosts.lab.password: set the variable it names in secrets.env "
                        + "or the environment");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireCommands(Set.of("state"),
                remote("lab", true, null, "/nonexistent/id_ed25519", false), ALL, Locale.ENGLISH))
                .hasMessageContaining("idm.test.hosts.lab.private-key-file");
        assertThatCode(() -> RealEnvironmentGuards.requireCommands(Set.of("state"),
                remote("lab", true, "fake-pw", null, false), ALL, Locale.ENGLISH)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Commands: passes when every command used is registered and its definition approved here")
    void testCommandsPass() {
        CommandConnector connector = commands("start", "state");
        String stateHash = connector.command("state").orElseThrow().hash();
        String startHash = connector.command("start").orElseThrow().hash();
        CommandApproval approval = (name, hash) -> hash.equals(stateHash) || hash.equals(startHash);

        assertThatCode(() -> RealEnvironmentGuards.requireCommands(Set.of("start", "state"), connector, approval,
                Locale.ENGLISH)).doesNotThrowAnyException();
        assertThatCode(() -> RealEnvironmentGuards.requireCommands(Set.of(), null, null, Locale.ENGLISH))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Commands: refuses an unregistered command, naming the registered ones")
    void testCommandsUnknown() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireCommands(Set.of("stop"), commands("start"),
                CommandApproval.NONE, Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessage("Scenarios run command 'stop', which is not registered under idm.test.commands. "
                        + "Registered commands: [start]");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireCommands(Set.of("stop"), commands(),
                CommandApproval.NONE, Locale.ENGLISH))
                .hasMessageContaining("Registered commands: []");
    }

    @Test
    @DisplayName("Commands: refuses unapproved or changed definitions, naming them all, in either language")
    void testCommandsUnapproved() {
        CommandConnector connector = commands("start", "state", "stop");
        String startHash = connector.command("start").orElseThrow().hash();
        CommandApproval onlyStart = (name, hash) -> name.equals("start") && hash.equals(startHash);

        assertThatThrownBy(() -> RealEnvironmentGuards.requireCommands(Set.of("start", "state", "stop"), connector,
                onlyStart, Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageStartingWith("Scenarios run commands that are not approved on this machine, or whose "
                        + "definition changed since: [state, stop].")
                .hasMessageContaining("idmtest commands approve --profile <profile>");
        // An approval for another definition of the same name does not count.
        CommandApproval stale = (name, hash) -> name.equals("start") && hash.equals("0".repeat(64));
        assertThatThrownBy(() -> RealEnvironmentGuards.requireCommands(Set.of("start"), connector, stale,
                Locale.ENGLISH)).hasMessageContaining("[start]");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireCommands(Set.of("start"), connector,
                CommandApproval.NONE, Locale.forLanguageTag("es"))).hasMessageContaining("no están aprobados");
    }

    @Test
    @DisplayName("check runs the command guard on the selected scenarios")
    void testCheckRefusesUnapprovedCommand(@TempDir Path folder) throws IOException {
        Files.writeString(folder.resolve("cmd.yaml"), """
                name: cmd
                steps:
                  - exec.run:
                      command: start
                """);
        DirectoryScenarioSource source = new DirectoryScenarioSource(folder);

        assertThatThrownBy(() -> RealEnvironmentGuards.check(target(REAL_LDAP, REAL_SOAP, "dev"), source,
                List.of("cmd.yaml"), Locale.ENGLISH, new RestProperties(), new DatabaseProperties(),
                new SoapProperties(), new DelimitedFileConnector(Map.of()), commands("start"), CommandApproval.NONE, PURE))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageContaining("not approved on this machine");
    }

    // ----- Active Directory (ITF-33) -----

    private static MockEnvironment directory(String name, String type, String url) {
        MockEnvironment environment = target(null, null, "dev");
        environment.setProperty("idm.test.directories." + name + ".url", url);
        environment.setProperty("idm.test.directories." + name + ".base-dn", "DC=corp,DC=example");
        environment.setProperty("idm.test.directories." + name + ".user-dn", "CN=svc,DC=corp,DC=example");
        environment.setProperty("idm.test.directories." + name + ".password", "real-pass");
        if (type != null) {
            environment.setProperty("idm.test.directories." + name + ".type", type);
        }
        return environment;
    }

    private static ScenarioNeeds account(String directory, boolean password, boolean adOnly) {
        return new ScenarioNeeds(Set.of(directory), Set.of(), false, false, Set.of(), Set.of(), Set.of(), Set.of(),
                password ? Set.of(directory) : Set.of(), adOnly ? Set.of(directory) : Set.of());
    }

    @Test
    @DisplayName("An unknown directory type is refused, naming the directory")
    void testUnknownDirectoryTypeRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireEndpoints(directory("ad", "openldap", "ldaps://localhost:1"),
                account("ad", false, false)))
                .hasMessageContaining("ad").hasMessageContaining("openldap");
    }

    @Test
    @DisplayName("Passwords to an AD directory over ldap:// are refused before anything connects")
    void testAdPasswordOverLdapRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireEndpoints(
                directory("ad", "active-directory", "ldap://localhost:1"), account("ad", true, true)))
                .hasMessageContaining("ad").hasMessageContaining("ldaps://");
    }

    @Test
    @DisplayName("Passwords to an AD directory over ldaps:// pass")
    void testAdPasswordOverLdapsAllowed() {
        assertThatCode(() -> RealEnvironmentGuards.requireEndpoints(
                directory("ad", "active-directory", "ldaps://localhost:1"), account("ad", true, true)))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("password: or enabled: on a directory that isn't AD is refused")
    void testEnabledOnPlainDirectoryRefused() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireEndpoints(
                directory("edir", null, "ldaps://localhost:1"), account("edir", false, true)))
                .hasMessageContaining("edir").hasMessageContaining("active-directory");
    }

    @Test
    @DisplayName("login: on a plain directory over ldap:// is allowed")
    void testLoginOnPlainLdapAllowed() {
        assertThatCode(() -> RealEnvironmentGuards.requireEndpoints(
                directory("edir", null, "ldap://localhost:1"), account("edir", true, false)))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("A password policy the scenarios name must exist and be usable (ITF-78)")
    void testRequirePasswordPolicies() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("idm.test.password-policies.good.length", "12")
                .withProperty("idm.test.password-policies.short.length", "3");

        assertThatCode(() -> RealEnvironmentGuards.requirePasswordPolicies(Set.of("good"), env, java.util.Locale.ENGLISH))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> RealEnvironmentGuards.requirePasswordPolicies(Set.of("nope"), env, java.util.Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageContaining("nope");
        assertThatThrownBy(() -> RealEnvironmentGuards.requirePasswordPolicies(Set.of("short"), env, java.util.Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageContaining("short")
                .hasMessageContaining("length");
    }

    @Test
    @DisplayName("An encryption key the scenarios name must exist and be usable, and is never shown (ITF-78)")
    void testRequireEncryptionKeys() {
        String good = java.util.Base64.getEncoder().encodeToString(new byte[32]);
        MockEnvironment env = new MockEnvironment()
                .withProperty("idm.test.encryption.good.key", good)
                .withProperty("idm.test.encryption.bad.key", "abcdefgh")
                .withProperty("idm.test.encryption.unset.key", "${IDM_TEST_UNSET_KEY}");

        assertThatCode(() -> RealEnvironmentGuards.requireEncryptionKeys(Set.of("good"), env, java.util.Locale.ENGLISH))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> RealEnvironmentGuards.requireEncryptionKeys(Set.of("nope"), env, java.util.Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageContaining("idm.test.encryption.nope.key");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireEncryptionKeys(Set.of("bad"), env, java.util.Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageContaining("bad")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("abcdefgh"));
        assertThatThrownBy(() -> RealEnvironmentGuards.requireEncryptionKeys(Set.of("unset"), env, java.util.Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageContaining("idm.test.encryption.unset.key");
    }

    @Test
    @DisplayName("A login target needs its path, username and password set (ITF-78)")
    void testLoginCredentialsRequired() {
        RestProperties rest = new RestProperties();
        RestProperties.RestApiConfig config = new RestProperties.RestApiConfig();
        config.setBaseUrl("https://api.example.com/api");
        RestProperties.LoginConfig login = new RestProperties.LoginConfig();
        login.setPath("/auth-server/login");
        login.setUsername("svc");
        config.setLogin(login);
        rest.getRest().put("usermgmt", config);

        assertThatThrownBy(() -> RealEnvironmentGuards.requireCredentials(Set.of("usermgmt"), false, rest,
                new SoapProperties(), new MockEnvironment(), java.util.Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageContaining("idm.test.rest.usermgmt.login.password");

        login.setPassword("${IDM_TEST_REST_USERMGMT_LOGIN_PASSWORD}");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireCredentials(Set.of("usermgmt"), false, rest,
                new SoapProperties(), new MockEnvironment(), java.util.Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageContaining("idm.test.rest.usermgmt.login.password");

        login.setPassword("Real-Pass-1");
        assertThatCode(() -> RealEnvironmentGuards.requireCredentials(Set.of("usermgmt"), false, rest,
                new SoapProperties(), new MockEnvironment(), java.util.Locale.ENGLISH))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("A login block left with only its password doesn't make a basic target a login target (ITF-78 review)")
    void testPasswordOnlyLoginBlockIsBasic() {
        RestProperties rest = new RestProperties();
        RestProperties.RestApiConfig config = new RestProperties.RestApiConfig();
        config.setBaseUrl("https://api.example.com/api");
        config.setUsername("svc");
        config.setPassword("Real-Pass-1");
        RestProperties.LoginConfig leftover = new RestProperties.LoginConfig();
        leftover.setPassword("old-login-pass");
        config.setLogin(leftover);
        rest.getRest().put("usermgmt", config);

        assertThatCode(() -> RealEnvironmentGuards.requireCredentials(Set.of("usermgmt"), false, rest,
                new SoapProperties(), new MockEnvironment(), java.util.Locale.ENGLISH))
                .doesNotThrowAnyException();
    }

    private static FunctionEnvironment functionEnvironment(boolean approved) {
        return new FunctionEnvironment(FunctionLibrary.empty(), JavaClassList.of(JavaClassList.DEFAULT_PATTERNS), null,
                Map.of(), FunctionEnvironment.DEFAULT_TIMEOUT, "abc123", hash -> approved && hash.equals("abc123"),
                "run");
    }

    @Test
    @DisplayName("Functions: refuses a function.call scenario when the library is not approved, naming the hash")
    void testFunctionsNotApproved() {
        assertThatThrownBy(() -> RealEnvironmentGuards.requireFunctions(true, functionEnvironment(false),
                Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class)
                .hasMessageContaining("abc123")
                .hasMessageContaining("not approved");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireFunctions(true, functionEnvironment(false),
                Locale.forLanguageTag("es")))
                .hasMessageContaining("abc123")
                .hasMessageContaining("no está aprobada");
        assertThatThrownBy(() -> RealEnvironmentGuards.requireFunctions(true, null, Locale.ENGLISH))
                .isInstanceOf(RealEnvironmentGuards.Refusal.class);
    }

    @Test
    @DisplayName("Functions: passes when no scenario calls a function, or the library is approved")
    void testFunctionsPass() {
        assertThatCode(() -> RealEnvironmentGuards.requireFunctions(false, functionEnvironment(false), Locale.ENGLISH))
                .doesNotThrowAnyException();
        assertThatCode(() -> RealEnvironmentGuards.requireFunctions(false, null, Locale.ENGLISH))
                .doesNotThrowAnyException();
        assertThatCode(() -> RealEnvironmentGuards.requireFunctions(true, functionEnvironment(true), Locale.ENGLISH))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Functions: the needs say whether any step, cleanup included, is a function.call")
    void testNeedsFunctionCalls() {
        Scenario with = ScenarioLoader.load(new ByteArrayInputStream("""
                name: calls
                steps:
                  - function.call:
                      function: f
                """.getBytes(StandardCharsets.UTF_8)), "with.yaml");
        Scenario inCleanup = ScenarioLoader.load(new ByteArrayInputStream("""
                name: cleanup calls
                steps:
                  - ldap.verify:
                      dn: cn=a
                      exists: true
                cleanup:
                  - function.call:
                      function: f
                """.getBytes(StandardCharsets.UTF_8)), "cleanup.yaml");
        Scenario without = ScenarioLoader.load(new ByteArrayInputStream("""
                name: none
                steps:
                  - ldap.verify:
                      dn: cn=a
                      exists: true
                """.getBytes(StandardCharsets.UTF_8)), "without.yaml");

        assertThat(ScenarioNeeds.of(List.of(with)).functionCalls()).isTrue();
        assertThat(ScenarioNeeds.of(List.of(inCleanup)).functionCalls()).isTrue();
        assertThat(ScenarioNeeds.of(List.of(without)).functionCalls()).isFalse();
        assertThat(ScenarioNeeds.of(List.of(without, with)).functionCalls()).isTrue();
    }
}
