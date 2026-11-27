package com.idm.test.connector.exec.remote;

import com.idm.test.connector.exec.client.CommandDefinition;
import com.idm.test.connector.exec.client.CommandProblem;
import com.idm.test.connector.exec.client.CommandResult;
import com.idm.test.connector.exec.client.RegisteredHost;
import com.idm.test.core.model.OperationResult;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@DisabledOnOs(OS.WINDOWS)
class RemoteRunnerTest {

    private TestSshServer server;
    private RemoteRunner runner;

    @BeforeEach
    void start() throws Exception {
        server = new TestSshServer();
        runner = new RemoteRunner();
    }

    @AfterEach
    void stop() throws Exception {
        runner.close();
        server.close();
        TestSshServer.deleteQuietly(server.dir());
    }

    private static CommandDefinition definition(Duration timeout, Long maxOutput) {
        return new CommandDefinition("/bin/sh", List.of(), Map.of(), null, null, timeout, maxOutput, null, null, "lab");
    }

    private OperationResult<CommandResult> run(RegisteredHost host, Duration timeout, Long maxOutput,
                                               BooleanSupplier stop, String... argv) {
        return runner.run("cmd", host, definition(timeout, maxOutput), List.of(argv), stop);
    }

    private OperationResult<CommandResult> run(String... argv) {
        return run(server.host(), Duration.ofSeconds(20), null, () -> false, argv);
    }

    private static CommandResult ran(OperationResult<CommandResult> result) {
        assertThat(result.isSuccess()).as(result.getMessage()).isTrue();
        return result.getDataOrThrow();
    }

    private static CommandProblem problem(OperationResult<?> result) {
        assertThat(result.isSuccess()).as("expected a failure").isFalse();
        return CommandProblem.of(result).orElseThrow();
    }

    private static String special() {
        return String.join("", ShellQuoteTest.SPECIAL);
    }

