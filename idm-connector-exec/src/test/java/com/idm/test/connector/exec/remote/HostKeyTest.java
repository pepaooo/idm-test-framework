package com.idm.test.connector.exec.remote;

import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HostKeyTest {

    static final String FIXTURE = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIPEtvLILSVo+9v/GfuL1fR6vi3DGgCgUeRdwijih1ZAs fixture";
    /** As {@code ssh-keygen -lf} printed it for {@link #FIXTURE}. */
    static final String FIXTURE_FINGERPRINT = "SHA256:qEJXrtUDM2Tp1vROnkyqBu+6e/X+wQbrJv/AipOJygU";

    static KeyPair ed25519() throws Exception {
        return KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256);
    }

    static KeyPair ec256() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    static KeyPair rsa() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(3072);
        return generator.generateKeyPair();
    }

    @Test
    void testParsesEachType() throws Exception {
        record Case(KeyPair pair, String type) {
        }
        for (Case c : new Case[]{new Case(ed25519(), "ssh-ed25519"), new Case(ec256(), "ecdsa-sha2-nistp256"),
                new Case(rsa(), "ssh-rsa")}) {
            String line = PublicKeyEntry.toString(c.pair().getPublic()) + "  my comment";
            HostKey key = HostKey.parse(line);
            assertThat(key.type()).isEqualTo(c.type());
            assertThat(key.matches(c.pair().getPublic())).isTrue();
            assertThat(key.matches(ed25519().getPublic())).isFalse();
            assertThat(key.normalized()).doesNotContain("comment").doesNotContain("  ")
                    .isEqualTo(PublicKeyEntry.toString(c.pair().getPublic()));
        }
    }

    @Test
    void testFingerprintMatchesSshKeygen() {
        assertThat(HostKey.parse(FIXTURE).fingerprint()).isEqualTo(FIXTURE_FINGERPRINT);
        assertThat(HostKey.fingerprint(HostKey.parse(FIXTURE).publicKey())).isEqualTo(FIXTURE_FINGERPRINT);
    }

    @Test
    void testRejects() {
        String base64 = "AAAAC3NzaC1lZDI1NTE5AAAAIPEtvLILSVo+9v/GfuL1fR6vi3DGgCgUeRdwijih1ZAs";
        String[] bad = {"", "   ", "ssh-ed25519", "ssh-ed25519 !!!notbase64", "ssh-dss " + base64,
                FIXTURE + "\n" + FIXTURE, "ssh-rsa " + base64};
        java.util.Set<String> reasons = new java.util.HashSet<>();
        for (String text : bad) {
            assertThatThrownBy(() -> HostKey.parse(text)).as(text)
                    .isInstanceOf(IllegalArgumentException.class)
                    .satisfies(e -> {
                        assertThat(e.getMessage()).doesNotContain(base64).doesNotContain("!!!");
                        reasons.add(e.getMessage());
                    });
        }
        assertThat(reasons).hasSizeGreaterThanOrEqualTo(4);
    }

    @Test
    void testRsaSignatures() throws Exception {
        assertThat(HostKey.parse(PublicKeyEntry.toString(rsa().getPublic())).signatureAlgorithms())
                .containsExactly("rsa-sha2-512", "rsa-sha2-256");
        assertThat(HostKey.parse(FIXTURE).signatureAlgorithms()).containsExactly("ssh-ed25519");
    }
}
