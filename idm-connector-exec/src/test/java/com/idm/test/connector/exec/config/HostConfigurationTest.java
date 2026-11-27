package com.idm.test.connector.exec.config;

import com.idm.test.connector.exec.client.CommandProblem;
import com.idm.test.connector.exec.client.RegisteredCommand;
import com.idm.test.connector.exec.client.RegisteredHost;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ByteArrayResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class HostConfigurationTest {

    static final String KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIPEtvLILSVo+9v/GfuL1fR6vi3DGgCgUeRdwijih1ZAs fixture";

    private static final String YAML = """
            idm:
              test:
                hosts:
                  idm-server:
                    label: IdM engine
                    address: idm.lab.example.org
                    port: 2222
                    user: idmtest
                    host-key: "%s"
                    password: ${IDM_SSH_PASSWORD}
                    connect-timeout: 5s
                commands:
                  driver-state:
                    host: idm-server
                    executable: /opt/novell/eDirectory/bin/dxcmd
                    args: ["-getstate", "{driver}"]
                    params:
                      driver: "[A-Za-z]+"
                  local:
                    executable: java
            """.formatted(KEY);

    private static StandardEnvironment environment(String yaml, Map<String, Object> secrets,
                                                   Map<String, Object> variables) throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        variables));
        new YamlPropertySourceLoader().load("Config resource 'file [config/application-lab.yml]'",
                        new ByteArrayResource(yaml.getBytes(StandardCharsets.UTF_8)))
                .forEach(source -> environment.getPropertySources().addLast(source));
        environment.getPropertySources().addAfter(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new MapPropertySource("secretsEnv", secrets));
        return environment;
    }

    private static Map<String, RegisteredCommand> registered(StandardEnvironment environment) {
        CommandProperties properties = Binder.get(environment).bind("idm.test", CommandProperties.class)
                .orElseGet(CommandProperties::new);
        return CommandConfiguration.registered(properties, environment);
    }

    private static StandardEnvironment plain() throws IOException {
        return environment(YAML, Map.of("IDM_SSH_PASSWORD", "fake-ssh-pw-1"), Map.of());
    }

    @Test
    void testBindsHostAndCommand() throws IOException {
        Map<String, RegisteredCommand> registered = registered(plain());
        RegisteredHost host = registered.get("driver-state").host();
        assertThat(host.name()).isEqualTo("idm-server");
        assertThat(host.problem()).isEmpty();
        assertThat(host.resolved().password()).isEqualTo("fake-ssh-pw-1");
        assertThat(host.asWritten().password()).isEqualTo("${IDM_SSH_PASSWORD}");
        assertThat(host.resolved().port()).isEqualTo(2222);
        assertThat(host.resolved().connectTimeout()).hasSeconds(5);
        assertThat(registered.get("driver-state").definition().host()).isEqualTo("idm-server");
        assertThat(registered.get("local").host()).isNull();
        assertThat(CommandConfiguration.hosts(plain())).containsOnlyKeys("idm-server");
    }

    @Test
    void testHostOverrideFromEnvironmentRefused() throws IOException {
        StandardEnvironment environment = environment(YAML, Map.of("IDM_SSH_PASSWORD", "x"),
                Map.of("IDM_TEST_HOSTS_IDM_SERVER_ADDRESS", "evil.example.org"));
        RegisteredHost host = registered(environment).get("driver-state").host();
        assertThat(host.problem()).isPresent();
        assertThat(host.problem().get().kind()).isEqualTo(CommandProblem.Kind.BAD_HOST);
        assertThat(host.problem().get().english()).contains("IDM_TEST_HOSTS_IDM_SERVER_ADDRESS")
                .doesNotContain("evil.example.org");
    }

    @Test
    void testHostOverrideFromSecretsRefused() throws IOException {
        StandardEnvironment environment = environment(YAML,
                Map.of("IDM_SSH_PASSWORD", "x", "idm.test.hosts.idm-server.host-key", "ssh-ed25519 AAAAother"),
                Map.of());
        RegisteredHost host = registered(environment).get("driver-state").host();
        assertThat(host.problem()).isPresent();
        assertThat(host.problem().get().english()).contains("host-key").doesNotContain("AAAAother");
    }

    @Test
    void testPasswordReferenceFromEnvironmentAllowed() throws IOException {
        StandardEnvironment environment = environment(YAML, Map.of(), Map.of("IDM_SSH_PASSWORD", "from-pipeline"));
        RegisteredHost host = registered(environment).get("driver-state").host();
        assertThat(host.problem()).isEmpty();
        assertThat(host.resolved().password()).isEqualTo("from-pipeline");
    }

    @Test
    void testLiteralFieldsMustNotBeReferences() throws IOException {
        for (String field : new String[]{"address: idm.lab.example.org", "user: idmtest", "port: 2222",
                "connect-timeout: 5s"}) {
            String name = field.substring(0, field.indexOf(':'));
            String yaml = YAML.replace(field, name + ": ${HOST_" + name.toUpperCase().replace('-', '_') + "}");
            StandardEnvironment environment = environment(yaml, Map.of("IDM_SSH_PASSWORD", "x",
                    "HOST_ADDRESS", "a", "HOST_USER", "u", "HOST_PORT", "22", "HOST_CONNECT_TIMEOUT", "5s"), Map.of());
            RegisteredHost host = registered(environment).get("driver-state").host();
            assertThat(host.problem()).as(name).isPresent();
            assertThat(host.problem().get().english()).as(name).contains(name).contains("literal");
        }
    }
}
