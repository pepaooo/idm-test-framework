package com.idm.test.connector.exec.remote;

import com.idm.test.connector.exec.client.CommandDefinition;
import com.idm.test.connector.exec.client.CommandProblem;
import com.idm.test.connector.exec.client.CommandProblem.Kind;
import com.idm.test.connector.exec.client.CommandResult;
import com.idm.test.connector.exec.client.HostDefinition;
import com.idm.test.connector.exec.client.RegisteredHost;
import com.idm.test.core.model.OperationResult;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.auth.password.UserAuthPasswordFactory;
import org.apache.sshd.client.auth.pubkey.UserAuthPublicKeyFactory;
import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.BaseBuilder;
import org.apache.sshd.common.NamedFactory;
import org.apache.sshd.common.NamedResource;
import org.apache.sshd.common.signature.Signature;
import org.apache.sshd.common.config.keys.FilePasswordProvider;
import org.apache.sshd.common.signature.BuiltinSignatures;
import org.apache.sshd.common.util.security.SecurityUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * Runs registered commands on a host over SSH (ADR 0009), with Apache MINA SSHD.
 * <ul>
 *   <li>One client per host definition, started on first use: the host-key check and the signature
 *       algorithms offered are the client's, and the key exchange starts as soon as a connection opens.
 *       The client accepts only the pinned key, compared in full, and offers only its signature
 *       algorithms (an RSA key only with SHA-2). Password or public-key login only.</li>
 *   <li>A session per run: connect and log in (each within {@code connect-timeout}), the quoting check
 *       once per host definition, then {@code printf 'idmtest-pid:%s\n' "$$" && exec timeout -k 5 <s> 'arg'…}
 *       with stdin closed.</li>
 *   <li>The remote {@code timeout} ends the command even if the connection drops. If the channel is still
 *       open 10 seconds after the timeout, or the run is stopped, a second session ends the process group
 *       the PID line named ({@code kill -TERM -- -<pid>}), then both close.</li>
 * </ul>
 * Problems carry fixed reasons, never an exception's text, which can quote a user, a path or a key.
 */
public final class RemoteRunner implements AutoCloseable {

    /** How long past the timeout the channel may stay open before the connector ends it. */
    static final Duration BACKSTOP = Duration.ofSeconds(10);
    private static final long SLICE_MILLIS = 200;
    /** Every character the quoting must keep, a newline and a quote among them. */
    static final String SAMPLE = " '\"$`\\!;|&*?~#\n\t-n ${HOME} $(id) `id` 'a'\\''b' %s";

    /** Signature algorithms for the user's key: MINA's defaults that are supported, without SHA-1 ssh-rsa. */
    private static final List<NamedFactory<Signature>> USER_KEY_SIGNATURES = BaseBuilder.DEFAULT_SIGNATURE_PREFERENCE
            .stream()
            .filter(BuiltinSignatures::isSupported)
            .filter(signature -> signature != BuiltinSignatures.rsa && signature != BuiltinSignatures.rsa_cert
                    && signature != BuiltinSignatures.dsa && signature != BuiltinSignatures.dsa_cert)
            .map(signature -> (NamedFactory<Signature>) signature)
            .toList();

    /** Test connection steps, in order. */
    public record Probe(boolean ok, CommandProblem problem, List<String> steps) {
    }

    /** A started client for one host definition, and the key each of its sessions was presented. */
    private record HostClient(SshClient client, Map<ClientSession, PublicKey> presented) {
    }

    private final Map<String, HostClient> clients = new ConcurrentHashMap<>();
    private final Set<String> checked = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    /** A failure with its problem; never shown as is. */
    private static final class Refused extends Exception {
        private final transient CommandProblem problem;
        private final String step;

        Refused(CommandProblem problem, String step) {
            super(null, null, false, false);
            this.problem = problem;
            this.step = step;
        }
    }

    /**
     * Runs {@code argv} on {@code host}. The caller has checked the definition and the host's rules.
     *
     * @param stop asked every 200 ms while the command runs; true ends it remotely
     */
    public OperationResult<CommandResult> run(String command, RegisteredHost host, CommandDefinition definition,
                                              List<String> argv, BooleanSupplier stop) {
        long started = System.nanoTime();
        Charset charset = definition.encoding() == null ? StandardCharsets.UTF_8 : Charset.forName(definition.encoding());
        try (ClientSession session = open(host, new ArrayList<>())) {
            check(session, host);
            return execute(session, command, host, definition, argv, stop, started, charset);
        } catch (Refused refused) {
            return failure(refused.problem);
        } catch (IOException e) {
            return failure(CommandProblem.of(Kind.CONNECT_FAILED, host.name(), "the connection dropped"));
        }
    }