    private static boolean alive(long pid) {
        return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    private static long waitForPid(Path file) throws Exception {
        long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < until) {
            if (Files.exists(file) && !Files.readString(file).isBlank()) {
                return Long.parseLong(Files.readString(file).strip());
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no pid written");
    }

    private static void assertGone(long pid) throws InterruptedException {
        long until = System.nanoTime() + Duration.ofSeconds(7).toNanos();
        while (alive(pid) && System.nanoTime() < until) {
            Thread.sleep(100);
        }
        assertThat(alive(pid)).as("process " + pid + " still running").isFalse();
    }

    @Test
    void testRunsWithQuotedArguments() {
        String value = special();
        CommandResult result = ran(run("/bin/sh", "-c", "printf '%s|' \"$@\"", "x", value));
        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).isEqualTo(value + "|");
        assertThat(result.host()).isEqualTo("lab");
        assertThat(result.argv()).containsExactly("/bin/sh", "-c", "printf '%s|' \"$@\"", "x", value);
        assertThat(result.timedOut()).isFalse();
        assertThat(result.stopped()).isFalse();
    }

    @Test
    void testExitCodeAndStderr() {
        CommandResult result = ran(run("/bin/sh", "-c", "echo out; echo err >&2; exit 3"));
        assertThat(result.exitCode()).isEqualTo(3);
        assertThat(result.stdout()).isEqualTo("out\n");
        assertThat(result.stderr()).isEqualTo("err\n");
    }

    @Test
    void testWrongHostKeyRefused() throws Exception {
        String other = PublicKeyEntry.toString(org.apache.sshd.common.config.keys.KeyUtils
                .generateKeyPair("ssh-ed25519", 256).getPublic());
        CommandProblem problem = problem(run(server.host(other, TestSshServer.PASSWORD), Duration.ofSeconds(5), null,
                () -> false, "/bin/echo", "x"));
        assertThat(problem.kind()).isEqualTo(CommandProblem.Kind.HOST_KEY_MISMATCH);
        assertThat(problem.values().get(1)).isEqualTo(HostKey.parse(server.hostKeyLine()).fingerprint());
        assertThat(problem.values().get(2)).isEqualTo(HostKey.parse(other).fingerprint());
        assertThat(problem.values().get(3)).isEqualTo("ed25519");
        assertThat(server.connections()).isEqualTo(1);
        assertThat(server.commands()).isZero();
    }

    @Test
    void testWrongPasswordRefused() {
        CommandProblem problem = problem(run(server.host(server.hostKeyLine(), "fake-wrong-pw"), Duration.ofSeconds(5),
                null, () -> false, "/bin/echo", "x"));
        assertThat(problem.kind()).isEqualTo(CommandProblem.Kind.AUTH_FAILED);
        assertThat(server.commands()).isZero();
    }

    @Test
    void testMissingKeyFileRefused() {
        CommandProblem problem = problem(runner.run("cmd", server.keyHost(server.dir().resolve("missing"), null),
                definition(Duration.ofSeconds(5), null), List.of("/bin/echo", "x"), () -> false));
        assertThat(problem.kind()).isEqualTo(CommandProblem.Kind.BAD_HOST);
        assertThat(problem.english()).contains("private-key-file");
    }

    @Test
    void testKeyFileLogin() throws Exception {
        CommandResult plain = ran(runner.run("cmd", server.keyHost(server.clientKeyFile(null), null),
                definition(Duration.ofSeconds(10), null), List.of("/bin/echo", "plain"), () -> false));
        assertThat(plain.stdout()).isEqualTo("plain\n");
        CommandResult encrypted = ran(runner.run("cmd",
                server.keyHost(server.clientKeyFile(TestSshServer.PASSPHRASE), TestSshServer.PASSPHRASE),
                definition(Duration.ofSeconds(10), null), List.of("/bin/echo", "encrypted"), () -> false));
        assertThat(encrypted.stdout()).isEqualTo("encrypted\n");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ssh-rsa", "ecdsa-sha2-nistp256"})
    void testKeyLoginWithAnotherTypeThanTheHostKey(String clientKeyType) throws Exception {
        try (TestSshServer other = new TestSshServer(clientKeyType)) {
            CommandResult result = ran(runner.run("cmd", other.keyHost(other.clientKeyFile(null), null),
                    definition(Duration.ofSeconds(10), null), List.of("/bin/echo", clientKeyType), () -> false));
            assertThat(result.stdout()).isEqualTo(clientKeyType + "\n");
        }
    }

    @Test
    void testFailedQuotingCheckClosesItsSession() throws Exception {
        try (TestSshServer bare = new TestSshServer(TestSshServer.Mode.NO_TIMEOUT)) {
            for (int i = 0; i < 3; i++) {
                problem(runner.run("cmd", bare.host(), definition(Duration.ofSeconds(5), null), List.of("/bin/echo"),
                        () -> false));
            }
            long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (bare.openSessions() > 0 && System.nanoTime() < until) {
                Thread.sleep(50);
            }
            assertThat(bare.openSessions()).isZero();
        }
    }

    @Test
    void testDroppedConnectionIsNotATimeout() throws Exception {
        TestSshServer dropping = new TestSshServer();
        Thread.ofPlatform().daemon().start(() -> {
            try {
                Thread.sleep(1500);
                dropping.close();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        long started = System.nanoTime();
        OperationResult<CommandResult> result = runner.run("cmd", dropping.host(),
                definition(Duration.ofSeconds(60), null), List.of("/bin/sleep", "5"), () -> false);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
        CommandProblem problem = problem(result);
        assertThat(problem.kind()).isEqualTo(CommandProblem.Kind.CONNECT_FAILED);
        assertThat(problem.english()).contains("may keep running");
    }

    @Test
    void testOutputCap() {
        CommandResult result = ran(run(server.host(), Duration.ofSeconds(20), 1024L, () -> false,
                "/bin/sh", "-c", "head -c 100000 /dev/zero"));
        assertThat(result.stdout()).hasSize(1024);
        assertThat(result.stdoutBytes()).isEqualTo(100000);
    }

    @Test
    void testStdinClosed() {
        long started = System.nanoTime();
        CommandResult result = ran(run("/bin/cat"));
        assertThat(result.stdout()).isEmpty();
        assertThat(result.exitCode()).isZero();
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(8));
    }

    @Test
    void testTimeoutStopsRemote() throws Exception {
        Path pid = server.dir().resolve("pid");
        long started = System.nanoTime();
        CommandResult result = ran(run(server.host(), Duration.ofSeconds(1), null, () -> false,
                "/bin/sh", "-c", "echo $$ > " + pid + "; sleep 30"));
        assertThat(result.timedOut()).isTrue();
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(8));
        assertGone(waitForPid(pid));
    }

    @Test
    void testStopKillsRemote() throws Exception {
        Path pid = server.dir().resolve("pid");
        long started = System.nanoTime();
        CommandResult result = ran(run(server.host(), Duration.ofSeconds(60), null,
                () -> System.nanoTime() - started > Duration.ofSeconds(1).toNanos(),
                "/bin/sh", "-c", "echo $$ > " + pid + "; sleep 60"));
        assertThat(result.stopped()).isTrue();
        assertThat(result.timedOut()).isTrue();
        assertThat(result.mayStillRun()).isFalse();
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
        assertGone(waitForPid(pid));
    }

    @Test
    void testStopBeforeCommandStarts() {
        long started = System.nanoTime();
        CommandResult result = ran(run(server.host(), Duration.ofSeconds(60), null, () -> true, "/bin/sleep", "60"));
        assertThat(result.stopped()).isTrue();
        assertThat(result.timedOut()).isTrue();
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(result.mayStillRun()).isFalse();
        assertThat(server.commands()).as("only the quoting check ran").isEqualTo(1);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void testBackstop() throws Exception {
        try (TestSshServer stubborn = new TestSshServer(TestSshServer.Mode.NO_TIMEOUT_LIMIT)) {
            Path pid = stubborn.dir().resolve("pid");
            long started = System.nanoTime();
            CommandResult result = ran(runner.run("cmd", stubborn.host(), definition(Duration.ofSeconds(1), null),
                    List.of("/bin/sh", "-c", "echo $$ > " + pid + "; exec sleep 60"), () -> false));
            assertThat(result.timedOut()).isTrue();
            assertThat(result.stopped()).isFalse();
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(20));
            assertThat(stubborn.connections()).isEqualTo(2);
            assertGone(waitForPid(pid));
        }
    }

    @Test
    void testUnsafeShellRefused() throws Exception {
        assumeTrue(Files.isExecutable(Path.of("/bin/csh")), "no /bin/csh here");
        try (TestSshServer csh = new TestSshServer(TestSshServer.Mode.CSH)) {
            CommandProblem problem = problem(runner.run("cmd", csh.host(), definition(Duration.ofSeconds(5), null),
                    List.of("/bin/echo", "x"), () -> false));
            assertThat(problem.kind()).isEqualTo(CommandProblem.Kind.REMOTE_SHELL_UNSAFE);
            assertThat(csh.commands()).isEqualTo(1);
        }
    }

    @Test
    void testNoTimeoutRefused() throws Exception {
        try (TestSshServer bare = new TestSshServer(TestSshServer.Mode.NO_TIMEOUT)) {
            CommandProblem problem = problem(runner.run("cmd", bare.host(), definition(Duration.ofSeconds(5), null),
                    List.of("/bin/echo", "x"), () -> false));
            assertThat(problem.kind()).isEqualTo(CommandProblem.Kind.NO_REMOTE_TIMEOUT);
            assertThat(bare.commands()).isEqualTo(1);
        }
    }

    @Test
    void testQuotingCheckOncePerHost() {
        ran(run("/bin/echo", "a"));
        ran(run("/bin/echo", "b"));
        assertThat(server.commands()).isEqualTo(3);
    }

    @Test
    void testProbeSteps() throws Exception {
        RemoteRunner.Probe ok = runner.test(server.host());
        assertThat(ok.ok()).as(String.valueOf(ok.problem())).isTrue();
        assertThat(ok.steps()).containsExactly("connected", "hostKey", "authenticated", "shell");

        String other = PublicKeyEntry.toString(org.apache.sshd.common.config.keys.KeyUtils
                .generateKeyPair("ssh-ed25519", 256).getPublic());
        RemoteRunner.Probe mismatch = runner.test(server.host(other, TestSshServer.PASSWORD));
        assertThat(mismatch.ok()).isFalse();
        assertThat(mismatch.steps()).containsExactly("connected");
        assertThat(mismatch.problem().kind()).isEqualTo(CommandProblem.Kind.HOST_KEY_MISMATCH);
    }

    @Test
    void testNoSecretInProblems() throws Exception {
        List<OperationResult<CommandResult>> failures = new ArrayList<>();
        failures.add(run(server.host(server.hostKeyLine(), "fake-wrong-pw"), Duration.ofSeconds(5), null, () -> false,
                "/bin/echo"));
        Path encrypted = server.clientKeyFile(TestSshServer.PASSPHRASE);
        failures.add(runner.run("cmd", server.keyHost(encrypted, "fake-wrong-passphrase"),
                definition(Duration.ofSeconds(5), null), List.of("/bin/echo"), () -> false));
        String other = PublicKeyEntry.toString(org.apache.sshd.common.config.keys.KeyUtils
                .generateKeyPair("ssh-ed25519", 256).getPublic());
        failures.add(run(server.host(other, TestSshServer.PASSWORD), Duration.ofSeconds(5), null, () -> false,
                "/bin/echo"));
        int closed;
        try (var socket = new java.net.ServerSocket(0)) {
            closed = socket.getLocalPort();
        }
        RegisteredHost unreachable = RegisteredHost.of("lab", new com.idm.test.connector.exec.client.HostDefinition(
                "127.0.0.1", closed, TestSshServer.USER, server.hostKeyLine(), TestSshServer.PASSWORD, null, null,
                Duration.ofSeconds(2)), server.host().asWritten(), java.util.Optional.empty());
        failures.add(runner.run("cmd", unreachable, definition(Duration.ofSeconds(5), null), List.of("/bin/echo"),
                () -> false));
        List<CommandProblem.Kind> kinds = new ArrayList<>();
        for (OperationResult<CommandResult> failure : failures) {
            CommandProblem problem = problem(failure);
            kinds.add(problem.kind());
            String all = problem.english() + problem.values() + failure + failure.getMessage();
            assertThat(all).doesNotContain(TestSshServer.PASSWORD).doesNotContain("fake-wrong-pw")
                    .doesNotContain(TestSshServer.PASSPHRASE).doesNotContain("fake-wrong-passphrase")
                    .doesNotContain(PublicKeyEntry.toString(server.clientKey().getPublic()).split(" ")[1]);
        }
        assertThat(kinds).containsExactly(CommandProblem.Kind.AUTH_FAILED, CommandProblem.Kind.BAD_HOST,
                CommandProblem.Kind.HOST_KEY_MISMATCH, CommandProblem.Kind.CONNECT_FAILED);
    }
}
