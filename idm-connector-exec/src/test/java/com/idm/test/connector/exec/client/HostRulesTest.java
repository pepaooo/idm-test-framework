package com.idm.test.connector.exec.client;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class HostRulesTest {

    static final String KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIPEtvLILSVo+9v/GfuL1fR6vi3DGgCgUeRdwijih1ZAs fixture";
    static final String SECRET = "fake-ssh-pw-1";

    static HostDefinition written(String address, String user, String key, String password, String keyFile,
                                  String passphrase) {
        return new HostDefinition(address, 22, user, key, password, keyFile, passphrase, Duration.ofSeconds(10));
    }

    static HostDefinition good() {
        return written("idm.lab.example.org", "idmtest", KEY, "${IDM_SSH_PASSWORD}", null, null);
    }

    static HostDefinition resolvedOf(HostDefinition w) {
        return new HostDefinition(w.address(), w.port(), w.user(), w.hostKey(),
                w.password() == null ? null : SECRET, w.privateKeyFile(),
                w.privateKeyPassphrase() == null ? null : "fake-passphrase", w.connectTimeout());
    }

    private static Optional<CommandProblem> check(String name, HostDefinition written) {
        return HostRules.check(name, written, resolvedOf(written));
    }

    private static void refused(HostDefinition written, String naming) {
        Optional<CommandProblem> problem = check("idm-server", written);
        assertThat(problem).as(naming).isPresent();
        assertThat(problem.get().kind()).isEqualTo(CommandProblem.Kind.BAD_HOST);
        assertThat(problem.get().values().get(0)).isEqualTo("idm-server");
        assertThat(problem.get().english()).contains(naming).doesNotContain(SECRET)
                .doesNotContain("AAAAC3NzaC1lZDI1NTE5AAAAIPEt");
    }

    @Test
    void testGoodHostPasses() {
        assertThat(check("idm-server", good())).isEmpty();
        assertThat(check("idm-server", written("h", "u", KEY, null, "${KEY_FILE}", "${KEY_PASS}"))).isEmpty();
        assertThat(check("idm-server", written("h", "u", KEY, null, "/home/me/.ssh/id_ed25519", null))).isEmpty();
    }

    @Test
    void testRequiredFields() {
        refused(written(null, "u", KEY, "${P}", null, null), "address");
        refused(written(" ", "u", KEY, "${P}", null, null), "address");
        refused(written("h", null, KEY, "${P}", null, null), "user");
        refused(written("h", "u", null, "${P}", null, null), "host-key");
    }

    @Test
    void testBadHostKey() {
        refused(written("h", "u", "ssh-dss AAAA", "${P}", null, null), "host-key");
    }

    @Test
    void testExactlyOneCredential() {
        refused(written("h", "u", KEY, null, null, null), "password");
        refused(written("h", "u", KEY, "${P}", "${F}", null), "private-key-file");
    }

    @Test
    void testSecretsMustBeOneReference() {
        refused(written("h", "u", KEY, SECRET, null, null), "password");
        refused(written("h", "u", KEY, "pre${P}", null, null), "password");
        refused(written("h", "u", KEY, "${P:default}", null, null), "password");
        refused(written("h", "u", KEY, null, "${F}", "literal-pass"), "private-key-passphrase");
    }

    @Test
    void testPpkRefused() {
        Optional<CommandProblem> problem = check("idm-server", written("h", "u", KEY, null, "C:/keys/lab.ppk", null));
        assertThat(problem).isPresent();
        assertThat(problem.get().english()).contains("puttygen C:/keys/lab.ppk -O private-openssh");
    }

    @Test
    void testHostName() {
        Optional<CommandProblem> problem = check("a.b", good());
        assertThat(problem).isPresent();
        assertThat(problem.get().kind()).isEqualTo(CommandProblem.Kind.BAD_HOST);
    }
}
