package com.idm.test.engine;

import com.idm.test.engine.expr.ExpressionEvaluator;
import com.idm.test.engine.expr.ExpressionEvaluator.ExpressionException;
import com.idm.test.engine.functions.FunctionLibrary;
import com.idm.test.engine.i18n.KeyedArgumentException;
import com.idm.test.engine.model.FixtureSpec;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.StepSpec;
import com.idm.test.engine.model.WaitSpec;
import com.idm.test.engine.spi.Message;
import com.idm.test.engine.spi.StepType;
import com.idm.test.engine.steps.FunctionCallStep;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Checks a scenario before anything executes.
 * <p>
 * Validating up front matters more here than in most systems: a scenario can spend minutes
 * waiting for provisioning, and discovering a typo after that wait is expensive. Every
 * message names the file and the step, because the reader may not be a Java developer.
 */
public final class ScenarioValidator {

    /**
     * Stand-ins for whatever timeout/poll defaults the engine will actually run with. Only
     * used to probe {@link WaitSpec#parse} for a shape or duration-string error; when a
     * {@code wait} value is well-formed, the real defaults never come into play here.
     */
    private static final Duration PLACEHOLDER_DURATION = Duration.ofSeconds(1);

    /** Reserved: handled by the engine itself rather than by a registered step type. */
    private static final String SET_STEP = "set";

    private static final String DESCRIPTION = "description";

    /**
     * The rule for a literal {@code as:}/{@code set:} name: a letter or underscore, followed by
     * letters, digits or underscores. Deliberately excludes {@code $}, {@code {} and {@code }} —
     * the characters that would let {@code ${...}} or {@code js:{ }} sneak a computed or
     * referenced name past validation (see the "as: is read raw by the validator" finding).
     */
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /**
     * A step's or cleanup entry's description is text for people: ${…} references are fine, a
     * js:{ … } expression is not (a description must never compute anything).
     */
    private static void requireTextDescription(Map<String, Object> params, Locate locate) {
        if (!params.containsKey(DESCRIPTION)) {
            return;
        }
        if (!(params.get(DESCRIPTION) instanceof String text)) {
            throw locate.at(Message.of("validation.description.notText"));
        }
        boolean expression;
        try {
            expression = Interpolator.expressionBody(text) != null;
        } catch (IllegalArgumentException malformed) {
            expression = true;
        }
        if (expression) {
            throw locate.at(Message.of("validation.description.expression"));
        }
    }

    /** Builds the located error for one entry, so helpers work for steps and cleanup alike. */
    @FunctionalInterface
    private interface Locate {
        ValidationException at(Message problem);
    }

    private final Map<String, StepType> registry;
    private final Set<String> generatorNames;
    private final ExpressionEvaluator evaluator;
    private final FunctionLibrary library;

    /**
     * @param registry       known step types, by name
     * @param generatorNames fixture generator names {@code FixtureFactory} understands —
     *                       taken as a parameter, rather than read off {@code FixtureFactory}
     *                       directly, so this module has no hidden coupling to it; callers
     *                       wire the two together explicitly (see {@code FixtureFactory
     *                       .SUPPORTED_GENERATORS})
     */
    public ScenarioValidator(Map<String, StepType> registry, Set<String> generatorNames) {
        this(registry, generatorNames, new ExpressionEvaluator(), FunctionLibrary.empty());
    }

    /** As the two-argument form, with the user's function library: its names are known in expressions and may not be rebound. */
    public ScenarioValidator(Map<String, StepType> registry, Set<String> generatorNames, FunctionLibrary library) {
        this(registry, generatorNames, new ExpressionEvaluator(), library);
    }

    /**
     * @param registry       known step types, by name
     * @param generatorNames fixture generator names {@code FixtureFactory} understands
     * @param evaluator      used only to check a {@code js:{ }} expression compiles — see
     *                       {@link ExpressionEvaluator#validate(String)}. Never used to evaluate
     *                       an expression: validation must not run scenario logic.
     */
    public ScenarioValidator(
            Map<String, StepType> registry, Set<String> generatorNames,
            ExpressionEvaluator evaluator) {
        this(registry, generatorNames, evaluator, evaluator.library());
    }

    private ScenarioValidator(
            Map<String, StepType> registry, Set<String> generatorNames,
            ExpressionEvaluator evaluator, FunctionLibrary library) {
        if (registry.containsKey(SET_STEP)) {
            throw new IllegalArgumentException(
                    "'" + SET_STEP + "' is a reserved step type and cannot be registered");
        }
        this.registry = registry;
        this.generatorNames = generatorNames;
        this.evaluator = evaluator;
        this.library = library;
    }

