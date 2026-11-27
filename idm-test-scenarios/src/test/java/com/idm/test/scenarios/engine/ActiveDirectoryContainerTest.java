package com.idm.test.scenarios.engine;

import com.idm.test.connector.ldap.client.LdapDirectories;
import com.idm.test.connector.ldap.config.LdapConfiguration;
import com.idm.test.connector.ldap.config.LdapDirectoriesProperties;
import com.idm.test.connector.ldap.config.LdapProperties;
import com.idm.test.core.config.TestExecutorProperties;
import com.idm.test.core.engine.TestExecutor;
import com.idm.test.engine.ScenarioEngine;
import com.idm.test.engine.ScenarioLoader;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.result.ScenarioResult;
import com.idm.test.engine.spi.StepType;
import com.idm.test.engine.steps.LdapCreateStep;
import com.idm.test.engine.steps.LdapDeleteStep;
import com.idm.test.engine.steps.LdapUpdateStep;
import com.idm.test.engine.steps.LdapVerifyStep;
import com.idm.test.utils.data.TestDataGenerator;
import com.idm.test.wiring.EngineFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The ldap.* steps against Samba's Active Directory (ITF-33): the shipped AD check
 * ({@code docs/guides/examples/ad-smoke.yaml}) itself, group membership, and a password the policy
 * refuses. Samba enforces what the embedded tests cannot: unicodePwd only over LDAPS, an enabled
 * account only with a password, userAccountControl, AD's login reason codes. It is not Windows:
 * password policy and lockout details differ. Skipped without Docker.
 */
@DisplayName("ldap.* steps against Samba Active Directory")
class ActiveDirectoryContainerTest {

    /** Pinned by digest: the image publishes only "latest" (checked 2026-11-27, Samba 4.23.8). */
    static final String IMAGE =
            "smblds/smblds@sha256:7505040ac156d968f58b6ad55633cfc0abbee21521405fc8a66b77999f165492";
    private static final String ADMIN_PASSWORD = "Fake-Admin-Pass-77";
    private static final String DOMAIN_DN = "DC=samdom,DC=example,DC=com";
    private static final String BASE_DN = "OU=idmtest," + DOMAIN_DN;
    private static final String GROUP = "idmtest-finance";

    private static GenericContainer<?> samba;
    private static SSLContext previousDefault;
    private static LdapDirectories directories;

    @BeforeAll
    static void start() throws Exception {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is not available");
        samba = new GenericContainer<>(DockerImageName.parse(IMAGE))
                .withEnv("REALM", "SAMDOM.EXAMPLE.COM")
                .withEnv("DOMAIN", "SAMDOM")
                .withEnv("ADMINPASS", ADMIN_PASSWORD)
                .withExposedPorts(636)
                .waitingFor(Wait.forLogMessage(".*samba version .* started.*", 1)
                        .withStartupTimeout(Duration.ofMinutes(2)));
        samba.start();
        exec("samba-tool", "ou", "add", BASE_DN);
        exec("samba-tool", "group", "add", GROUP, "--groupou=OU=idmtest");
        trustContainerCertificate(certificate());

        LdapProperties ad = new LdapProperties();
        ad.setType("active-directory");
        ad.setUrl("ldaps://" + samba.getHost() + ":" + samba.getMappedPort(636));
        ad.setBaseDn(BASE_DN);
        ad.setUserDn("CN=Administrator,CN=Users," + DOMAIN_DN);
        ad.setPassword(ADMIN_PASSWORD);
        ad.setPooled(false);
        LdapDirectoriesProperties named = new LdapDirectoriesProperties();
        named.setDirectories(new LinkedHashMap<>(Map.of("ad", ad)));
        directories = new LdapConfiguration().ldapDirectories(new LdapProperties(), named);
        awaitLdaps();
    }

    @AfterAll
    static void stop() {
        if (previousDefault != null) {
            SSLContext.setDefault(previousDefault);
        }
        if (directories != null) {
            directories.close();
        }
        if (samba != null) {
            samba.stop();
        }
    }

    private static Container.ExecResult exec(String... command) throws Exception {
        Container.ExecResult result = samba.execInContainer(command);
        assertThat(result.getExitCode()).as(String.join(" ", command) + ": " + result.getStderr()).isZero();
        return result;
    }

