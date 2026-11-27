package com.idm.test.engine.steps;

import com.idm.test.connector.ldap.client.EdirectoryConnector;
import com.idm.test.connector.ldap.client.FindResult;
import com.idm.test.core.model.ErrorType;
import com.idm.test.core.model.OperationResult;
import com.idm.test.engine.spi.Message;
import com.idm.test.engine.result.Secrets;
import com.idm.test.engine.spi.LdapEvidence;
import com.idm.test.engine.spi.StepOutcome;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;

/**
 * The entry an ldap.verify, ldap.update or ldap.delete works on: its {@code dn:}, or the one entry
 * its {@code find:} matches (ITF-33). Exactly one of the two is given; that, and the shape of
 * {@code find:}, are checked by {@link #request} before any I/O. {@link Request#locate} then
 * searches: no match is a failure {@code wait:} retries, more than one is final (waiting won't
 * make an ambiguous search precise).
 */
final class LdapEntry {

    private final String dn;
    private final String findText;
    private final Object where;
    private final StepOutcome failure;
    private final boolean missing;

    private LdapEntry(String dn, String findText, Object where, StepOutcome failure, boolean missing) {
        this.dn = dn;
        this.findText = findText;
        this.where = where;
        this.failure = failure;
        this.missing = missing;
    }

    /** What the step asked for, checked without I/O. */
    static Request request(String step, Map<String, Object> params, LdapTarget target) {
        boolean hasDn = params.containsKey("dn");
        boolean hasFind = params.containsKey("find");
        if (hasDn && hasFind) {
            return Request.refused(Message.of("step.ldap.find.dnAndFind", step));
        }
        if (!hasDn && !hasFind) {
            return Request.refused(Message.of("step.ldap.find.neither", step));
        }
        if (hasDn) {
            String dn = String.valueOf(params.get("dn"));
            return new Request(step, target, LdapTarget.requested(params), dn, null, null, null);
        }
        if (!(params.get("find") instanceof Map<?, ?> find) || find.isEmpty()) {
            return Request.refused(Message.of("step.ldap.find.notMap", step));
        }
        Map<String, String> equalities = new LinkedHashMap<>();
        StringJoiner text = new StringJoiner(", ");
        for (Map.Entry<?, ?> entry : find.entrySet()) {
            String name = String.valueOf(entry.getKey());
            if (!(entry.getValue() instanceof String value) || value.isBlank()) {
                return Request.refused(Message.of("step.ldap.find.badValue", step, name));
            }
            equalities.put(name, value);
            // The search is shown in messages and evidence; a secret-named attribute's value never is.
            text.add(name + "=" + (Secrets.isSecret(name) ? Secrets.MASK : value));
        }
        return new Request(step, target, LdapTarget.requested(params), null, equalities, text.toString(), null);
    }

    /**
     * For {@code ScenarioValidator} (via {@code StepType.literalProblem}): neither or both of
     * {@code dn} and {@code find}, plain from the keys as written, so {@code idmtest validate} and
     * the workbench catch it before the run (spec §7). Values are not looked at.
     */
    static java.util.Optional<Message> presenceProblem(String step, Map<String, Object> params) {
        boolean hasDn = params.containsKey("dn");
        boolean hasFind = params.containsKey("find");
        if (hasDn && hasFind) {
            return java.util.Optional.of(Message.of("step.ldap.find.dnAndFind", step));
        }
        if (!hasDn && !hasFind) {
            return java.util.Optional.of(Message.of("step.ldap.find.neither", step));
        }
        return java.util.Optional.empty();
    }

    /** The entry as a validation message names it: the dn or the search, as written. */
    static String written(Map<String, Object> params) {
        if (params.containsKey("dn") || !(params.get("find") instanceof Map<?, ?> find)) {
            return String.valueOf(params.containsKey("dn") ? params.get("dn") : params.get("find"));
        }
        StringJoiner text = new StringJoiner(", ");
        find.forEach((name, value) -> text.add(name + "=" + (Secrets.isSecret(String.valueOf(name)) ? Secrets.MASK : value)));
        return text.toString();
    }

    /** The relative DN to work on; null when {@link #missing()}. */
    String dn() {
        return dn;
    }

    /** {@code sAMAccountName=jdoe}, for evidence; null when the step gave a dn. */
    String findText() {
        return findText;
    }

    /** The entry as messages show it. */
    Object where() {
        return where;
    }

    boolean isFailure() {
        return failure != null;
    }

    StepOutcome failure() {
        return failure;
    }

    /** {@code find:} matched nothing, and the caller asked to hear it rather than fail. */
    boolean missing() {
        return missing;
    }

    /** {@code evidence} with the search that found the entry, when there was one. */
    LdapEvidence evidence(LdapEvidence evidence) {
        return findText == null ? evidence : evidence.withFind(findText);
    }

    static final class Request {
        private final String step;
        private final LdapTarget target;
        private final String directory;
        private final String dn;
        private final Map<String, String> equalities;
        private final String findText;
        private final StepOutcome refusal;

        private Request(String step, LdapTarget target, String directory, String dn,
                        Map<String, String> equalities, String findText, StepOutcome refusal) {
            this.step = step;
            this.target = target;
            this.directory = directory;
            this.dn = dn;
            this.equalities = equalities;
            this.findText = findText;
            this.refusal = refusal;
        }

        private static Request refused(Message message) {
            return new Request(null, null, null, null, null, null, StepOutcome.finalFailure(message));
        }

        boolean isFailure() {
            return refusal != null;
        }

        StepOutcome failure() {
            return refusal;
        }

        /** The entry as messages show it before the search: the dn, or the search. */
        Object where() {
            return target.at(dn != null ? dn : findText);
        }

        LdapEntry locate(EdirectoryConnector connector) {
            return locate(connector, false);
        }

        /**
         * The entry: the dn as given, or the one entry {@code find:} matches. With
         * {@code allowNone}, no match is an entry that is {@link #missing()} instead of a failure.
         */
        LdapEntry locate(EdirectoryConnector connector, boolean allowNone) {
            if (dn != null) {
                return new LdapEntry(dn, null, target.at(dn), null, false);
            }
            Object searched = target.at(findText);
            OperationResult<FindResult> result = connector.find(equalities);
            if (!result.isSuccess() || result.getData().isEmpty()) {
                return failed(StepOutcome.failure(Message.of("step.ldap.find.failed", step, searched,
                                LdapProblems.failure(result, EdirectoryConnector::findProblem)),
                        result.getErrorType().orElse(ErrorType.UNKNOWN_ERROR)));
            }
            FindResult found = result.getData().get();
            if (found.none()) {
                if (allowNone) {
                    return new LdapEntry(null, findText, searched, null, true);
                }
                return failed(StepOutcome.failure(Message.of("step.ldap.find.none", step, searched))
                        .withEvidence(LdapEvidence.absent(directory, null, "find").withFind(findText)));
            }
            if (!found.one()) {
                return failed(StepOutcome.finalFailure(Message.of("step.ldap.find.many", step, searched,
                        found.dns().get(0), found.dns().get(1))));
            }
            String foundDn = found.dn();
            return new LdapEntry(foundDn, findText,
                    Message.of("step.ldap.find.found", target.at(foundDn), findText), null, false);
        }

        private LdapEntry failed(StepOutcome outcome) {
            return new LdapEntry(null, findText, null, outcome, false);
        }
    }
}
