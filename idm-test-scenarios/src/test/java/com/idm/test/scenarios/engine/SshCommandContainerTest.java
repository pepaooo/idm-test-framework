package com.idm.test.scenarios.engine;

import com.idm.test.connector.exec.client.CommandConnector;
import com.idm.test.connector.exec.client.CommandDefinition;
import com.idm.test.connector.exec.client.CommandProblem;
import com.idm.test.connector.exec.client.CommandResult;
import com.idm.test.connector.exec.client.HostDefinition;
import com.idm.test.connector.exec.client.RegisteredCommand;
import com.idm.test.connector.exec.client.RegisteredHost;
import com.idm.test.core.engine.TestExecutor;
import com.idm.test.core.model.OperationResult;
import com.idm.test.engine.ScenarioEngine;
import com.idm.test.engine.expr.ExpressionEvaluator;
import com.idm.test.engine.FixtureFactory;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.StepSpec;
import com.idm.test.engine.result.ScenarioResult;
import com.idm.test.engine.spi.CommandApproval;
import com.idm.test.engine.spi.CommandEvidence;
import com.idm.test.engine.spi.StepType;
import com.idm.test.engine.steps.ExecRunStep;
import com.idm.test.engine.steps.ExecVerifyStep;
import com.idm.test.utils.data.TestDataGenerator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Registered commands on a real OpenSSH server (ITF-75, ADR 0009): a Debian container with
 * {@code openssh-server}, coreutils and csh. Proves what the in-process server cannot: quoting through a
 * real login shell, the remote {@code timeout} and Stop ending the process on the server, the backstop, and
 * a non-POSIX login shell refused. Skipped without Docker.
 */
@DisplayName("Registered commands over SSH, against OpenSSH")
class SshCommandContainerTest {

    private static final String PASSWORD = "fake-ssh-pw-1";
    private static final String SPECIAL = " '\"$`\\!;|&*?~#\n\t-n ${HOME} $(id) `id` 'a'\\''b'";

    private static GenericContainer<?> ssh;
    private static String hostKey;

    @BeforeAll
    static void start() throws Exception {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is not available");
        ssh = new GenericContainer<>(new ImageFromDockerfile("idmtest-openssh", false)
                .withFileFromClasspath("Dockerfile", "ssh/Dockerfile"))
                .withExposedPorts(22)
                .waitingFor(Wait.forListeningPort());
        ssh.start();
        hostKey = ssh.execInContainer("cat", "/etc/ssh/ssh_host_ed25519_key.pub").getStdout().strip();
    }

    @AfterAll
    static void stop() {
        if (ssh != null) {
            ssh.stop();
        }
    }

    private static RegisteredHost host(String user) {
        HostDefinition resolved = new HostDefinition(ssh.getHost(), ssh.getMappedPort(22), user, hostKey, PASSWORD,
                null, null, Duration.ofSeconds(10));
        HostDefinition written = new HostDefinition(ssh.getHost(), ssh.getMappedPort(22), user, hostKey,
                "${IDM_SSH_PASSWORD}", null, null, Duration.ofSeconds(10));
        return RegisteredHost.of("lab", resolved, written, Optional.empty());
    }

    private static CommandConnector connector(String user, String name, CommandDefinition definition) {
        RegisteredHost host = host(user);
        return new CommandConnector(Map.of(name, RegisteredCommand.of(definition, definition, host)),
                Map.of("lab", host), Path.of("."));
    }

    private static CommandDefinition command(String executable, List<String> args, Map<String, String> params,
                                             Duration timeout) {
        return new CommandDefinition(executable, args, params, null, null, timeout, null, null, null, "lab");
    }

    private static CommandResult ran(OperationResult<CommandResult> result) {
        assertThat(result.isSuccess()).as(result.getMessage()).isTrue();
        return result.getDataOrThrow();
    }

    private static boolean alive(String pidFile) throws Exception {
        Container.ExecResult result = ssh.execInContainer("sh", "-c", "kill -0 $(cat " + pidFile + ")");
        return result.getExitCode() == 0;
    }

    private static void assertGone(String pidFile) throws Exception {
        long until = System.nanoTime() + Duration.ofSeconds(7).toNanos();
        while (alive(pidFile) && System.nanoTime() < until) {
            Thread.sleep(200);
        }
        assertThat(alive(pidFile)).as("the remote process is still running").isFalse();
    }

    @Test
    @DisplayName("Should pass every special character as one argument through a real login shell")
    void testQuotingRoundTrip() {
        try (CommandConnector connector = connector("tester", "echo",
                command("/usr/bin/printf", List.of("%s|", "{value}"), Map.of("value", "(?s).*"), Duration.ofSeconds(10)))) {
            CommandResult result = ran(connector.run("echo", Map.of("value", SPECIAL)));
            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo(SPECIAL + "|");
        }
    }

