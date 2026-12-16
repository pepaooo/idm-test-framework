package com.idm.test.engine.steps;

import com.idm.test.engine.functions.FunctionEnvironment;
import com.idm.test.engine.functions.TrustedEvaluator;
import com.idm.test.engine.functions.TrustedResult;
import com.idm.test.engine.i18n.KeyedArgumentException;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.model.WaitSpec;
import com.idm.test.engine.result.Secrets;
import com.idm.test.engine.spi.FailureKind;
import com.idm.test.engine.spi.FunctionEvidence;
import com.idm.test.engine.spi.Message;
import com.idm.test.engine.spi.StepOutcome;
import com.idm.test.engine.spi.StepType;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Calls a function of the workspace's library (ITF-96).
 * <pre>
 * - function.call:
 *     function: nextEmployeeId
 *     args: [ "HR", "${user.lastName}" ]
 *     timeout: 2m              # optional; the settings' default otherwise (60s)
 *     as: employeeId           # optional: the returned value
 * </pre>
 * The function runs as trusted code ({@link TrustedEvaluator}), only when the library is approved on this
 * machine. It succeeds when the function returns; a throw is a finding. A timeout, an earlier call still
 * running, a refused Java class, a returned Java object, an unknown function, an argument that is not plain
 * data and an unapproved library are setup problems. {@code as:} with nothing returned fails. Not retryable.
 * Usable in {@code cleanup:} (without {@code as:}).
 */
public final class FunctionCallStep implements StepType {

    public static final String NAME = "function.call";
    public static final String FUNCTION = "function";
    public static final String ARGS = "args";
    public static final String TIMEOUT = "timeout";

    private static final Set<String> SETUP_ERRORS = Set.of("engine.function.timedOut",
            "engine.function.earlierStillRunning", "engine.function.classNotAllowed", "engine.function.javaObject",
            "engine.function.notLibraryCode", "engine.function.unknown", "engine.function.argNotPlain",
            "engine.function.notApproved");

    private final FunctionEnvironment environment;
    private final TrustedEvaluator evaluator;

    /** @param environment what the call runs with; null only in {@code StepRegistry.forValidation()} */
    public FunctionCallStep(FunctionEnvironment environment) {
        this.environment = environment;
        this.evaluator = environment == null ? null : new TrustedEvaluator(environment);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> requiredParams() {
        return Set.of(FUNCTION);
    }

    @Override
    public Set<String> acceptedParams() {
        return Set.of(FUNCTION, ARGS, TIMEOUT);
    }

    /** The arguments at a position whose library parameter name looks secret, masked, as in the evidence. */
    @Override
    public Map<String, Object> recordedParams(Map<String, Object> params) {
        if (environment == null || !(params.get(ARGS) instanceof List<?> args)
                || !(params.get(FUNCTION) instanceof String function)) {
            return params;
        }
        List<String> names = environment.library().parameterNames(function);
        List<Object> shown = new ArrayList<>(args);
        for (int i = 0; i < shown.size() && i < names.size(); i++) {
            if (Secrets.isSecret(names.get(i))) {
                shown.set(i, Secrets.MASK);
            }
        }
        Map<String, Object> recorded = new LinkedHashMap<>(params);
        recorded.put(ARGS, shown);
        return recorded;
    }

    @Override
    public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
        String function = String.valueOf(params.get(FUNCTION));
        Object rawArgs = params.get(ARGS);
        if (rawArgs != null && !(rawArgs instanceof List<?>)) {
            return StepOutcome.finalFailure(Message.of("validation.function.argsNotList"));
        }
        List<Object> args = rawArgs == null ? List.of() : new ArrayList<>((List<?>) rawArgs);
        Duration timeout;
        try {
            timeout = params.get(TIMEOUT) == null ? null : WaitSpec.parseDuration(String.valueOf(params.get(TIMEOUT)));
        } catch (KeyedArgumentException e) {
            return StepOutcome.finalFailure(Message.of("validation.function.badTimeout", e.detail()));
        }

        TrustedResult result = evaluator.call(function, args, timeout);
        Message error = result.error();
        FunctionEvidence evidence = FunctionEvidence.called(function,
                environment.library().fileOf(function).orElse(null), environment.library().parameterNames(function),
                args, result.value(), result.log(), result.durationMillis(), result.timedOut(),
                error == null ? null : Messages.english(error), result.location(), environment.libraryHash());

        if (error != null) {
            FailureKind kind = SETUP_ERRORS.contains(error.key()) ? FailureKind.SETUP : FailureKind.FINDING;
            return new StepOutcome(false, Messages.english(error), null, false, evidence, error, kind);
        }
        if (captureRequested && result.returnedNothing()) {
            Message nothing = Message.of("engine.function.nothingToCapture", function);
            return new StepOutcome(false, Messages.english(nothing), null, false, evidence, nothing,
                    FailureKind.SETUP);
        }
        return StepOutcome.success(Message.of("step.function.call.ran", function, result.durationMillis() + " ms"),
                result.value()).withEvidence(evidence);
    }
}