    /** Connects, checks the key, logs in and runs the quoting check; never runs a command. */
    public Probe test(RegisteredHost host) {
        List<String> steps = new ArrayList<>();
        try (ClientSession session = open(host, steps)) {
            checked.remove(host.hash());
            check(session, host);
            steps.add("shell");
            return new Probe(true, null, steps);
        } catch (Refused refused) {
            return new Probe(false, refused.problem, steps);
        } catch (IOException e) {
            return new Probe(false, CommandProblem.of(Kind.CONNECT_FAILED, host.name(), "the connection dropped"), steps);
        }
    }

    private OperationResult<CommandResult> execute(ClientSession session, String command, RegisteredHost host,
                                                   CommandDefinition definition, List<String> argv,
                                                   BooleanSupplier stop, long started, Charset charset)
            throws IOException {
        long timeoutSeconds = Math.max(1, (definition.timeout().toMillis() + 999) / 1000);
        String remote = "printf '" + RemoteOutput.PID_PREFIX + "%s\\n' \"$$\" && exec timeout -k 5 " + timeoutSeconds
                + " " + ShellQuote.posix(argv);
        RemoteOutput out = RemoteOutput.withPidLine(definition.maxOutput());
        RemoteOutput err = RemoteOutput.plain(definition.maxOutput());
        if (stop.getAsBoolean()) {
            // stopped before the command started: nothing runs on the host
            return OperationResult.success(new CommandResult(-1, "", "", 0, 0,
                    Duration.ofNanos(System.nanoTime() - started).toMillis(), true, argv, host.name(), true, false),
                    "Command '" + command + "' on host '" + host.name() + "' was stopped before it started");
        }
        long backstop = System.nanoTime() + definition.timeout().plus(BACKSTOP).toNanos();
        boolean stopped = false;
        boolean ended = false;
        boolean mayStillRun = false;
        try (ChannelExec channel = session.createExecChannel(remote)) {
            channel.setIn(new ByteArrayInputStream(new byte[0]));
            channel.setOut(out);
            channel.setErr(err);
            channel.open().verify(host.resolved().connectTimeout());
            while (true) {
                if (!stop.getAsBoolean()) {
                    Set<ClientChannelEvent> events = channel.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), SLICE_MILLIS);
                    if (events.contains(ClientChannelEvent.CLOSED)) {
                        break;
                    }
                }
                if (out.malformed()) {
                    return failure(CommandProblem.of(Kind.REMOTE_SHELL_UNSAFE, host.name(),
                            "the command line did not run as written"));
                }
                if (stop.getAsBoolean()) {
                    stopped = true;
                } else if (System.nanoTime() > backstop) {
                    ended = true;
                }
                if (stopped || ended) {
                    mayStillRun = !kill(host, out.pid());
                    break;
                }
            }
            if (out.malformed()) {
                return failure(CommandProblem.of(Kind.REMOTE_SHELL_UNSAFE, host.name(),
                        "the command line did not run as written"));
            }
            long millis = Duration.ofNanos(System.nanoTime() - started).toMillis();
            Integer status = channel.getExitStatus();
            if (status == null && !stopped && !ended) {
                // the channel closed without an exit status: the link dropped, or the command was signalled
                String signal = channel.getExitSignal();
                return failure(CommandProblem.of(Kind.CONNECT_FAILED, host.name(),
                        signal != null && signal.matches("[A-Za-z0-9]{1,16}")
                                ? "the command was ended by signal " + signal + " on the host"
                                : "the connection closed before the command finished; it may keep running on the "
                                + "host until its timeout of " + timeoutSeconds + " s"));
            }
            boolean timedOut = stopped || ended || status == null
                    || ((status == 124 || status == 137) && millis >= definition.timeout().toMillis());
            int exitCode = timedOut ? -1 : status;
            CommandResult result = new CommandResult(exitCode, new String(out.kept(), charset),
                    new String(err.kept(), charset), out.total(), err.total(), millis, timedOut, argv, host.name(),
                    stopped, mayStillRun);
            String what = stopped ? "was stopped" : timedOut ? "timed out" : "exited with " + exitCode;
            return OperationResult.success(result, "Command '" + command + "' on host '" + host.name() + "' " + what);
        }
    }

    /** Ends the remote process group over a second session; true when that was confirmed. */
    private boolean kill(RegisteredHost host, OptionalLong pid) {
        if (pid.isEmpty()) {
            return false;
        }
        long p = pid.getAsLong();
        String line = "kill -TERM -- -" + p + " 2>/dev/null || kill -TERM " + p;
        try (ClientSession session = open(host, new ArrayList<>());
             ChannelExec channel = session.createExecChannel(line)) {
            channel.setIn(new ByteArrayInputStream(new byte[0]));
            channel.open().verify(host.resolved().connectTimeout());
            channel.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), host.resolved().connectTimeout());
            Integer status = channel.getExitStatus();
            return status != null && status == 0;
        } catch (Refused | IOException | RuntimeException e) {
            return false;
        }
    }

    /** The quoting check, once per host definition for this runner's life (one run). */
    private void check(ClientSession session, RegisteredHost host) throws Refused {
        if (checked.contains(host.hash())) {
            return;
        }
        String line = "printf '%s' " + ShellQuote.quote(SAMPLE) + " && command -v timeout";
        RemoteOutput out = RemoteOutput.plain(64 * 1024);
        Integer status;
        try (ChannelExec channel = session.createExecChannel(line)) {
            channel.setIn(new ByteArrayInputStream(new byte[0]));
            channel.setOut(out);
            channel.setErr(RemoteOutput.plain(64 * 1024));
            channel.open().verify(host.resolved().connectTimeout());
            channel.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), host.resolved().connectTimeout());
            status = channel.getExitStatus();
        } catch (IOException | RuntimeException e) {
            throw new Refused(CommandProblem.of(Kind.CONNECT_FAILED, host.name(), "the quoting check could not run"),
                    "shell");
        }
        String echoed = new String(out.kept(), StandardCharsets.UTF_8);
        if (!echoed.startsWith(SAMPLE)) {
            throw new Refused(CommandProblem.of(Kind.REMOTE_SHELL_UNSAFE, host.name(),
                    "a quoted test value came back changed"), "shell");
        }
        String rest = echoed.substring(SAMPLE.length());
        if (status == null || status != 0 || !rest.strip().endsWith("timeout") || rest.strip().contains("\n")) {
            throw new Refused(CommandProblem.of(Kind.NO_REMOTE_TIMEOUT, host.name()), "shell");
        }
        checked.add(host.hash());
    }

    /** Connects, verifies the pinned key and logs in, adding each step passed to {@code steps}. */
    private ClientSession open(RegisteredHost host, List<String> steps) throws Refused {
        HostDefinition settings = host.resolved();
        HostKey pinned;
        try {
            pinned = HostKey.parse(settings.hostKey());
        } catch (IllegalArgumentException e) {
            throw new Refused(CommandProblem.of(Kind.BAD_HOST, host.name(), e.getMessage()), "connected");
        }
        List<KeyPair> identities = List.of();
        if (settings.privateKeyFile() != null) {
            identities = identities(host);
        }
        HostClient client = client(host, pinned);
        Duration timeout = settings.connectTimeout();
        ClientSession session;
        try {
            session = client.client().connect(settings.user(), settings.address(), settings.port()).verify(timeout)
                    .getSession();
        } catch (IOException | RuntimeException e) {
            throw new Refused(CommandProblem.of(Kind.CONNECT_FAILED, host.name(), connectReason(e)), "connected");
        }
        steps.add("connected");
        try {
            if (settings.password() != null) {
                session.addPasswordIdentity(settings.password());
            }
            identities.forEach(session::addPublicKeyIdentity);
            session.auth().verify(timeout);
        } catch (IOException | RuntimeException e) {
            PublicKey key = client.presented().remove(session);
            closeQuietly(session);
            if (key != null && !pinned.matches(key)) {
                throw new Refused(CommandProblem.of(Kind.HOST_KEY_MISMATCH, host.name(), HostKey.fingerprint(key),
                        pinned.fingerprint(), CommandProblem.keyFile(pinned.type())), "hostKey");
            }
            if (key == null) {
                throw new Refused(keyExchangeProblem(host, pinned, e), "hostKey");
            }
            steps.add("hostKey");
            throw new Refused(CommandProblem.of(Kind.AUTH_FAILED, host.name(),
                    settings.password() != null ? "password rejected" : "key rejected"), "authenticated");
        }
        client.presented().remove(session);
        steps.add("hostKey");
        steps.add("authenticated");
        return session;
    }

    /** No key was presented: the key exchange failed before it (no common algorithm, or the link dropped). */
    private static CommandProblem keyExchangeProblem(RegisteredHost host, HostKey pinned, Exception e) {
        String text = String.valueOf(rootMessage(e)).toLowerCase(java.util.Locale.ROOT);
        if (text.contains("negotiat") || text.contains("no matching") || text.contains("kex")) {
            return pinned.type().equals("ssh-rsa") ? CommandProblem.of(Kind.WEAK_HOST_KEY, host.name())
                    : CommandProblem.of(Kind.CONNECT_FAILED, host.name(),
                    "the server offers no " + pinned.type() + " host key");
        }
        return CommandProblem.of(Kind.CONNECT_FAILED, host.name(), "the connection closed during the key exchange");
    }

    private List<KeyPair> identities(RegisteredHost host) throws Refused {
        HostDefinition settings = host.resolved();
        Path file;
        try {
            file = Path.of(settings.privateKeyFile());
        } catch (RuntimeException e) {
            throw new Refused(CommandProblem.of(Kind.BAD_HOST, host.name(), "private-key-file is not a path"), "connected");
        }
        if (!Files.isReadable(file)) {
            throw new Refused(CommandProblem.of(Kind.BAD_HOST, host.name(), "private-key-file cannot be read"),
                    "connected");
        }
        String passphrase = settings.privateKeyPassphrase();
        try (InputStream in = Files.newInputStream(file)) {
            Iterable<KeyPair> pairs = SecurityUtils.loadKeyPairIdentities(null, NamedResource.ofName("private-key-file"),
                    in, passphrase == null ? FilePasswordProvider.EMPTY : FilePasswordProvider.of(passphrase));
            List<KeyPair> list = new ArrayList<>();
            if (pairs != null) {
                pairs.forEach(list::add);
            }
            if (list.isEmpty()) {
                throw new Refused(CommandProblem.of(Kind.BAD_HOST, host.name(),
                        "private-key-file holds no key this client reads (OpenSSH or PEM)"), "connected");
            }
            return list;
        } catch (Refused refused) {
            throw refused;
        } catch (Exception e) {
            throw new Refused(CommandProblem.of(Kind.BAD_HOST, host.name(), passphrase == null
                    ? "private-key-file cannot be read as an OpenSSH or PEM key (is it encrypted? set private-key-passphrase)"
                    : "private-key-file cannot be read with private-key-passphrase"), "connected");
        }
    }

    private HostClient client(RegisteredHost host, HostKey pinned) {
        if (closed) {
            throw new IllegalStateException("closed");
        }
        return clients.computeIfAbsent(host.hash(), hash -> {
            Map<ClientSession, PublicKey> presented = new ConcurrentHashMap<>();
            SshClient created = SshClient.setUpDefaultClient();
            List<NamedFactory<Signature>> signatures = new ArrayList<>();
            for (String name : pinned.signatureAlgorithms()) {
                signatures.add(Objects.requireNonNull(BuiltinSignatures.fromFactoryName(name), name));
            }
            created.setSignatureFactories(signatures);
            // the restricted list above is for the host key; a user's own key may be of any secure type
            created.setUserAuthFactories(List.of(new UserAuthPublicKeyFactory(USER_KEY_SIGNATURES),
                    UserAuthPasswordFactory.INSTANCE));
            created.setKeyIdentityProvider(session -> List.of());
            created.setServerKeyVerifier((session, address, key) -> {
                presented.put(session, key);
                return pinned.matches(key);
            });
            created.start();
            return new HostClient(created, presented);
        });
    }

    @Override
    public void close() {
        closed = true;
        clients.values().forEach(client -> {
            try {
                client.client().stop();
            } catch (RuntimeException e) {
                // closing anyway
            }
        });
        clients.clear();
    }

    private static void closeQuietly(ClientSession session) {
        try {
            session.close(true);
        } catch (RuntimeException e) {
            // already closing
        }
    }

    private static String connectReason(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof UnknownHostException) {
                return "unknown host";
            }
            if (t instanceof ConnectException) {
                return "refused";
            }
            if (t instanceof NoRouteToHostException) {
                return "unreachable";
            }
            if (t instanceof SocketTimeoutException) {
                return "timed out";
            }
        }
        String text = String.valueOf(rootMessage(e)).toLowerCase(java.util.Locale.ROOT);
        return text.contains("timeout") || text.contains("timed out") ? "timed out" : "could not connect";
    }

    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getMessage() == null ? e.getMessage() : root.getMessage();
    }

    private static <T> OperationResult<T> failure(CommandProblem problem) {
        return problem.toResult();
    }

}
