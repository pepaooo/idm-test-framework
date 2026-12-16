package com.idm.test.runner.ui.api;

import com.idm.test.engine.ScenarioValidator;
import com.idm.test.engine.ValidationException;
import com.idm.test.engine.functions.FunctionLibrary;
import com.idm.test.engine.functions.FunctionSource;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.spi.Message;
import com.idm.test.runner.SecretMask;
import com.idm.test.runner.ui.PlainSecretLint;
import com.idm.test.runner.ui.Problem;
import com.idm.test.runner.ui.ScenarioProblems;
import com.idm.test.runner.ui.StepSchema;
import com.idm.test.runner.ui.UiSession;
import com.idm.test.wiring.EngineFactory;
import com.idm.test.wiring.FunctionSources;
import com.idm.test.wiring.StepRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The editor's Problems panel and its schema. {@code POST /api/validate} checks text the user is
 * editing — never the file on disk, which it neither reads nor writes: a scenario
 * ({@code scenarios/**.yml|yaml}) is loaded and validated as {@code idmtest validate} does (errors,
 * red: a single-test file's first; a group file's group problem and one per broken test case) and
 * checked for plain-text passwords (warnings, amber); a settings file
 * ({@code config/*.yml|yaml}) only for plain-text passwords; a library file ({@code functions/**.js}, not
 * under {@code functions/lib/}) as the function library loads it, with the text sent in place of the file on
 * disk and the workspace's other library files as they are on disk (an error on the line of a syntax error,
 * or of the declaration a name problem is about). {@code secrets.env} is never accepted.
 * The {@code path} is workspace-relative and only says what kind of file it is and how messages
 * name it, so this works whether or not a workspace is open. While one is open, a scenario is validated
 * against the workspace's function library, as {@code idmtest validate} does (a library that does not load
 * is the scenario's one error). No problem text contains a value
 * under a secret-looking key: such values are masked in validator and parser messages.
 * <p>
 * {@code GET /api/schema/scenario} is the step-vocabulary JSON Schema, computed once.
 */
@RestController
class ValidationController {

    private static final String SCENARIOS = "scenarios";
    private static final String CONFIG = "config";
    private static final String FUNCTIONS = "functions";
    private static final String SECRETS_FILE = "secrets.env";

    private final UiSession session;
    private final ScenarioValidator validator = EngineFactory.validator(StepRegistry.forValidation());
    private final String schema = StepSchema.of(StepRegistry.forValidation());

    ValidationController(UiSession session) {
        this.session = session;
    }

    record ValidateRequest(String path, String content) {
    }

    record ProblemBody(String severity, int line, int column, String message, String key) {
    }

    record Problems(List<ProblemBody> problems) {
    }

    @PostMapping("/api/validate")
    Problems validate(@RequestBody ValidateRequest request, HttpServletRequest http) {
        Kind kind = kind(request.path());
        if (request.content() == null) {
            throw ApiError.badRequest("runner.ui.request.invalid", "content");
        }
        String content = request.content();
        List<Problem> problems = new ArrayList<>();
        if (kind == Kind.FUNCTION) {
            problems.addAll(functionProblems(request.path().substring(FUNCTIONS.length() + 1), content));
        } else {
            if (kind == Kind.SCENARIO) {
                String sourceName = request.path().substring(SCENARIOS.length() + 1);
                problems.addAll(scenarioProblems(content, sourceName));
            }
            problems.addAll(PlainSecretLint.check(content,
                    kind == Kind.SCENARIO ? PlainSecretLint.FileKind.SCENARIO : PlainSecretLint.FileKind.SETTINGS));
        }
        problems.sort(Comparator.comparingInt(Problem::line).thenComparingInt(Problem::column)
                .thenComparing(Problem::severity));

        Locale locale = ApiError.locale(http.getHeader("Accept-Language"), session.locale());
        SecretMask mask = kind == Kind.FUNCTION ? SecretMask.ofValues(List.of())
                : SecretMask.ofValues(PlainSecretLint.literals(content));
        return new Problems(problems.stream()
                .map(p -> new ProblemBody(p.severity().json(), p.line(), p.column(),
                        mask.apply(Messages.render(p.message(), locale)), p.key()))
                .toList());
    }

    /**
     * The scenario's problems against the open workspace's function library (none: the built-in names only).
     * A library that does not load is the one problem, at line 1: {@code idmtest validate} stops there too.
     */
    private List<Problem> scenarioProblems(String content, String sourceName) {
        Path workspace = session.workspace();
        List<FunctionSource> sources = workspace == null ? List.of()
                : FunctionSources.fromDirectory(workspace.resolve(FUNCTIONS));
        if (sources.isEmpty()) {
            return ScenarioProblems.check(content, sourceName, validator);
        }
        FunctionLibrary library;
        try {
            library = FunctionLibrary.load(sources);
        } catch (ValidationException e) {
            return List.of(libraryProblem(e, null, null));
        }
        return ScenarioProblems.check(content, sourceName,
                EngineFactory.validator(StepRegistry.forValidation(), library));
    }

    /**
     * The problems of library file {@code name} (its path under {@code functions/}) with {@code content}: the
     * library loaded with this text in place of the file, and the workspace's other library files from disk.
     */
    private List<Problem> functionProblems(String name, String content) {
        Path workspace = session.workspace();
        List<FunctionSource> sources = new ArrayList<>();
        if (workspace != null) {
            for (FunctionSource source : FunctionSources.fromDirectory(workspace.resolve(FUNCTIONS))) {
                if (!source.name().equals(name)) {
                    sources.add(source);
                }
            }
        }
        sources.add(new FunctionSource(name, content.getBytes(StandardCharsets.UTF_8)));
        try {
            FunctionLibrary.load(sources);
            return List.of();
        } catch (ValidationException e) {
            return List.of(libraryProblem(e, name, content));
        }
    }

    /**
     * The library's problem as an error: on the line of a syntax error in {@code name}, or of the declaration of
     * the function a name problem is about in {@code content}; else line 1.
     */
    private static Problem libraryProblem(ValidationException e, String name, String content) {
        Message problem = e.where().map(ValidationException.Where::problem).orElse(e.detail());
        List<Object> args = problem.args();
        int line = 1;
        if (name != null && "validation.functions.syntax".equals(problem.key()) && name.equals(args.getFirst())
                && args.get(1) instanceof Number number) {
            line = Math.max(1, number.intValue());
        } else if (content != null && ("validation.functions.duplicate".equals(problem.key())
                || "validation.functions.reserved".equals(problem.key()))) {
            line = declarationLine(content, String.valueOf(args.getFirst()));
        }
        return new Problem(Problem.Severity.ERROR, line, 1, problem.key(), e.detail());
    }

    /** The line of {@code function <name>} in {@code content}; 1 when it is not there. */
    private static int declarationLine(String content, String function) {
        Matcher matcher = Pattern.compile("\\bfunction\\s+" + Pattern.quote(function) + "\\s*\\(").matcher(content);
        if (!matcher.find()) {
            return 1;
        }
        return (int) content.substring(0, matcher.start()).chars().filter(c -> c == '\n').count() + 1;
    }

    @GetMapping(value = "/api/schema/scenario", produces = MediaType.APPLICATION_JSON_VALUE)
    String schema() {
        return schema;
    }

    private enum Kind { SCENARIO, CONFIG, FUNCTION }

    /** What the workspace-relative {@code path} is; refuses {@code secrets.env} and anything else. */
    private static Kind kind(String path) {
        if (path == null || path.isEmpty() || path.startsWith("/") || path.contains("\\")
                || path.contains(":") || path.indexOf('\0') >= 0) {
            throw ApiError.badRequest("runner.ui.validate.badPath", path == null ? "" : path);
        }
        String[] parts = path.split("/", -1);
        if (parts[parts.length - 1].equalsIgnoreCase(SECRETS_FILE)) {
            throw ApiError.badRequest("runner.ui.validate.secretsFile");
        }
        for (String part : parts) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw ApiError.badRequest("runner.ui.validate.badPath", path);
            }
        }
        String lower = path.toLowerCase(Locale.ROOT);
        boolean yaml = lower.endsWith(".yml") || lower.endsWith(".yaml");
        if (yaml && parts.length >= 2 && parts[0].equals(SCENARIOS)) {
            return Kind.SCENARIO;
        }
        if (yaml && parts.length == 2 && parts[0].equals(CONFIG)) {
            return Kind.CONFIG;
        }
        // a library file as FunctionSources reads them: not in lib/ (JARs), no dot-name on the way
        if (path.endsWith(".js") && parts.length >= 2 && parts[0].equals(FUNCTIONS) && !parts[1].equals("lib")
                && Arrays.stream(parts).noneMatch(part -> part.startsWith("."))) {
            return Kind.FUNCTION;
        }
        throw ApiError.badRequest("runner.ui.validate.badPath", path);
    }
}
