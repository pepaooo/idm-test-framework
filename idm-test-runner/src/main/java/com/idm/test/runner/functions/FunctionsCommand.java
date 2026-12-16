package com.idm.test.runner.functions;

import com.idm.test.engine.functions.FunctionSource;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.spi.Message;
import com.idm.test.runner.CommandLine;
import com.idm.test.runner.ExitCodes;
import com.idm.test.runner.UsageException;
import com.idm.test.runner.Workspace;
import com.idm.test.runner.commands.CommandsCommand;
import com.idm.test.wiring.FunctionSources;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.BufferedReader;
import java.io.PrintStream;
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

        Library library = library(workspace, profile);
        FunctionSettings settings = library.settings();
        List<FunctionSource> sources = library.files();
        List<FunctionJars.Jar> jars = library.jars();
        String hash = library.hash();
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
        if (jars.isEmpty()) {
            out.println(text(Message.of("runner.functions.none"), locale));
        }
        for (FunctionJars.Jar jar : jars) {
            out.println(text(Message.of("runner.functions.entry", jar.name(), String.valueOf(jar.bytes().length)),
                    locale));
        }
        out.println(text(Message.of("runner.functions.javaClasses", String.join(", ", settings.javaClasses())), locale));
        out.println(text(Message.of("runner.functions.settings"), locale));
        if (settings.settingsShown().isEmpty()) {
            out.println(text(Message.of("runner.functions.none"), locale));
        }
        for (Map.Entry<String, String> setting : settings.settingsShown().entrySet()) {
            out.println(text(Message.of("runner.functions.setting", setting.getKey(), setting.getValue()), locale));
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

    /**
     * The library of a workspace as one approval covers it, read from disk now.
     *
     * @param files    the library files, in load order
     * @param jars     the JARs of {@code functions/lib/}
     * @param settings the profile's function settings
     * @param hash     their {@link LibraryHash}: the hash a run of the same files asks the approval about
     */
    public record Library(List<FunctionSource> files, List<FunctionJars.Jar> jars, FunctionSettings settings,
                          String hash) {
    }

    /**
     * The library of {@code workspace} with the settings of {@code profile}, hashed as a run hashes it.
     *
     * @throws UsageException for a bad allow-list entry
     */
    public static Library library(Workspace workspace, String profile) {
        FunctionSettings settings = settings(workspace, profile);
        List<FunctionSource> sources = FunctionSources.fromDirectory(workspace.functions());
        List<FunctionJars.Jar> jars = FunctionJars.read(workspace.functionJars());
        return new Library(sources, jars, settings, LibraryHash.of(sources, jars, settings));
    }

    /** The profile's function settings, bound as a run binds them. */
    public static FunctionSettings settings(Workspace workspace, String profile) {
        try (ConfigurableApplicationContext context = CommandsCommand.settingsContext(workspace, profile)) {
            return FunctionSettings.from(context.getEnvironment());
        }
    }

    private static String text(Message message, Locale locale) {
        return Messages.render(message, locale);
    }
}
