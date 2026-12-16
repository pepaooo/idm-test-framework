package com.idm.test.engine.spi;

import com.idm.test.engine.result.Secrets;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * One call of a library function: from a {@code function.call} step, or from a trusted {@code js:{ }}
 * value in an action field. It holds the function and the library file it came from, the arguments, the
 * returned value, the {@code console.log} lines, how long it took, whether it timed out, the error with the
 * library file and line, and the hash of the library it ran under.
 * <p>
 * The constructor masks a value under a secret-looking key at any depth and cuts text at
 * {@link Evidence#MAX_BODY_CHARS}; {@link #called} also masks the arguments whose parameter name looks
 * secret. Known secret values ({@code secrets.env}) are masked by the runner, as for all evidence. Applying
 * the constructor again to its own output changes nothing.
 *
 * @param function       the library function's name
 * @param file           the library file that declares it, for example {@code hr/ids.js}; null when unknown
 * @param field          the action field it was evaluated for ({@code dn}, {@code set: employeeId}); null for
 *                       {@code function.call}
 * @param expression     the expression as written; null for {@code function.call}
 * @param args           the arguments, masked
 * @param result         the returned value, masked; null when nothing was returned or it failed
 * @param log            the {@code console.log} lines, cut
 * @param durationMillis from start to end, or to the timeout
 * @param timedOut       whether it was stopped at its timeout
 * @param error          why it failed, in English; null when it succeeded
 * @param location       where it failed in the library, such as {@code functions/hr/ids.js:3}; or null
 * @param libraryHash    the hash of the library it ran under
 */
public record FunctionEvidence(String function, String file, String field, String expression, List<Object> args,
                               Object result, String log, long durationMillis, boolean timedOut, String error,
                               String location, String libraryHash) implements Evidence {

    public FunctionEvidence {
        args = masked(args);
        result = result instanceof String text ? EvidenceMasking.truncate(text, MAX_BODY_CHARS)
                : Secrets.maskByKey(result);
        log = EvidenceMasking.truncate(log, MAX_BODY_CHARS);
        error = EvidenceMasking.truncate(error, MAX_BODY_CHARS);
    }

    /**
     * A call with arguments, those at a position whose library parameter name looks secret masked.
     *
     * @param parameterNames the function's declared parameter names, in order
     */
    public static FunctionEvidence called(String function, String file, List<String> parameterNames,
                                          List<Object> args, Object result, String log, long durationMillis,
                                          boolean timedOut, String error, String location, String libraryHash) {
        List<Object> shown = new ArrayList<>(args == null ? List.of() : args);
        for (int i = 0; i < shown.size() && i < parameterNames.size(); i++) {
            if (Secrets.isSecret(parameterNames.get(i))) {
                shown.set(i, Secrets.MASK);
            }
        }
        return new FunctionEvidence(function, file, null, null, shown, result, log, durationMillis, timedOut, error,
                location, libraryHash);
    }

    /**
     * This call as made from {@code js:{ }} {@code expression}, evaluated for the action field {@code field}. When
     * any name in the field's path looks secret ({@code password}, {@code attributes.userPassword}), the expression,
     * every argument and the result are masked. Applying it again to its own output changes nothing.
     */
    public FunctionEvidence inField(String field, String expression) {
        if (secretField(field)) {
            return new FunctionEvidence(function, file, field, Secrets.MASK,
                    args.stream().map(arg -> (Object) Secrets.MASK).toList(), result == null ? null : Secrets.MASK,
                    log, durationMillis, timedOut, error, location, libraryHash);
        }
        return new FunctionEvidence(function, file, field, expression, args, result, log, durationMillis, timedOut,
                error, location, libraryHash);
    }

    /**
     * The names in a field path: {@code set: attributes.mail} gives {@code attributes, mail}, {@code args[2]} gives
     * {@code args}.
     */
    public static List<String> fieldNames(String field) {
        if (field == null) {
            return List.of();
        }
        String path = field.startsWith("set: ") ? field.substring("set: ".length()) : field;
        return Arrays.stream(path.split("[.\\[\\]]"))
                .filter(name -> !name.isEmpty() && !name.chars().allMatch(Character::isDigit))
                .toList();
    }

    /** Whether any name in the field path looks secret. */
    public static boolean secretField(String field) {
        return fieldNames(field).stream().anyMatch(Secrets::isSecret);
    }

    private static List<Object> masked(List<Object> args) {
        if (args == null) {
            return List.of();
        }
        List<Object> masked = new ArrayList<>(args.size());
        for (Object arg : args) {
            masked.add(arg instanceof String text ? EvidenceMasking.truncate(text, MAX_VALUE_CHARS)
                    : Secrets.maskByKey(arg));
        }
        return Collections.unmodifiableList(masked);
    }
}