    /**
     * @throws ValidationException on the first problem found
     */
    public void validate(Scenario scenario, String sourceName) {
        if (scenario.steps().isEmpty()) {
            throw new ValidationException(sourceName, Message.of("validation.noSteps"));
        }

        validateFixtures(scenario.fixtures(), sourceName);

        Set<String> known = new LinkedHashSet<>(scenario.fixtures().keySet());

        for (int i = 0; i < scenario.steps().size(); i++) {
            int index = i;
            StepSpec step = scenario.steps().get(i);

            requireTextDescription(step.params(),
                    problem -> new ValidationException(sourceName, index, step.type(), problem));

            if (SET_STEP.equals(step.type())) {
                List<String> names = boundNames(step);
                Object description = step.params().get(DESCRIPTION);
                if (names.isEmpty()) {
                    throw new ValidationException(sourceName, i, step.type(), Message.of("validation.set.empty"));
                }
                if (description != null) {
                    requireKnownReferences(description, known, sourceName, i, step.type());
                }
                for (String name : names) {
                    Object value = step.params().get(name);
                    requireWellFormedExpressions(value,
                            problem -> new ValidationException(sourceName, index, step.type(), problem));
                    requireKnownReferences(value, known, sourceName, i, step.type());
                    requireFreshBinding(name, known, sourceName, i, step.type(), "set:");
                    known.add(name);   // later entries may read earlier ones
                }
                continue;
            }

            StepType type = registry.get(step.type());

            if (type == null) {
                throw new ValidationException(sourceName, i, step.type(),
                        Message.of("validation.step.unknownType", new TreeSet<>(registry.keySet())));
            }

            // Don't trust acceptedParams() alone: an override (as LdapCreateStep's hardcoded
            // Set.of(...) demonstrates, and every later step type will copy that template)
            // could drop a required parameter or 'wait' without anyone noticing, and this
            // validator would then reject a perfectly valid scenario as if the parameter
            // were unknown. The effective accepted set always includes requiredParams() and,
            // for a retryable step, 'wait' — regardless of what acceptedParams() returns. See
            // StepType.acceptedParams() javadoc.
            Set<String> accepted = new LinkedHashSet<>(type.acceptedParams());
            accepted.addAll(type.requiredParams());
            accepted.add("as");                 // any step's result may be captured
            accepted.add(DESCRIPTION);
            if (type.retryable()) {
                accepted.add("wait");
            }

            for (String required : new TreeSet<>(type.requiredParams())) {
                if (!step.params().containsKey(required)) {
                    throw new ValidationException(sourceName, i, step.type(),
                            Message.of("validation.step.missingParam", required, unrecognizedHint(step, accepted)));
                }
            }

            // Checked before the generic accepted-parameter scan below so this step type's
            // own explanation wins: 'wait' on a non-retryable step is never in that step's
            // accepted set either, and the two checks must not both fire for the same cause.
            if (step.params().containsKey("wait")) {
                if (!type.retryable()) {
                    throw new ValidationException(sourceName, i, step.type(), Message.of("validation.step.waitOnAction"));
                }

                // WaitSpec.parse is otherwise only called once the step actually runs, which
                // is exactly the late failure this validator exists to prevent: a bad shape
                // (e.g. a string where a map or `true` belongs) or a bad duration string
                // (e.g. '30x') would only surface after every earlier step had executed.
                //
                // NOTE: this parses 'wait' before interpolation, while ScenarioEngine parses
                // it after resolving ${...} references (see runStep). A future config-style
                // fixture producing something like `wait: {timeout: ${cfg.timeout}}` would
                // therefore be falsely rejected here even though the engine would resolve it
                // fine at runtime. Not reachable today: every current fixture generator only
                // ever produces user data, never a value a 'wait' would reference.
                try {
                    WaitSpec.parse(step.params().get("wait"), PLACEHOLDER_DURATION, PLACEHOLDER_DURATION);
                } catch (IllegalArgumentException e) {
                    throw new ValidationException(sourceName, i, step.type(),
                            Message.of("validation.step.invalidWait", problemOf(e)));
                }
            }

            for (String supplied : step.params().keySet()) {
                if (!accepted.contains(supplied)) {
                    throw new ValidationException(sourceName, i, step.type(),
                            Message.of("validation.step.unknownParam", supplied, step.type(), new TreeSet<>(accepted)));
                }
            }
            Optional<Message> literal = type.literalProblem(step.params());
            if (literal.isPresent()) {
                throw new ValidationException(sourceName, i, step.type(), literal.get());
            }
            Optional<Message> functionCall = functionCallProblem(step.type(), step.params());
            if (functionCall.isPresent()) {
                throw new ValidationException(sourceName, i, step.type(), functionCall.get());
            }

            requireWellFormedExpressions(step.params(),
                    problem -> new ValidationException(sourceName, index, step.type(), problem));
            Map<String, Object> immediate = new LinkedHashMap<>(step.params());
            type.deferredParams().forEach(immediate::remove);
            requireKnownReferences(immediate, known, sourceName, i, step.type());
            for (String name : type.deferredParams()) {
                if (step.params().containsKey(name)) {
                    requireDeferred(name, step.params().get(name), known, type.deferredBindings(),
                            sourceName, i, step.type());
                }
            }

            for (String asName : boundNames(step)) {
                if (!IDENTIFIER.matcher(asName).matches()) {
                    throw new ValidationException(sourceName, i, step.type(), Message.of("validation.step.asInvalid", asName));
                }
                requireFreshBinding(asName, known, sourceName, i, step.type(), "as:");
                known.add(asName);
            }
        }

        // Cleanup runs after everything, so it may reference any name bound anywhere above.
        validateCleanup(scenario.cleanup(), known, sourceName);
    }

