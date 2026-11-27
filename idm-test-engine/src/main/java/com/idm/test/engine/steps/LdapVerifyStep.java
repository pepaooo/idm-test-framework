package com.idm.test.engine.steps;

import com.idm.test.connector.ldap.client.AccountControl;
import com.idm.test.connector.ldap.client.AdPassword;
import com.idm.test.connector.ldap.client.DirectorySettings;
import com.idm.test.connector.ldap.client.EdirectoryConnector;
import com.idm.test.connector.ldap.client.LoginOutcome;
import com.idm.test.connector.ldap.client.LdapDirectories;
import com.idm.test.connector.ldap.client.LdapProblem;
import com.idm.test.connector.ldap.client.LdapValueMatcher;
import com.idm.test.core.model.ErrorType;
import com.idm.test.core.model.OperationResult;
import com.idm.test.engine.spi.Check;
import com.idm.test.engine.spi.LdapEvidence;
import com.idm.test.engine.spi.Message;
import com.idm.test.engine.spi.StepContext;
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

    /** Neither or both of dn/find, or nothing to do, caught at validation (spec §7). */
    @Override
    public java.util.Optional<Message> literalProblem(Map<String, Object> params) {
        java.util.Optional<Message> problem = LdapEntry.presenceProblem("ldap.verify", params);
        if (problem.isEmpty() && !params.containsKey("expect") && !params.containsKey("exists")
                && !params.containsKey(ENABLED) && !params.containsKey(LOGIN)) {
            return java.util.Optional.of(Message.of("step.ldap.verify.nothingToCheck", LdapEntry.written(params)));
        }
        return problem;
    }

    @Override
    public Set<String> acceptedParams() {
        return Set.of("dn", "find", "expect", "exists", "wait", "directory", ENABLED, LOGIN);
    }

    static final String ENABLED = "enabled";
    static final String LOGIN = "login";

    /** Wrong-password refusals a step accepts across its wait: attempts before it stops (spec §5.5). */
    static final int LOGIN_REFUSAL_LIMIT = 3;
    private static final String REFUSALS = "ldap.login.refusals";

    @Override
    public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
        // Called directly (tests, embedding): one call, so its own memory.
        return execute(params, captureRequested, new StepContext(java.time.Instant.now()));
    }

    @Override
    @SuppressWarnings("unchecked")
    public StepOutcome execute(Map<String, Object> params, boolean captureRequested, StepContext context) {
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

        Map<String, Object> expected = params.containsKey("expect") ? (Map<String, Object>) params.get("expect") : Map.of();
        StepOutcome accountRejection = rejectAccountChecks(params, expected, connector.settings(), request.where());
        if (accountRejection != null) {
            return accountRejection;
        }
        Boolean enabledExpected = (Boolean) params.get(ENABLED);
        LoginParams login = LoginParams.of(params.get(LOGIN));

        LdapEntry located = request.locate(connector);
        if (located.isFailure()) {
            return located.failure();
        }
        String dn = located.dn();
        Object where = located.where();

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
        Message firstFailure = firstMismatch == null ? null
                : Message.of("step.ldap.verify.failed", where, LdapProblems.of(firstMismatch));
        if (enabledExpected != null) {
            java.util.OptionalInt control = AccountControl.parse(actual.get(AccountControl.ATTRIBUTE));
            Boolean found = control.isPresent() ? AccountControl.enabled(control.getAsInt()) : null;
            boolean matched = enabledExpected.equals(found);
            checks.add(Check.compared(ENABLED, enabledExpected, found, matched));
            if (!matched && firstFailure == null) {
                firstFailure = Message.of("step.ldap.verify.enabledMismatch", where, state(enabledExpected), state(found));
            }
        }
        if (firstFailure != null) {
            // No login is tried until every other check passes: a refused one may count toward lockout.
            return StepOutcome.failure(firstFailure).withEvidence(evidence).withChecks(checks);
        }

        Message verified = Message.of("step.ldap.verify.verified", where);
        if (login != null) {
            LoginChecked checked = checkLogin(connector, dn, where, login, context, checks, evidence);
            if (checked.failure() != null) {
                return checked.failure();
            }
            verified = loginVerified(where, login, checked.outcome());
        }

        if (!captureRequested) {
            return StepOutcome.success(verified).withEvidence(evidence).withChecks(checks);
        }

        // Every value of every attribute: a multi-valued one is a list, so it can be written
        // back by an ldap.update in cleanup.
        Map<String, Object> captured = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        captured.putAll(actual);
        captured.put("dn", dn);
        return StepOutcome.success(verified, captured).withEvidence(evidence).withChecks(checks);
    }

    /** {@code login:} as the step gave it, already checked by {@link #rejectAccountChecks}. */
    record LoginParams(String password, boolean accepted) {
        static LoginParams of(Object raw) {
            if (!(raw instanceof Map<?, ?> login)) {
                return null;
            }
            return new LoginParams((String) login.get("password"), !Boolean.FALSE.equals(login.get("accepted")));
        }
    }

    private static Message state(Boolean enabled) {
        return Message.of(enabled == null ? "step.ldap.verify.state.unreadable"
                : enabled ? "step.ldap.verify.state.enabled" : "step.ldap.verify.state.disabled");
    }

    /** How a login check ended: its outcome, and the step's failure when it did not end as expected. */
    private record LoginChecked(LoginOutcome outcome, StepOutcome failure) {
    }

    private static final Map<LoginOutcome, String> LOGIN_FOUND = Map.of(
            LoginOutcome.ACCEPTED, "accepted",
            LoginOutcome.ACCEPTED_MUST_CHANGE, "accepted (must change at next logon)",
            LoginOutcome.ACCEPTED_EXPIRED, "accepted (password expired)",
            LoginOutcome.WRONG_PASSWORD, "refused (wrong password)",
            LoginOutcome.DISABLED, "refused (account disabled)",
            LoginOutcome.LOCKED, "refused (account locked out)",
            LoginOutcome.ACCOUNT_EXPIRED, "refused (account expired)",
            LoginOutcome.OTHER, "not checked (the login failed)");

    private static Message loginVerified(Object where, LoginParams login, LoginOutcome outcome) {
        if (!login.accepted()) {
            return Message.of("step.ldap.login.refusedAsExpected", where);
        }
        return Message.of(switch (outcome) {
            case ACCEPTED_MUST_CHANGE -> "step.ldap.login.acceptedMustChange";
            case ACCEPTED_EXPIRED -> "step.ldap.login.acceptedExpired";
            default -> "step.ldap.login.accepted";
        }, where);
    }

    /**
     * Tries the login and records it as a check; the failure is set when the login did not end
     * as the step expects. Only a wrong password counts toward the limit, which holds
     * across every attempt of the step's wait: the third refusal ends the step finally.
     */
    private static LoginChecked checkLogin(EdirectoryConnector connector, String dn, Object where, LoginParams login,
                                          StepContext context, List<Check> checks, LdapEvidence evidence) {
        OperationResult<LoginOutcome> result = connector.login(dn, login.password());
        LoginOutcome outcome = result.getData().orElse(LoginOutcome.OTHER);
        int refusals = outcome.countsTowardLockout() ? context.memory().increment(REFUSALS) : context.memory().get(REFUSALS);
        String found = LOGIN_FOUND.get(outcome)
                + (outcome.countsTowardLockout() ? ", attempt " + refusals + " of " + LOGIN_REFUSAL_LIMIT : "");
        boolean accepted = outcome == LoginOutcome.ACCEPTED || outcome == LoginOutcome.ACCEPTED_MUST_CHANGE
                || outcome == LoginOutcome.ACCEPTED_EXPIRED;
        boolean matched = login.accepted() ? accepted : outcome == LoginOutcome.WRONG_PASSWORD;
        checks.add(Check.compared(LOGIN, login.accepted() ? "accepted" : "refused", found, matched));
        if (matched) {
            return new LoginChecked(outcome, null);
        }
        if (outcome == LoginOutcome.LOCKED) {
            return new LoginChecked(outcome, StepOutcome.finalFailure(Message.of("step.ldap.login.locked", where))
                    .withEvidence(evidence).withChecks(checks));
        }
        Message why = switch (outcome) {
            case WRONG_PASSWORD -> Message.of("step.ldap.login.wrongPassword", where, refusals, LOGIN_REFUSAL_LIMIT);
            case DISABLED -> Message.of("step.ldap.login.disabled", where);
            case ACCOUNT_EXPIRED -> Message.of("step.ldap.login.accountExpired", where);
            case OTHER -> Message.of("step.ldap.login.other", where, result.getMessage());
            default -> Message.of("step.ldap.login.notRefused", where);
        };
        if (outcome == LoginOutcome.WRONG_PASSWORD && refusals >= LOGIN_REFUSAL_LIMIT) {
            return new LoginChecked(outcome, StepOutcome.finalFailure(
                    Message.of("step.ldap.login.limitReached", where, refusals, LOGIN_REFUSAL_LIMIT))
                    .withEvidence(evidence).withChecks(checks));
        }
        return new LoginChecked(outcome, StepOutcome.failure(why).withEvidence(evidence).withChecks(checks));
    }

    /**
     * {@code enabled:} and {@code login:} checked before any I/O (ITF-33): {@code enabled} is a
     * boolean, on an Active Directory directory, and not beside {@code userAccountControl} in
     * {@code expect}; {@code login} is a map with a non-empty {@code password} and an optional
     * boolean {@code accepted}, and on AD the directory's URL is {@code ldaps://}.
     */
    private static StepOutcome rejectAccountChecks(Map<String, Object> params, Map<String, Object> expected,
                                                   DirectorySettings settings, Object where) {
        if (params.containsKey(ENABLED)) {
            if (!(params.get(ENABLED) instanceof Boolean)) {
                return StepOutcome.finalFailure(Message.of("step.ldap.ad.enabledNotBoolean", "ldap.verify", where));
            }
            if (!settings.activeDirectory()) {
                return StepOutcome.finalFailure(Message.of("step.ldap.ad.notActiveDirectory", "ldap.verify", where, ENABLED));
            }
            if (expected.keySet().stream().anyMatch(AccountControl.ATTRIBUTE::equalsIgnoreCase)) {
                return StepOutcome.finalFailure(Message.of("step.ldap.ad.enabledAndAccountControl", "ldap.verify", where));
            }
        }
        if (params.containsKey(LOGIN)) {
            if (!(params.get(LOGIN) instanceof Map<?, ?> login)) {
                return StepOutcome.finalFailure(Message.of("step.ldap.login.notMap", where));
            }
            if (!(login.get("password") instanceof String password) || password.isEmpty()) {
                return StepOutcome.finalFailure(Message.of("step.ldap.login.passwordMissing", where));
            }
            if (login.containsKey("accepted") && !(login.get("accepted") instanceof Boolean)) {
                return StepOutcome.finalFailure(Message.of("step.ldap.login.acceptedNotBoolean", where));
            }
            if (settings.activeDirectory() && !settings.ldaps()) {
                return StepOutcome.finalFailure(Message.of("step.ldap.login.needsLdaps", where));
            }
        }
        return null;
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
        boolean hasAccount = params.containsKey(ENABLED) || params.containsKey(LOGIN);

        if (hasExpect && hasExists) {
            return StepOutcome.finalFailure(Message.of("step.ldap.verify.both", where));
        }
        if (hasExists && hasAccount) {
            return StepOutcome.finalFailure(Message.of("step.ldap.verify.existsAlone", where));
        }
        if (!hasExpect && !hasExists && !hasAccount) {
            return StepOutcome.finalFailure(Message.of("step.ldap.verify.nothingToCheck", where));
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
                String name = String.valueOf(attribute.getKey());
                if ("userPassword".equalsIgnoreCase(name) || AdPassword.ATTRIBUTE.equalsIgnoreCase(name)) {
                    String canonical = "userPassword".equalsIgnoreCase(name) ? "userPassword" : AdPassword.ATTRIBUTE;
                    return StepOutcome.finalFailure(Message.of("step.ldap.verify.passwordNotVerifiable", where, canonical));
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
