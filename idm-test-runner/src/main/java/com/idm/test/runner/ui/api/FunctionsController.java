package com.idm.test.runner.ui.api;

import com.idm.test.engine.functions.AbandonedCalls;
import com.idm.test.engine.functions.FunctionSource;
import com.idm.test.engine.spi.Message;
import com.idm.test.runner.SecretMask;
import com.idm.test.runner.SecretsEnv;
import com.idm.test.runner.UsageException;
import com.idm.test.runner.Workspace;
import com.idm.test.runner.functions.FunctionApprovals;
import com.idm.test.runner.functions.FunctionJars;
import com.idm.test.runner.functions.FunctionsCommand;
import com.idm.test.runner.ui.UiSession;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Functions panel (ADR 0008's rule, applied to the function library): {@code GET /api/functions?profile=}
 * shows the workspace's library as one approval covers it — the library files and the JARs of
 * {@code functions/lib/} with their sizes, the allow-list, the settings as written (a secret by its reference,
 * a literal under a secret-looking key as {@code ***}), the hash, whether this machine approved that hash for
 * the profile, and the call an earlier run left running, if any. {@code POST /api/functions/approve?profile=}
 * approves {@code hash} only when it is still the library's hash (409 {@code ui.functions.changed} otherwise),
 * and answers as GET does. The hash is {@link FunctionsCommand#library}'s, the one {@code idmtest functions}
 * shows and a run asks about. Both act on the session's current workspace and are workspace-scoped
 * ({@link WorkspaceGuard}); no resolved secret value is in an answer.
 */
@RestController
class FunctionsController {

    private final UiSession session;

    FunctionsController(UiSession session) {
        this.session = session;
    }

    record ApproveRequest(String hash) {
    }

    /** A file of the library: its name under {@code functions/} (or {@code functions/lib/}) and its size in bytes. */
    record FileEntry(String name, long size) {
    }

    /** The call left running at its timeout: the function, the run it belonged to, and since when (ISO-8601). */
    record Abandoned(String function, String run, String since) {
    }

    record View(List<FileEntry> files, List<FileEntry> jars, List<String> javaClasses, Map<String, String> settings,
                String hash, boolean approved, Abandoned abandoned) {
    }

    @GetMapping("/api/functions")
    View read(@RequestParam String profile) {
        Path root = workspace();
        String name = LabController.profile(profile);
        return view(root, name, library(root, name));
    }

    /**
     * Approves on this machine the library as the panel showed it ({@code hash}; 409 when it changed since) and
     * answers as GET does. The workbench never approves on its own: only this request, from the panel's button.
     */
    @PostMapping("/api/functions/approve")
    View approve(@RequestParam String profile, @RequestBody ApproveRequest request) {
        Path root = workspace();
        String name = LabController.profile(profile);
        FunctionsCommand.Library library = library(root, name);
        if (request == null || request.hash() == null || !request.hash().equals(library.hash())) {
            throw new ApiError(HttpStatus.CONFLICT, Message.of("runner.ui.functions.changed"));
        }
        FunctionApprovals.inUserHome().approve(root, name, library.hash());
        return view(root, name, library);
    }

    private static FunctionsCommand.Library library(Path root, String profile) {
        try {
            return FunctionsCommand.library(new Workspace(root), profile);
        } catch (UsageException e) {
            throw new ApiError(HttpStatus.BAD_REQUEST, Message.of("runner.ui.functions.badSettings", profile, e.detail()));
        }
    }

    private static View view(Path root, String profile, FunctionsCommand.Library library) {
        // the settings are shown as written; masking every value they resolve to (and secrets.env's) guards the rest
        List<String> secrets = new ArrayList<>(library.settings().secretValues());
        secrets.addAll(SecretsEnv.read(new Workspace(root).secretsFile()).values());
        SecretMask mask = SecretMask.ofValues(secrets);
        Map<String, String> settings = new LinkedHashMap<>();
        library.settings().settingsShown().forEach((key, value) -> settings.put(key, mask.apply(value)));
        List<FileEntry> files = new ArrayList<>();
        for (FunctionSource source : library.files()) {
            files.add(new FileEntry(source.name(), source.bytes().length));
        }
        List<FileEntry> jars = new ArrayList<>();
        for (FunctionJars.Jar jar : library.jars()) {
            jars.add(new FileEntry(jar.name(), jar.bytes().length));
        }
        boolean approved = FunctionApprovals.inUserHome().forWorkspace(root, profile).approved(library.hash());
        Abandoned abandoned = AbandonedCalls.current()
                .map(call -> new Abandoned(mask.apply(call.function()), call.runLabel(), call.since().toString()))
                .orElse(null);
        return new View(files, jars, library.settings().javaClasses(), settings, library.hash(), approved, abandoned);
    }

    private Path workspace() {
        Path workspace = session.workspace();
        if (workspace == null) {
            throw ApiError.badRequest("runner.ui.workspace.none");
        }
        return workspace;
    }
}