    /** Samba writes its self-signed certificate when it starts its TLS service, just after "started". */
    private static X509Certificate certificate() throws Exception {
        long until = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (true) {
            Container.ExecResult pem = samba.execInContainer("cat", "/var/lib/samba/private/tls/cert.pem");
            if (pem.getExitCode() == 0 && pem.getStdout().contains("BEGIN CERTIFICATE")) {
                return (X509Certificate) CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(pem.getStdout().getBytes(StandardCharsets.US_ASCII)));
            }
            if (System.nanoTime() > until) {
                throw new IllegalStateException("Samba wrote no TLS certificate: " + pem.getStderr());
            }
            Thread.sleep(500);
        }
    }

    /**
     * Makes this JVM's default TLS context trust the container's certificate, for this class only
     * ({@link #stop} restores the previous one). The certificate names the container's own host
     * name, not localhost, so only the chain is checked, not the name: test-only, never in main code.
     */
    private static void trustContainerCertificate(X509Certificate certificate) throws Exception {
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        store.setCertificateEntry("samba", certificate);
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        X509TrustManager chain = (X509TrustManager) factory.getTrustManagers()[0];
        X509ExtendedTrustManager chainOnly = new X509ExtendedTrustManager() {
            @Override
            public void checkServerTrusted(X509Certificate[] certs, String authType, Socket socket) throws CertificateException {
                chain.checkServerTrusted(certs, authType);
            }

            @Override
            public void checkServerTrusted(X509Certificate[] certs, String authType, SSLEngine engine) throws CertificateException {
                chain.checkServerTrusted(certs, authType);
            }

            @Override
            public void checkServerTrusted(X509Certificate[] certs, String authType) throws CertificateException {
                chain.checkServerTrusted(certs, authType);
            }

            @Override
            public void checkClientTrusted(X509Certificate[] certs, String authType, Socket socket) throws CertificateException {
                throw new CertificateException("not a server");
            }

            @Override
            public void checkClientTrusted(X509Certificate[] certs, String authType, SSLEngine engine) throws CertificateException {
                throw new CertificateException("not a server");
            }

            @Override
            public void checkClientTrusted(X509Certificate[] certs, String authType) throws CertificateException {
                throw new CertificateException("not a server");
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return chain.getAcceptedIssuers();
            }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new javax.net.ssl.TrustManager[]{chainOnly}, null);
        previousDefault = SSLContext.getDefault();
        SSLContext.setDefault(context);
    }

    /** Samba's LDAPS listener may lag its log line; the first search that answers says it is up. */
    private static void awaitLdaps() throws InterruptedException {
        long until = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!directories.connector("ad").orElseThrow().find(Map.of("cn", GROUP)).isSuccess()) {
            if (System.nanoTime() > until) {
                throw new IllegalStateException("Samba's LDAPS did not answer");
            }
            Thread.sleep(500);
        }
    }

    private static ScenarioEngine engine() {
        Map<String, StepType> registry = new LinkedHashMap<>();
        for (StepType step : new StepType[]{new LdapCreateStep(directories), new LdapVerifyStep(directories),
                new LdapUpdateStep(directories), new LdapDeleteStep(directories)}) {
            registry.put(step.name(), step);
        }
        return EngineFactory.engine(registry, new TestDataGenerator(), new TestExecutor(), new TestExecutorProperties());
    }

    private static Scenario scenario(String yaml, String name) {
        return ScenarioLoader.load(new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)), name);
    }

    @Test
    @DisplayName("The shipped AD check passes: create, find, enabled, login, disable, enable, reset, a wrong password refused")
    void testShippedAdCheck() throws Exception {
        String yaml = Files.readString(Path.of("..", "docs", "guides", "examples", "ad-smoke.yaml"));
        ScenarioEngine engine = engine();

        ScenarioResult result = engine.run(scenario(yaml, "ad-smoke.yaml"), "ad-smoke.yaml");

        assertThat(result.success()).as(result.failureSummary()).isTrue();
        assertThat(result.cleanup()).allSatisfy(entry -> assertThat(entry.status().name()).isEqualTo("SUCCEEDED"));
        for (String secret : engine.secretValues().values()) {
            assertThat(String.valueOf(result)).doesNotContain(secret);
        }
    }

    @Test
    @DisplayName("A user added to a group shows it in memberOf")
    void testMemberOf() {
        String yaml = """
                name: Group membership
                fixtures:
                  user:
                    generate: random-user
                steps:
                  - ldap.create:
                      dn: "CN=grp-${user.employeeId}"
                      password: "${user.password}"
                      attributes:
                        objectClass: [top, person, organizationalPerson, user]
                        sAMAccountName: "grp-${user.employeeId}"
                  - ldap.update:
                      find: { cn: "%1$s" }
                      attributes:
                        member: { add: ["CN=grp-${user.employeeId},%2$s"] }
                  - ldap.verify:
                      find: { sAMAccountName: "grp-${user.employeeId}" }
                      expect:
                        memberOf: { contains: "CN=%1$s,%2$s" }
                cleanup:
                  - ldap.delete: { find: { sAMAccountName: "grp-${user.employeeId}" } }
                """.formatted(GROUP, BASE_DN);

        ScenarioResult result = engine().run(scenario(yaml, "member-of.yaml"), "member-of.yaml");

        assertThat(result.success()).as(result.failureSummary()).isTrue();
    }

    @Test
    @DisplayName("A password the domain's policy refuses fails with AD's reason, and the password appears nowhere")
    void testPolicyRefusal() {
        String yaml = """
                name: Weak password
                fixtures:
                  user:
                    generate: random-user
                steps:
                  - ldap.create:
                      dn: "CN=weak-${user.employeeId}"
                      password: "Zq1x"
                      attributes:
                        objectClass: [top, person, organizationalPerson, user]
                        sAMAccountName: "weak-${user.employeeId}"
                """;

        ScenarioResult result = engine().run(scenario(yaml, "weak.yaml"), "weak.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().getFirst().message()).contains("refused the password");
        assertThat(String.valueOf(result)).doesNotContain("Zq1x");
    }
}
