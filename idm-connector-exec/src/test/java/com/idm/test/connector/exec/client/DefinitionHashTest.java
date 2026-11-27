package com.idm.test.connector.exec.client;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;

class DefinitionHashTest {

    static final String KEY = HostRulesTest.KEY;
    static final String OTHER_KEY_BASE64 = "AAAAC3NzaC1lZDI1NTE5AAAAIBbbqBcxZ1t2qkCkJgBMaGB7XV7r0CnBdm2Wm5gBuy5h";

    static CommandDefinition local() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("driver", "[A-Za-z]+");
        params.put("state", "[0-9]");
        Map<String, String> env = new LinkedHashMap<>();
        env.put("DXCMD_HOME", "/opt/dxcmd");
        env.put("SECRET", "${IDM_SECRET}");
        return new CommandDefinition("/opt/novell/eDirectory/bin/dxcmd",
                List.of("-user", "admin", "-password", "${IDM_DXCMD_PASSWORD}", "{driver}", "{state}"), params, env,
                "/tmp", Duration.ofSeconds(30), 65536L, List.of(0, 1), "UTF-8");
    }

    static CommandDefinition remote() {
        return new CommandDefinition("/opt/novell/eDirectory/bin/dxcmd", List.of("-getstate", "{driver}"),
                Map.of("driver", "[A-Za-z]+"), null, null, Duration.ofSeconds(30), null, null, null, "idm-server");
    }

    static HostDefinition host() {
        return new HostDefinition("idm.lab.example.org", 22, "idmtest", KEY, "${IDM_SSH_PASSWORD}", null, null,
                Duration.ofSeconds(10));
    }

    static HostDefinition keyHost() {
        return new HostDefinition("idm.lab.example.org", 22, "idmtest", KEY, null, "${KEY_FILE}", "${KEY_PASS}",
                Duration.ofSeconds(10));
    }

    /** Computed by DefinitionHash before ITF-75 changed it: local approvals must stay valid. */
    @Test
    void testV1Unchanged() {
        assertThat(DefinitionHash.of(local())).isEqualTo("7defd9d1aa244b5edf6f476cc3a333da54eaf0ca9f66c0044f20008b5a03e0db");
    }

    private static HostDefinition with(HostDefinition h, String field, String value) {
        return new HostDefinition(
                field.equals("address") ? value : h.address(),
                field.equals("port") ? Integer.valueOf(value) : h.port(),
                field.equals("user") ? value : h.user(),
                field.equals("host-key") ? value : h.hostKey(),
                field.equals("password") ? value : h.password(),
                field.equals("private-key-file") ? value : h.privateKeyFile(),
                field.equals("private-key-passphrase") ? value : h.privateKeyPassphrase(),
                field.equals("connect-timeout") ? Duration.parse(value) : h.connectTimeout());
    }

    /** Each host change, applied to the password host or the key host. */
    static Map<String, UnaryOperator<HostDefinition>> hostChanges() {
        Map<String, UnaryOperator<HostDefinition>> changes = new LinkedHashMap<>();
        changes.put("address", h -> with(h, "address", "evil.example.org"));
        changes.put("port", h -> with(h, "port", "2222"));
        changes.put("user", h -> with(h, "user", "root"));
        changes.put("connect-timeout", h -> with(h, "connect-timeout", "PT20S"));
        changes.put("host-key", h -> with(h, "host-key", "ssh-ed25519 " + OTHER_KEY_BASE64));
        changes.put("credential kind", h -> h.password() != null ? keyHost() : host());
        changes.put("password reference", h -> with(h, "password", "${OTHER_PASSWORD}"));
        return changes;
    }

    @Test
    void testV2CoversEveryHostField() {
        String base = DefinitionHash.of(remote(), "idm-server", host());
        hostChanges().forEach((what, change) -> assertThat(DefinitionHash.of(remote(), "idm-server", change.apply(host())))
                .as(what).isNotEqualTo(base));
        String keyBase = DefinitionHash.of(remote(), "idm-server", keyHost());
        assertThat(DefinitionHash.of(remote(), "idm-server", with(keyHost(), "private-key-file", "/k"))).isNotEqualTo(keyBase);
        assertThat(DefinitionHash.of(remote(), "idm-server", with(keyHost(), "private-key-passphrase", "${X}")))
                .isNotEqualTo(keyBase);
        assertThat(DefinitionHash.of(remote(), "other-name", host())).isNotEqualTo(base);
    }

    @Test
    void testV2IgnoresLabelCommentAndWhitespace() {
        String base = DefinitionHash.of(remote(), "idm-server", host());
        String[] parts = KEY.split(" ");
        assertThat(DefinitionHash.of(remote(), "idm-server", with(host(), "host-key", parts[0] + " " + parts[1])))
                .isEqualTo(base);
        assertThat(DefinitionHash.of(remote(), "idm-server", with(host(), "host-key",
                "  " + parts[0] + "   " + parts[1] + "   another comment "))).isEqualTo(base);
    }

    @Test
    void testV2DiffersFromV1() {
        CommandDefinition hostless = new CommandDefinition(remote().executable(), remote().args(), remote().params(),
                null, null, remote().timeout(), null, null, null);
        assertThat(DefinitionHash.of(remote(), "idm-server", host())).isNotEqualTo(DefinitionHash.of(hostless));
    }

    @Test
    void testHostHashCoversTheSameFields() {
        String base = HostHash.of("idm-server", host());
        hostChanges().forEach((what, change) -> assertThat(HostHash.of("idm-server", change.apply(host())))
                .as(what).isNotEqualTo(base));
        assertThat(HostHash.of("other-name", host())).isNotEqualTo(base);
        assertThat(HostHash.of("idm-server", host())).isNotEqualTo(DefinitionHash.of(remote(), "idm-server", host()));
    }

    @Test
    void testSecretValuesNotHashed() {
        HostDefinition one = with(host(), "password", "fake-ssh-pw-1");
        HostDefinition two = with(host(), "password", "fake-ssh-pw-2");
        RegisteredHost a = RegisteredHost.of("idm-server", one, host(), java.util.Optional.empty());
        RegisteredHost b = RegisteredHost.of("idm-server", two, host(), java.util.Optional.empty());
        assertThat(a.hash()).isEqualTo(b.hash());
        assertThat(RegisteredCommand.of(remote(), remote(), a).hash()).isEqualTo(RegisteredCommand.of(remote(), remote(), b).hash())
                .isEqualTo(DefinitionHash.of(remote(), "idm-server", host()));
    }

    @Test
    void testRemoteDefinitionNeedsItsHost() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> DefinitionHash.of(remote()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
