package com.idm.test.engine.steps;

import com.idm.test.connector.ldap.client.EdirectoryConnector;
import com.idm.test.connector.ldap.client.LdapDirectories;
import com.idm.test.connector.ldap.client.LdapProblem;
import com.idm.test.connector.ldap.client.LdapValueMatcher;
import com.idm.test.core.model.ErrorType;
import com.idm.test.core.model.OperationResult;
import com.idm.test.engine.spi.Check;
import com.idm.test.engine.spi.LdapEvidence;
import com.idm.test.engine.spi.Message;
import com.idm.test.engine.spi.StepOutcome;
import com.idm.test.engine.spi.StepType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Asserts that an LDAP entry carries the expected attribute values — a value, the exact set of a
 * multi-valued attribute in any order, or {@code contains}/{@code excludes} (see LdapValueMatcher).
 * <p>
 * Retryable: provisioning is asynchronous, so the engine may call this repeatedly under a
 * {@code wait} until it passes or the timeout expires.
 */
public final class LdapVerifyStep implements StepType {

    private final LdapDirectories directories;

    public LdapVerifyStep(LdapDirectories directories) {
        this.directories = directories;
    }

    @Override
    public String name() {
        return "ldap.verify";
    }

    @Override
    public boolean retryable() {
        return true;
    }

    @Override
    public Set<String> requiredParams() {
        // Only 'dn' is unconditionally required. 'expect' and 'exists' are each optional on
        // their own but exactly one must be present — a rule requiredParams() cannot express,
        // so execute() enforces it before any I/O. See rejectMalformedAssertion.
        return Set.of();
    }

    @Override
    public Set<String> acceptedParams() {
        return Set.of("dn", "find", "expect", "exists", "wait", "directory");
    }

    @Override
    @SuppressWarnings("unchecked")
    public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
        LdapTarget target = LdapTarget.of("ldap.verify", params, directories);
        if (target.isFailure()) {
            return target.failure();
        }
        EdirectoryConnector connector = target.connector();
        LdapEntry.Request request = LdapEntry.request("ldap.verify", params, target);
        if (request.isFailure()) {
            return request.failure();
        }

        StepOutcome rejection = rejectMalformedAssertion(params, request.where());
        if (rejection != null) {
            return rejection;
        }

        if (params.containsKey("exists")) {
            return verifyExistence(LdapTarget.requested(params), connector, request, (Boolean) params.get("exists"));
        }

        LdapEntry located = request.locate(connector);
        if (located.isFailure()) {
            return located.failure();
        }
        String dn = located.dn();
        Object where = located.where();

        Map<String, Object> expected = (Map<String, Object>) params.get("expect");
        String directory = LdapTarget.requested(params);

        // One read per attempt: it is compared, recorded as evidence and, when asked for,
        // captured — so neither evidence nor as: costs the directory a second read.
        OperationResult<Map<String, Object>> entry = connector.readAttributes(dn);
        if (!entry.isSuccess() || entry.getData().isEmpty()) {
            StepOutcome failure = StepOutcome.failure(Message.of("step.ldap.verify.failed", where,
                    LdapProblems.failure(entry, e -> EdirectoryConnector.readAttributesProblem(dn, e))),
                    entry.getErrorType().orElse(ErrorType.UNKNOWN_ERROR));
            return entry.getErrorType().filter(ErrorType.NOT_FOUND::equals).isPresent()
                    ? failure.withEvidence(located.evidence(LdapEvidence.absent(directory, dn, "read")))
                    : failure;
        }

        Map<String, Object> actual = entry.getData().get();
        LdapEvidence evidence = located.evidence(LdapEvidence.read(directory, dn, actual));

        // Every attribute is compared, so a finding shows each one; the message names the first
        // that differs.
        List<Check> checks = new ArrayList<>();
        LdapProblem firstMismatch = null;
        for (Map.Entry<String, Object> attribute : expected.entrySet()) {
            Object found = actual.get(attribute.getKey());
            LdapProblem mismatch = LdapValueMatcher.problem(attribute.getKey(), attribute.getValue(), found);
            checks.add(Check.compared(attribute.getKey(), attribute.getValue(), found, mismatch == null));
            if (firstMismatch == null) {
                firstMismatch = mismatch;
            }
        }
        if (firstMismatch != null) {
            return StepOutcome.failure(Message.of("step.ldap.verify.failed", where, LdapProblems.of(firstMismatch)))
                    .withEvidence(evidence).withChecks(checks);
        }

        if (!captureRequested) {
            return StepOutcome.success(Message.of("step.ldap.verify.verified", where)).withEvidence(evidence)
                    .withChecks(checks);
        }

