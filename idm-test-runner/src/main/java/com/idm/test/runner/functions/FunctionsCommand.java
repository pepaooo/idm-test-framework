package com.idm.test.runner.functions;

import com.idm.test.engine.functions.FunctionSource;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.result.Secrets;
import com.idm.test.engine.spi.Message;
import com.idm.test.runner.CommandLine;
import com.idm.test.runner.ExitCodes;
import com.idm.test.runner.UsageException;
import com.idm.test.runner.Workspace;
import com.idm.test.runner.commands.CommandsCommand;
import com.idm.test.wiring.FunctionSources;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code idmtest functions [list|approve|revoke] --profile <p> [--yes]}: shows the workspace's function library as
 * one approval covers it (the files and JARs with their sizes, the allow-list, the settings as written, secrets by
 * reference, and the hash) and whether this machine approved it for the profile; approves or revokes it.
 * {@code approve} asks y/N unless {@code --yes}. The exit codes are those of {@code idmtest commands}.
 */
public final class FunctionsCommand {

    private FunctionsCommand() {
    }

    public static int run(CommandLine line, BufferedReader in, PrintStream out, PrintStream err,
                          FunctionApprovals approvals) {
        Locale locale = CommandsCommand.locale(line.locale());
        String action = line.action() == null ? "list" : line.action();
        if (!List.of("list", "approve", "revoke").contains(action)) {
            throw new UsageException(Message.of("runner.functions.badAction"));
        }
        if (line.yes() && !action.equals("approve")) {
            throw new UsageException(Message.of("runner.functions.yesOnlyApprove"));
        }
        if (line.profile() == null) {
            throw new UsageException(Message.of("runner.functions.needsProfile"));
        }
        Workspace workspace = Workspace.open(line.workspace());
        Workspace.requireProfile(workspace, line.profile());
        Path root = workspace.root();
        String profile = line.profile();

        if (action.equals("revoke")) {
            boolean removed = approvals.revoke(root, profile);
            out.println(text(Message.of(removed ? "runner.functions.revoked" : "runner.functions.notRevoked"), locale));
            return ExitCodes.OK;
        }

        FunctionSettings settings = settings(workspace, profile);
        List<FunctionSource> sources = FunctionSources.fromDirectory(workspace.functions());
        String hash = LibraryHash.of(sources, workspace.functions(), settings);
        boolean approved = approvals.forWorkspace(root, profile).approved(hash);

        out.println(text(Message.of("runner.functions.header", profile, root), locale));
        out.println(text(Message.of("runner.functions.files"), locale));
        if (sources.isEmpty()) {
            out.println(text(Message.of("runner.functions.none"), locale));
        }
        for (FunctionSource source : sources) {
            out.println(text(Message.of("runner.functions.entry", source.name(), String.valueOf(source.bytes().length)),
                    locale));
        }
        out.println(text(Message.of("runner.functions.jars"), locale));
        List<Path> jars = FunctionJars.list(workspace.functionJars());
        if (jars.isEmpty()) {
            out.println(text(Message.of("runner.functions.none"), locale));
        }
        for (Path jar : jars) {
            out.println(text(Message.of("runner.functions.entry", jar.getFileName().toString(), String.valueOf(size(jar))),
                    locale));
        }
        out.println(text(Message.of("runner.functions.javaClasses", String.join(", ", settings.javaClasses())), locale));
        out.println(text(Message.of("runner.functions.settings"), locale));
        if (settings.settingsAsWritten().isEmpty()) {
            out.println(text(Message.of("runner.functions.none"), locale));
        }
        for (Map.Entry<String, String> setting : settings.settingsAsWritten().entrySet()) {
            out.println(text(Message.of("runner.functions.setting", setting.getKey(),
                    shown(setting.getKey(), setting.getValue())), locale));
        }
        out.println(text(Message.of("runner.functions.hash", hash, text(Message.of(approved
                ? "runner.commands.state.approved" : "runner.commands.state.new"), locale)), locale));

        if (!action.equals("approve")) {
            return ExitCodes.OK;
        }
        if (approved) {
            out.println(text(Message.of("runner.functions.alreadyApproved"), locale));
            return ExitCodes.OK;
        }
        if (line.yes() || CommandsCommand.confirm(text(Message.of("runner.functions.ask"), locale), in, out)) {
            approvals.approve(root, profile, hash);
            out.println(text(Message.of("runner.functions.approved"), locale));
        } else {
            out.println(text(Message.of("runner.functions.skipped"), locale));
        }
        return ExitCodes.OK;
    }

    /** The profile's function settings, bound as a run binds them. */
    public static FunctionSettings settings(Workspace workspace, String profile) {
        try (ConfigurableApplicationContext context = CommandsCommand.settingsContext(workspace, profile)) {
            return FunctionSettings.from(context.getEnvironment());
        }
    }

    /**
     * A setting as written; a literal under a secret-looking key is a password written into the settings, and is
     * not printed. A reference is shown by its name.
     */
    private static String shown(String key, String value) {
        return Secrets.isSecret(key) && !value.contains("${") ? Secrets.MASK : value;
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String text(Message message, Locale locale) {
        return Messages.render(message, locale);
    }
}
