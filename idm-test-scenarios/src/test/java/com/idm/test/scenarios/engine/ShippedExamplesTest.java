package com.idm.test.scenarios.engine;

import com.idm.test.connector.ldap.client.LdapDirectories;
import com.idm.test.engine.ScenarioLoader;
import com.idm.test.engine.spi.StepType;
import com.idm.test.engine.steps.LdapCreateStep;
import com.idm.test.engine.steps.LdapDeleteStep;
import com.idm.test.engine.steps.LdapUpdateStep;
import com.idm.test.engine.steps.LdapVerifyStep;
import com.idm.test.wiring.EngineFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;

/** The scenarios the guides ship load and validate, so a guide never hands out a broken one. */
@DisplayName("Scenarios shipped with the guides")
class ShippedExamplesTest {

    @Test
    @DisplayName("The Active Directory check validates (ITF-33)")
    void testAdSmokeValidates() throws Exception {
        LdapDirectories none = LdapDirectories.ofConnectors(Map.of(), null);
        Map<String, StepType> registry = new LinkedHashMap<>();
        for (StepType step : new StepType[]{new LdapCreateStep(none), new LdapVerifyStep(none),
                new LdapUpdateStep(none), new LdapDeleteStep(none)}) {
            registry.put(step.name(), step);
        }
        try (InputStream yaml = Files.newInputStream(Path.of("..", "docs", "guides", "examples", "ad-smoke.yaml"))) {
            var scenario = ScenarioLoader.load(yaml, "ad-smoke.yaml");
            assertThatCode(() -> EngineFactory.validator(registry).validate(scenario, "ad-smoke.yaml"))
                    .doesNotThrowAnyException();
        }
    }

    @Test
    @DisplayName("Validation refuses a cleanup ldap.delete with neither dn nor find (ITF-33 review)")
    void testDeleteWithoutDnOrFindRefused() {
        LdapDirectories none = LdapDirectories.ofConnectors(Map.of(), null);
        Map<String, StepType> registry = Map.of("ldap.delete", new LdapDeleteStep(none), "ldap.create", new LdapCreateStep(none));
        var scenario = ScenarioLoader.load(new java.io.ByteArrayInputStream("""
                name: x
                steps:
                  - ldap.create: { dn: cn=a }
                cleanup:
                  - ldap.delete: { directory: ad }
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8)), "x.yaml");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> EngineFactory.validator(registry).validate(scenario, "x.yaml"))
                .hasMessageContaining("neither 'dn' nor 'find'");
    }

    @Test
    @DisplayName("The login-token API example validates and names its key and policy (ITF-78)")
    void testUsermgmtLoginValidates() throws Exception {
        com.idm.test.connector.rest.client.IdmRestConnector connector =
                new com.idm.test.connector.rest.client.IdmRestConnector(org.springframework.web.client.RestClient.create());
        com.idm.test.connector.rest.config.RestProperties properties = new com.idm.test.connector.rest.config.RestProperties();
        com.idm.test.connector.rest.client.RestAuthenticator authenticator =
                com.idm.test.connector.rest.client.RestAuthenticator.withoutOAuth();
        Map<String, StepType> registry = new LinkedHashMap<>();
        for (StepType step : new StepType[]{
                new com.idm.test.engine.steps.RestRequestStep(connector, properties, authenticator),
                new com.idm.test.engine.steps.RestVerifyStep(connector, properties, authenticator),
                new com.idm.test.engine.steps.HttpRequestStep(connector, properties, authenticator)}) {
            registry.put(step.name(), step);
        }
        try (InputStream yaml = Files.newInputStream(Path.of("..", "docs", "guides", "examples", "usermgmt-login.yaml"))) {
            var scenario = ScenarioLoader.load(yaml, "usermgmt-login.yaml");
            assertThatCode(() -> EngineFactory.validator(registry).validate(scenario, "usermgmt-login.yaml"))
                    .doesNotThrowAnyException();
            var needs = com.idm.test.wiring.ScenarioNeeds.of(java.util.List.of(scenario));
            org.assertj.core.api.Assertions.assertThat(needs.restTargets()).containsExactly("usermgmt");
            org.assertj.core.api.Assertions.assertThat(needs.encryptionKeys()).containsExactly("usermgmt");
            org.assertj.core.api.Assertions.assertThat(needs.passwordPolicies()).containsExactly("usermgmt");
        }
    }
}