    @Test
    @DisplayName("Should end the remote process at its timeout")
    void testTimeoutKillsRemote() throws Exception {
        try (CommandConnector connector = connector("tester", "slow",
                command("/bin/sh", List.of("-c", "echo $$ > /tmp/timeout.pid; exec sleep 60"), Map.of(),
                        Duration.ofSeconds(2)))) {
            CommandResult result = ran(connector.run("slow", Map.of()));
            assertThat(result.timedOut()).isTrue();
            assertThat(result.exitCode()).isEqualTo(-1);
            assertGone("/tmp/timeout.pid");
        }
    }

    @Test
    @DisplayName("Should end the remote process when the run is stopped")
    void testStopKillsRemote() throws Exception {
        try (CommandConnector connector = connector("tester", "slow",
                command("/bin/sh", List.of("-c", "echo $$ > /tmp/stop.pid; exec sleep 60"), Map.of(),
                        Duration.ofSeconds(60)))) {
            long started = System.nanoTime();
            connector.stopWhen(() -> System.nanoTime() - started > Duration.ofSeconds(2).toNanos());
            CommandResult result = ran(connector.run("slow", Map.of()));
            assertThat(result.stopped()).isTrue();
            assertThat(result.mayStillRun()).isFalse();
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(12));
            assertGone("/tmp/stop.pid");
        }
    }

    @Test
    @DisplayName("Should end a command the remote timeout cannot, 10 seconds after its timeout")
    void testBackstop() throws Exception {
        try (CommandConnector connector = connector("stubborn", "slow",
                command("/bin/sh", List.of("-c", "echo $$ > /tmp/backstop.pid; exec sleep 60"), Map.of(),
                        Duration.ofSeconds(1)))) {
            long started = System.nanoTime();
            CommandResult result = ran(connector.run("slow", Map.of()));
            assertThat(result.timedOut()).isTrue();
            assertThat(result.stopped()).isFalse();
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(20))
                    .isGreaterThan(Duration.ofSeconds(10));
            assertGone("/tmp/backstop.pid");
        }
    }

    @Test
    @DisplayName("Should refuse a user whose login shell does not parse POSIX quoting")
    void testCshUserRefused() {
        try (CommandConnector connector = connector("cshuser", "echo",
                command("/bin/echo", List.of("x"), Map.of(), Duration.ofSeconds(10)))) {
            OperationResult<CommandResult> result = connector.run("echo", Map.of());
            assertThat(result.isSuccess()).isFalse();
            assertThat(CommandProblem.of(result).orElseThrow().kind()).isEqualTo(CommandProblem.Kind.REMOTE_SHELL_UNSAFE);
        }
    }

    @Test
    @DisplayName("Complete workflow: wait through the engine until the server reports Running")
    void testExecVerifyThroughEngine() throws Exception {
        ssh.execInContainer("sh", "-c", "echo Starting > /tmp/state && chmod 644 /tmp/state");
        try (CommandConnector connector = connector("tester", "state",
                command("/bin/cat", List.of("/tmp/state"), Map.of(), Duration.ofSeconds(10)))) {
            CommandApproval approval = (name, hash) -> true;
            Map<String, StepType> registry = new LinkedHashMap<>();
            ExecRunStep run = new ExecRunStep(connector, approval);
            ExecVerifyStep verify = new ExecVerifyStep(connector, approval);
            registry.put(run.name(), run);
            registry.put(verify.name(), verify);
            ScenarioEngine engine = new ScenarioEngine(registry, new FixtureFactory(new TestDataGenerator()),
                    new TestExecutor(), Duration.ofSeconds(30), Duration.ofSeconds(1), new ExpressionEvaluator());
            Thread driver = Thread.ofPlatform().start(() -> {
                try {
                    Thread.sleep(2000);
                    ssh.execInContainer("sh", "-c", "echo Running > /tmp/state");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            Map<String, Object> expect = new LinkedHashMap<>();
            expect.put("stdout", Map.of("contains", "Running"));
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("command", "state");
            params.put("expect", expect);
            params.put("wait", true);
            ScenarioResult result = engine.run(new Scenario("Driver state on the server", null, Map.of(),
                    List.of(new StepSpec("exec.verify", params))), "ssh.yaml");
            driver.join();

            assertThat(result.success()).as(String.valueOf(result.failureSummary())).isTrue();
            assertThat(result.steps().getFirst().attempts()).isGreaterThan(1);
            assertThat(result.steps().getFirst().evidence()).isInstanceOfSatisfying(CommandEvidence.class, evidence -> {
                assertThat(evidence.host()).isEqualTo("lab");
                assertThat(evidence.toString()).doesNotContain(ssh.getHost() + ":" + ssh.getMappedPort(22))
                        .doesNotContain(PASSWORD);
            });
        }
    }
}
