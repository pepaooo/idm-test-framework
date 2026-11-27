package com.idm.test.connector.exec.remote;

import com.idm.test.connector.exec.client.HostDefinition;
import com.idm.test.connector.exec.client.RegisteredHost;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyEncryptionContext;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.common.session.Session;
import org.apache.sshd.common.session.SessionListener;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ExitCallback;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An SSH server in the test, with MINA's {@link SshServer}: a generated Ed25519 host key, password login for
 * {@link #USER} and public-key login for {@link #clientKey()}. Each exec request runs through the test
 * machine's shell, as OpenSSH runs it through the user's login shell; closing the channel does not stop the
 * process, as without a pty on a real server. Where the machine has no {@code timeout} (macOS), a perl
 * stand-in with coreutils' behaviour comes first on {@code PATH}. Not for Windows.
 */
final class TestSshServer implements AutoCloseable {

    static final String USER = "tester";
    static final String PASSWORD = "fake-ssh-pw-1";
    static final String PASSPHRASE = "fake-passphrase-1";

    /** What the server's shell is. */
    enum Mode {
        /** {@code /bin/sh}, with a real {@code timeout}. */
        NORMAL,
        /** A {@code timeout} that does not enforce its limit, so only the backstop can end a command. */
        NO_TIMEOUT_LIMIT,
        /** No {@code timeout} on {@code PATH} at all. */
        NO_TIMEOUT,
        /** {@code /bin/csh}, which does not parse POSIX quoting. */
        CSH
    }

    private static final String PERL_TIMEOUT = """
            #!/usr/bin/perl
            # Test stand-in for coreutils timeout: timeout [-k K] SECS CMD...
            my $k = 0; if ($ARGV[0] eq '-k') { shift; $k = shift; }
            my $secs = shift;
            setpgrp(0, 0);
            my $pid = fork();
            if ($pid == 0) { exec { $ARGV[0] } @ARGV; exit 127; }
            # like coreutils: the signal goes to the whole process group, then KILL after -k
            my $stop = sub {
                $SIG{TERM} = 'IGNORE';
                kill 'TERM', -$$;
                if ($k) { $SIG{ALRM} = sub { kill 'KILL', -$$; }; alarm $k; }
                waitpid($pid, 0);
                exit 124;
            };
            $SIG{TERM} = $stop;
            $SIG{ALRM} = $stop;
            alarm $secs;
            waitpid($pid, 0);
            exit($? & 127 ? 128 + ($? & 127) : $? >> 8);
            """;

    private static final String NO_LIMIT_TIMEOUT = """
            #!/bin/sh
            # A timeout that ignores its limit: for the backstop
            [ "$1" = "-k" ] && shift 2
            shift
            exec "$@"
            """;

    private final SshServer server;
    private final KeyPair hostKey;
    private final KeyPair clientKey;
    private final Path dir;
    private final AtomicInteger connections = new AtomicInteger();
    private final AtomicInteger commands = new AtomicInteger();
    private final Mode mode;

    TestSshServer() throws Exception {
        this(Mode.NORMAL);
    }

    TestSshServer(Mode mode) throws Exception {
        this.mode = mode;
        this.dir = Files.createTempDirectory("idmtest-ssh");
        this.hostKey = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256);
        this.clientKey = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256);
        Path bin = Files.createDirectories(dir.resolve("bin"));
        if (mode == Mode.NO_TIMEOUT_LIMIT) {
            script(bin.resolve("timeout"), NO_LIMIT_TIMEOUT);
        } else if (mode != Mode.NO_TIMEOUT && !hasTimeout()) {
            script(bin.resolve("timeout"), PERL_TIMEOUT);
        }
        server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(KeyPairProvider.wrap(hostKey));
        server.setPasswordAuthenticator((user, password, session) -> USER.equals(user) && PASSWORD.equals(password));
        server.setPublickeyAuthenticator((user, key, session) -> USER.equals(user)
                && KeyUtils.compareKeys(key, clientKey.getPublic()));
        server.setKeyboardInteractiveAuthenticator(null);
        server.addSessionListener(new SessionListener() {
            @Override
            public void sessionCreated(Session session) {
                connections.incrementAndGet();
            }
        });
        server.setCommandFactory((channel, command) -> {
            commands.incrementAndGet();
            return new ShellCommand(command);
        });
        server.start();
    }

    private static boolean hasTimeout() {
        try {
            Process process = new ProcessBuilder("/bin/sh", "-c", "command -v timeout").start();
            process.getOutputStream().close();
            return process.waitFor() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void script(Path file, String text) throws IOException {
        Files.writeString(file, text, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
    }

    int port() {
        return server.getPort();
    }

    /** @return the server's public key, as {@code ssh-keyscan} prints it */
    String hostKeyLine() {
        return PublicKeyEntry.toString(hostKey.getPublic()) + " test-server";
    }

    KeyPair clientKey() {
        return clientKey;
    }

    /** SSH connections accepted so far. */
    int connections() {
        return connections.get();
    }

    /** Exec requests run so far, quoting checks and kills included. */
    int commands() {
        return commands.get();
    }

    Path dir() {
        return dir;
    }

    /** The client key written in OpenSSH format, encrypted when {@code passphrase} is not null. */
    Path clientKeyFile(String passphrase) throws IOException, GeneralSecurityException {
        Path file = dir.resolve(passphrase == null ? "id_plain" : "id_encrypted");
        OpenSSHKeyEncryptionContext options = null;
        if (passphrase != null) {
            options = new OpenSSHKeyEncryptionContext();
            options.setPassword(passphrase);
            options.setCipherName("AES");
            options.setCipherMode("CTR");
            options.setCipherType("256");
        }
        try (OutputStream out = Files.newOutputStream(file)) {
            OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(clientKey, "test", options, out);
        }
        return file;
    }

    /** A host for this server, logging in with the password. */
    RegisteredHost host() {
        return host(hostKeyLine(), PASSWORD);
    }

    RegisteredHost host(String pinnedKey, String password) {
        HostDefinition resolved = new HostDefinition("127.0.0.1", port(), USER, pinnedKey, password, null, null,
                Duration.ofSeconds(5));
        HostDefinition written = new HostDefinition("127.0.0.1", port(), USER, pinnedKey, "${IDM_SSH_PASSWORD}", null,
                null, Duration.ofSeconds(5));
        return RegisteredHost.of("lab", resolved, written, Optional.empty());
    }

    /** A host for this server, logging in with the client key in {@code keyFile}. */
    RegisteredHost keyHost(Path keyFile, String passphrase) {
        HostDefinition resolved = new HostDefinition("127.0.0.1", port(), USER, hostKeyLine(), null,
                keyFile.toString(), passphrase, Duration.ofSeconds(5));
        HostDefinition written = new HostDefinition("127.0.0.1", port(), USER, hostKeyLine(), null,
                keyFile.toString(), passphrase == null ? null : "${KEY_PASS}", Duration.ofSeconds(5));
        return RegisteredHost.of("lab", resolved, written, Optional.empty());
    }

    @Override
    public void close() throws IOException {
        server.stop(true);
    }

    /** Runs one exec request through the machine's shell, as a login shell would. */
    private final class ShellCommand implements Command {
        private final String command;
        private InputStream in;
        private OutputStream out;
        private OutputStream err;
        private ExitCallback exit;

        ShellCommand(String command) {
            this.command = command;
        }

        @Override
        public void setInputStream(InputStream in) {
            this.in = in;
        }

        @Override
        public void setOutputStream(OutputStream out) {
            this.out = out;
        }

        @Override
        public void setErrorStream(OutputStream err) {
            this.err = err;
        }

        @Override
        public void setExitCallback(ExitCallback callback) {
            this.exit = callback;
        }

        @Override
        public void start(ChannelSession channel, Environment env) throws IOException {
            List<String> argv = new ArrayList<>(List.of(mode == Mode.CSH ? "/bin/csh" : "/bin/sh", "-c", command));
            ProcessBuilder builder = new ProcessBuilder(argv);
            String path = dir.resolve("bin").toString();
            builder.environment().put("PATH", mode == Mode.NO_TIMEOUT ? path
                    : path + ":" + System.getenv().getOrDefault("PATH", "/usr/bin:/bin"));
            Process process = builder.start();
            Thread.ofPlatform().daemon().start(() -> pump(in, process.getOutputStream()));
            Thread outPump = Thread.ofPlatform().daemon().start(() -> pump(process.getInputStream(), out));
            Thread errPump = Thread.ofPlatform().daemon().start(() -> pump(process.getErrorStream(), err));
            Thread.ofPlatform().daemon().start(() -> {
                try {
                    int code = process.waitFor();
                    outPump.join(5000);
                    errPump.join(5000);
                    exit.onExit(code);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }

        /** Leaves the process running, as OpenSSH does when a channel without a pty closes. */
        @Override
        public void destroy(ChannelSession channel) {
        }

        private static void pump(InputStream from, OutputStream to) {
            byte[] chunk = new byte[8192];
            try (from; to) {
                int n;
                while ((n = from.read(chunk)) != -1) {
                    to.write(chunk, 0, n);
                    to.flush();
                }
            } catch (IOException e) {
                // the other side closed
            }
        }
    }

    static void deleteQuietly(Path dir) {
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (IOException | UncheckedIOException e) {
            // a temp dir; leave it
        }
    }
}