    /**
     * Checks fixtures on their own: no helper names, known generators, usable password rules. A
     * group's fixtures are checked this way once, whatever its test cases do.
     *
     * @throws ValidationException on the first problem found
     */
    public void validateFixtures(Map<String, FixtureSpec> fixtures, String sourceName) {
        for (Map.Entry<String, FixtureSpec> fixture : fixtures.entrySet()) {
            if (ExpressionEvaluator.HELPERS.contains(fixture.getKey())) {
                throw new ValidationException(sourceName, Message.of("validation.fixture.helperName", fixture.getKey()));
            }

            if (library.fileOf(fixture.getKey()).isPresent()) {
                throw new ValidationException(sourceName,
                        Message.of("validation.binding.functionName", "fixture", fixture.getKey()));
            }

            String generator = fixture.getValue().generate();
            if (generator != null && !generatorNames.contains(generator)) {
                throw new ValidationException(sourceName, Message.of("validation.fixture.unknownGenerator",
                        fixture.getKey(), generator, new TreeSet<>(generatorNames)));
            }
            validatePasswordRules(fixture.getKey(), fixture.getValue(), sourceName);
        }
    }

    /**
     * Checks cleanup entries on their own, against the names they may reference. A group's cleanup
     * is checked this way once, against the group fixtures and what the group setup binds.
     *
     * @throws ValidationException on the first problem found
     */
    public void validateCleanup(List<StepSpec> cleanup, Set<String> known, String sourceName) {
        for (int i = 0; i < cleanup.size(); i++) {
            validateCleanupEntry(cleanup.get(i), i, known, sourceName);
        }
    }

    /**
     * Rejects an {@code as:} or {@code set:} name that is already bound — by a fixture, an
     * earlier {@code as:}, or an earlier {@code set:} entry. Without this, {@code as: user}
     * silently overwrites the {@code user} fixture: the validator would see {@code known}
     * already contains {@code user} and pass, and {@code ${user.userId}} would then fail at run
     * time pointing at the wrong step.
     */
    private void requireFreshBinding(
            String name, Set<String> known, String sourceName, int index, String stepType,
            String keyword) {
        if (ExpressionEvaluator.HELPERS.contains(name)) {
            throw new ValidationException(sourceName, index, stepType,
                    Message.of("validation.binding.helperName", keyword, name));
        }

        if (library.fileOf(name).isPresent()) {
            throw new ValidationException(sourceName, index, stepType,
                    Message.of("validation.binding.functionName", keyword, name));
        }

        if (known.contains(name)) {
            throw new ValidationException(sourceName, index, stepType,
                    Message.of("validation.binding.shadows", keyword, name));
        }
    }

    /**
     * Checks every {@code js:{ ... }} expression in {@code value} is well-formed, before
     * anything runs: not embedded in a larger string, properly closed, non-empty, and
     * syntactically valid JavaScript. {@code Interpolator.references} deliberately swallows a
     * malformed expression (it is a query and must not throw), so nothing else in this
     * validator would otherwise catch one — it would only surface once the scenario actually
     * ran, possibly after a multi-minute wait on an earlier step.
     * <p>
     * Compiles but never evaluates: see {@link ExpressionEvaluator#validate(String)}. Expressions
     * compute values, they never perform actions, and validating one must not be an action
     * either.
     */
    private void requireWellFormedExpressions(Object value, Locate locate) {
        if (value instanceof String text) {
            String expression;
            try {
                expression = Interpolator.expressionBody(text);
            } catch (IllegalArgumentException malformed) {
                throw locate.at(problemOf(malformed));
            }
            if (expression != null) {
                try {
                    evaluator.validate(expression);
                } catch (ExpressionException syntaxError) {
                    throw locate.at(syntaxError.detail() != null
                            ? syntaxError.detail() : Message.of("engine.text", syntaxError.getMessage()));
                }
            }
        } else if (value instanceof Map<?, ?> map) {
            map.values().forEach(v -> requireWellFormedExpressions(v, locate));
        } else if (value instanceof List<?> list) {
            list.forEach(v -> requireWellFormedExpressions(v, locate));
        }
    }