        // Every value of every attribute: a multi-valued one is a list, so it can be written
        // back by an ldap.update in cleanup.
        Map<String, Object> captured = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        captured.putAll(actual);
        captured.put("dn", dn);
        return StepOutcome.success(Message.of("step.ldap.verify.verified", where), captured).withEvidence(evidence)
                .withChecks(checks);
    }

    /**
     * Asserts only presence or absence, with no attribute comparison.
     * <p>
     * Absence is what makes a de-provisioning testable: after a delete, the honest assertion
     * is that the entry is gone, and until now the DSL could only assert that an entry still
     * had particular values.
     */
    private StepOutcome verifyExistence(String directory, EdirectoryConnector connector, LdapEntry.Request request,
                                        boolean shouldExist) {
        // With find:, no match is the answer "absent", not a failure to locate.
        LdapEntry entry = request.locate(connector, true);
        if (entry.isFailure()) {
            return entry.failure();
        }
        Object where = entry.where();
        String dn = entry.dn();
        if (entry.missing()) {
            LdapEvidence evidence = entry.evidence(LdapEvidence.exists(directory, null, false));
            return shouldExist
                    ? StepOutcome.failure(Message.of("step.ldap.verify.stateMismatch", where,
                            Message.of("step.ldap.verify.present"), Message.of("step.ldap.verify.absent")))
                            .withEvidence(evidence)
                    : StepOutcome.success(Message.of("step.ldap.verify.verifiedState", where,
                            Message.of("step.ldap.verify.absent"))).withEvidence(evidence);
        }
        OperationResult<Boolean> result = connector.exists(dn);

        if (!result.isSuccess()) {
            return StepOutcome.failure(Message.of("step.ldap.verify.checkFailed", where,
                    LdapProblems.failure(result, EdirectoryConnector::existsProblem)),
                    result.getErrorType().orElse(ErrorType.UNKNOWN_ERROR));
        }

        boolean present = Boolean.TRUE.equals(result.getData().orElse(false));
        if (present != shouldExist) {
            return StepOutcome.failure(Message.of("step.ldap.verify.stateMismatch", where,
                    Message.of(shouldExist ? "step.ldap.verify.present" : "step.ldap.verify.absent"),
                    Message.of(present ? "step.ldap.verify.present" : "step.ldap.verify.absent")))
                    .withEvidence(entry.evidence(LdapEvidence.exists(directory, dn, present)));
        }

        return StepOutcome.success(Message.of("step.ldap.verify.verifiedState", where,
                Message.of(shouldExist ? "step.ldap.verify.present" : "step.ldap.verify.absent")))
                .withEvidence(entry.evidence(LdapEvidence.exists(directory, dn, present)));
    }

    /**
     * Exactly one of {@code expect} or {@code exists} must be supplied, and each must have the
     * right shape.
     * <p>
     * Making {@code expect} optional is what creates the risk here: "neither supplied" would
     * verify nothing at all while looking like an assertion. That defect class has been found
     * eight times in this project, so the rule is stated positively and checked before any I/O.
     */
    private static StepOutcome rejectMalformedAssertion(Map<String, Object> params, Object where) {
        boolean hasExpect = params.containsKey("expect");
        boolean hasExists = params.containsKey("exists");

        if (hasExpect && hasExists) {
            return StepOutcome.finalFailure(Message.of("step.ldap.verify.both", where));
        }
        if (!hasExpect && !hasExists) {
            return StepOutcome.finalFailure(Message.of("step.ldap.verify.neither", where));
        }
        if (hasExists && !(params.get("exists") instanceof Boolean)) {
            return StepOutcome.finalFailure(Message.of("step.ldap.verify.existsNotBoolean", where));
        }
        if (hasExpect) {
            if (!(params.get("expect") instanceof Map<?, ?> expect)) {
                return StepOutcome.finalFailure(Message.of("step.ldap.verify.expectNotMap", where));
            }
            if (expect.isEmpty()) {
                return StepOutcome.finalFailure(Message.of("step.ldap.verify.expectEmpty", where));
            }

            // The hole one level in: a misspelled attribute name (`titel:` instead of
            // `title:`) parses as an entry whose value is null, indistinguishable from an
            // explicit `expect: { telephoneNumber: null }` written to assert an attribute is
            // gone — and EdirectoryConnector.valuesEqual(null, null) is true, so either would
            // report "verified" having compared nothing. This is the same trap
            // DbVerifyStep.rejectMalformedExpect guards for its row matcher, found for the
            // eighth time in this project.
            for (Map.Entry<?, ?> attribute : expect.entrySet()) {
                // readAttributes never returns userPassword, so any expectation on it would pass
                // or fail without reflecting the directory, and a failure would quote the value.
                if ("userPassword".equalsIgnoreCase(String.valueOf(attribute.getKey()))) {
                    return StepOutcome.finalFailure(Message.of("step.ldap.verify.passwordNotVerifiable", where));
                }
                if (attribute.getValue() == null) {
                    return StepOutcome.finalFailure(Message.of("step.ldap.verify.nullExpected", where, attribute.getKey()));
                }
                LdapProblem problem = LdapValueMatcher.problemOfShape(String.valueOf(attribute.getKey()), attribute.getValue());
                if (problem != null) {
                    return StepOutcome.finalFailure(Message.of("step.ldap.verify.shape", where, attribute.getKey(), LdapProblems.of(problem)));
                }
            }
        }

        return null;
    }
}