    /**
     * Every {@code ${...}} reference must name something that exists at this point in the
     * scenario. Checking order matters: a reference to a name bound by a *later* step is a
     * mistake worth catching at load, not three minutes into a provisioning wait.
     */
    private void requireKnownReferences(
            Object value, Set<String> known, String sourceName, int index, String stepType) {

        for (String reference : Interpolator.references(value, library.functionNames())) {
            if (!known.contains(reference)) {
                throw new ValidationException(sourceName, index, stepType,
                        Message.of("validation.ref.unknown", reference));
            }
        }
    }

    /**
     * A deferred parameter is evaluated by its step, once per attempt, so it must be a
     * js:{ … } expression (or a non-empty list of them). Its references may name the step's
     * bindings, e.g. {@code response}, as well as everything known at this point.
     */
    private void requireDeferred(String name, Object value, Set<String> known, Set<String> bindings,
                                        String sourceName, int index, String stepType) {
        List<?> items = value == null ? List.of() : value instanceof List<?> list ? list : List.of(value);
        if (items.isEmpty()) {
            throw new ValidationException(sourceName, index, stepType, Message.of("validation.deferred.empty", name));
        }
        for (Object item : items) {
            String text = String.valueOf(item);
            if (!(item instanceof String) || Interpolator.expressionBody(text) == null) {
                throw new ValidationException(sourceName, index, stepType,
                        Message.of("validation.deferred.notExpression", name, text));
            }
        }
        Set<String> visible = new LinkedHashSet<>(known);
        visible.addAll(bindings);
        requireKnownReferences(value, visible, sourceName, index, stepType);
    }

    /**
     * Flags supplied parameter names that {@code accepted} does not recognize, so a missing
     * required parameter caused by a typo (e.g. {@code expct} instead of {@code expect})
     * names the stray key instead of only the parameter that never showed up. Returns "" when
     * every supplied name is recognized, so the plain "missing required parameter" message is
     * unchanged in the common case.
     * <p>
     * This only enriches the message the required-parameter check already throws; it does not
     * move or duplicate that check, so it cannot double-report alongside the 'wait' or
     * accepted-parameter checks below.
     */
    private static Object unrecognizedHint(StepSpec step, Set<String> accepted) {
        Set<String> unrecognized = new TreeSet<>(step.params().keySet());
        unrecognized.removeAll(accepted);
        if (unrecognized.isEmpty()) {
            return "";
        }
        return Message.of("validation.step.unrecognizedHint", unrecognized);
    }

    /**
     * What is wrong with a {@code function.call}'s literal values: a function the library does not declare,
     * {@code args} that is not a list, a {@code timeout} that is no duration. A value still holding
     * {@code ${...}} or {@code js:} is checked when the step runs.
     */
    private Optional<Message> functionCallProblem(String stepType, Map<String, Object> params) {
        if (!FunctionCallStep.NAME.equals(stepType)) {
            return Optional.empty();
        }
        Object function = params.get(FunctionCallStep.FUNCTION);
        if (function instanceof String name && !isComputed(name) && !library.functionNames().contains(name)) {
            return Optional.of(Message.of("validation.function.unknown", name, library.functionNames()));
        }
        Object args = params.get(FunctionCallStep.ARGS);
        if (args != null && !(args instanceof List<?>)) {
            return Optional.of(Message.of("validation.function.argsNotList"));
        }
        Object timeout = params.get(FunctionCallStep.TIMEOUT);
        if (timeout != null && !(timeout instanceof String text && isComputed(text))) {
            try {
                WaitSpec.parseDuration(String.valueOf(timeout));
            } catch (IllegalArgumentException e) {
                return Optional.of(Message.of("validation.function.badTimeout", problemOf(e)));
            }
        }
        return Optional.empty();
    }

    private static boolean isComputed(String text) {
        return text.contains("${") || text.startsWith("js:");
    }

    /** An exception's problem by key; its plain text, unchanged, when it has no key. */
    private static Message problemOf(IllegalArgumentException e) {
        return e instanceof KeyedArgumentException keyed ? keyed.detail() : Message.of("engine.text", e.getMessage());
    }

    /**
     * A cleanup entry is an action run once after the steps. It cannot wait, capture, bind or
     * assert, and it may reference any name the scenario binds anywhere.
     */
    private void validateCleanupEntry(StepSpec entry, int index, Set<String> known, String sourceName) {
        Locate locate = problem -> ValidationException.forCleanup(sourceName, index, entry.type(), problem);

        if (SET_STEP.equals(entry.type())) {
            throw locate.at(Message.of("validation.cleanup.set"));
        }

        StepType type = registry.get(entry.type());
        if (type == null) {
            throw locate.at(Message.of("validation.step.unknownType", new TreeSet<>(registry.keySet())));
        }
        if (type.retryable()) {
            throw locate.at(Message.of("validation.cleanup.assertion", entry.type()));
        }
        for (String reserved : List.of("wait", "as")) {
            if (entry.params().containsKey(reserved)) {
                throw locate.at(Message.of("validation.cleanup.reserved", reserved));
            }
        }
        requireTextDescription(entry.params(), locate);

        Set<String> accepted = new LinkedHashSet<>(type.acceptedParams());
        accepted.addAll(type.requiredParams());
        accepted.add(DESCRIPTION);

        for (String required : new TreeSet<>(type.requiredParams())) {
            if (!entry.params().containsKey(required)) {
                throw locate.at(Message.of("validation.step.missingParam", required, ""));
            }
        }
        for (String supplied : entry.params().keySet()) {
            if (!accepted.contains(supplied)) {
                throw locate.at(Message.of("validation.step.unknownParam", supplied, entry.type(), new TreeSet<>(accepted)));
            }
        }
        Optional<Message> literal = type.literalProblem(entry.params());
        if (literal.isPresent()) {
            throw locate.at(literal.get());
        }
        Optional<Message> functionCall = functionCallProblem(entry.type(), entry.params());
        if (functionCall.isPresent()) {
            throw locate.at(functionCall.get());
        }

        requireWellFormedExpressions(entry.params(), locate);

        for (String reference : Interpolator.references(entry.params(), library.functionNames())) {
            if (!known.contains(reference)) {
                throw locate.at(Message.of("validation.cleanup.unknownRef", reference));
            }
        }
    }

    /**
     * A fixture's {@code password:} (ITF-78): only beside {@code generate: random-user}; known
     * properties and integers; inline rules that can generate a password. A named policy is checked
     * before the run, where the settings are known.
     */
    private static void validatePasswordRules(String fixture, FixtureSpec spec, String sourceName) {
        if (spec.password() == null) {
            return;
        }
        if (!"random-user".equals(spec.generate())) {
            throw new ValidationException(sourceName, Message.of("validation.fixture.passwordWithoutGenerator", fixture));
        }
        Map<String, Object> rules = spec.password();
        try {
            if (rules.containsKey(PasswordRuleSpec.POLICY)) {
                Map<String, Object> withoutPolicy = new java.util.LinkedHashMap<>(rules);
                withoutPolicy.remove(PasswordRuleSpec.POLICY);
                // Keys and integers only: the policy's own values are unknown until the run.
                PasswordRuleSpec.resolve(fixture, withoutPolicy, Map.of());
            } else {
                PasswordRuleSpec.resolve(fixture, rules, Map.of());
            }
        } catch (com.idm.test.engine.i18n.KeyedArgumentException e) {
            if (rules.containsKey(PasswordRuleSpec.POLICY)
                    && PasswordRuleSpec.isInvalidRules(e.detail())) {
                return;
            }
            throw new ValidationException(sourceName, e.detail());
        }
    }

    /**
     * The names {@code steps} bind, in order: every key of a {@code set} step but {@code description},
     * and every {@code as:} value. The one statement of which names a step binds; the checks above and
     * the group cleanup's check ({@link ScenarioFiles}) both read it.
     */
    public static Set<String> boundNames(List<StepSpec> steps) {
        Set<String> names = new LinkedHashSet<>();
        steps.forEach(step -> names.addAll(boundNames(step)));
        return names;
    }

    private static List<String> boundNames(StepSpec step) {
        if (SET_STEP.equals(step.type())) {
            return step.params().keySet().stream().filter(name -> !DESCRIPTION.equals(name)).toList();
        }
        Object as = step.params().get("as");
        return as == null ? List.of() : List.of(String.valueOf(as));
    }
}
